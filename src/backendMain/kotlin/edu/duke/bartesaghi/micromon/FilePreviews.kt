package edu.duke.bartesaghi.micromon

import edu.duke.bartesaghi.micromon.auth.dir
import edu.duke.bartesaghi.micromon.cluster.Container
import edu.duke.bartesaghi.micromon.linux.Command
import edu.duke.bartesaghi.micromon.linux.hostprocessor.HostProcessor
import edu.duke.bartesaghi.micromon.linux.hostprocessor.Response
import edu.duke.bartesaghi.micromon.services.FilePreviewInfo
import edu.duke.bartesaghi.micromon.services.contentHashEtag
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.file.Path
import java.nio.file.Paths


/**
 * Preview images of the files users click in the file browser.
 *
 * The images are made by pyp's `preview` tool, run in the pyp container on this
 * host as the user's own account, so the operating system decides what can be
 * read. The files can be many GB and the website has to stay responsive, so:
 *
 *  - the tool reads only what it shows and gives up by itself after [TOOL_SECONDS]
 *  - each user runs at most [MAX_PER_OWNER] previews; asking for another stops the oldest
 *  - only so many run at once across all users, see [maxRunning]
 *  - they run at low priority, so the website gets the processors and disks first
 *  - results are kept in memory, per user, for as long as the file is unchanged
 */
object FilePreviews {

	/** the longest side of a preview image, in pixels */
	const val SIZE_PX = 512

	/** how long the tool may work before it settles for what it has, or gives up */
	const val TOOL_SECONDS = 45

	/** when `timeout`, running as the user, stops a tool that did not stop by itself */
	const val KILL_SECONDS = TOOL_SECONDS + 10

	/** how long to wait for the process before abandoning it */
	const val WAIT_MS = (KILL_SECONDS + 5)*1000L

	const val MAX_PER_OWNER = 2

	/** the most previews that run at once, however large the host */
	const val MAX_RUNNING = 6

	/**
	 * How many previews may run at once on a host with [cores] processors.
	 *
	 * Half of them: a preview is mostly one busy processor, but IMOD takes a
	 * second one for EER files, and the website needs the rest. Never fewer than
	 * a single user is allowed.
	 */
	fun maxRunning(cores: Int): Int =
		(cores/2).coerceIn(MAX_PER_OWNER, MAX_RUNNING)

	/** `nice` level of the tool: well below the website (0), above nothing that matters */
	const val NICENESS = 10

	/** previews are tens of KB; anything near this size is not one */
	const val MAX_OUTPUT_BYTES = 2*1024*1024

	val MARKER = "NXPV1\n".toByteArray(Charsets.US_ASCII)

	private val json = Json { ignoreUnknownKeys = true }

	// not Backend.log: touching Backend loads the whole server configuration
	private val log = LoggerFactory.getLogger("FilePreviews")


	class Preview(val info: FilePreviewInfo, val image: ByteArray) {
		val infoJson: String = Json.encodeToString(FilePreviewInfo.serializer(), info)
		val etag: String = image.contentHashEtag()
	}

	sealed class Outcome {
		class Ok(val preview: Preview) : Outcome()
		/** No preview can be shown for this file. [reason] is written for the user. */
		class Unavailable(val reason: String) : Outcome()
		/** The user asked for other previews since, and this one was stopped to make room. */
		object Superseded : Outcome()
	}

	/** Whose preview of which file. Results are never shared between owners. */
	data class Key(val owner: String, val path: String)


	/**
	 * The command that makes a preview of [path], before any switch to the user's account.
	 * Runs without a shell: the path is one argument, after the end of the options.
	 *
	 * [code] is the folder with pyp's code that jobs run, bound over the container's as it
	 * is for them. Without it, the tool is the one built into the container.
	 */
	fun command(path: Path, binds: List<Path>, userDir: Path?, container: Path, code: String?): Command {

		val args = ArrayList<String>()

		// The website's account can't signal a process running as another user,
		// so the time limit has to be enforced from inside the user's command.
		args.addAll(listOf("-k", "2", KILL_SECONDS.toString()))

		// Behind the website for processor time, and for disk time where the
		// disk's scheduler takes priorities (network filesystems don't).
		// -t: run the tool anyway on a host that won't take a disk priority.
		args.addAll(listOf("nice", "-n", NICENESS.toString()))
		args.addAll(listOf("ionice", "-t", "-c", "2", "-n", "7"))

		args.addAll(listOf("apptainer", "--quiet", "exec", "--no-home"))

		// Bind every data folder, not just the one holding the file:
		// data folders are full of symlinks into each other.
		for (bind in binds + listOfNotNull(userDir)) {
			val folder = bind.toString()
			// a folder apptainer's bind syntax can't express
			if (':' in folder || ',' in folder) {
				continue
			}
			args.add("--bind=$folder:$folder:ro")
		}
		if (code != null) {
			for (bind in Container.codeBinds(code)) {
				args.add("--bind=$bind")
			}
		}

		args.add(container.toString())
		args.add("/opt/pyp/bin/run/preview")
		args.addAll(listOf("--size", SIZE_PX.toString()))
		args.addAll(listOf("--max-seconds", TOOL_SECONDS.toString()))
		args.add("--cancel-on-stdin-close")
		args.add("--")
		args.add(path.toString())

		return Command("timeout", args)
	}


	class ToolOutput(val description: String, val image: ByteArray)

	/**
	 * Picks the tool's result out of what the process wrote to stdout:
	 * the marker, two big-endian lengths, a JSON description, then the image.
	 * The account-switching helper can print around it, so look for the marker.
	 */
	fun parseOutput(stdout: ByteArray): ToolOutput? {

		val start = stdout.indexOf(MARKER)
		if (start < 0) {
			return null
		}
		val lengths = start + MARKER.size
		if (stdout.size - lengths < 8) {
			return null
		}
		val buf = ByteBuffer.wrap(stdout)
		val descriptionLength = buf.getInt(lengths)
		val imageLength = buf.getInt(lengths + 4)
		val body = lengths + 8
		if (descriptionLength < 0 || imageLength < 0
			|| descriptionLength.toLong() + imageLength.toLong() > (stdout.size - body).toLong()) {
			return null
		}

		return ToolOutput(
			description = String(stdout, body, descriptionLength, Charsets.UTF_8),
			image = stdout.copyOfRange(body + descriptionLength, body + descriptionLength + imageLength)
		)
	}

	private fun ByteArray.indexOf(needle: ByteArray): Int {
		outer@ for (i in 0 .. size - needle.size) {
			for (j in needle.indices) {
				if (this[i + j] != needle[j]) {
					continue@outer
				}
			}
			return i
		}
		return -1
	}

	/** Turns the tool's result into a preview, or into the reason it gave for not making one. */
	fun interpret(output: ToolOutput): Outcome {
		try {
			val description = json.parseToJsonElement(output.description).jsonObject
			description["error"]?.let { error ->
				return Outcome.Unavailable(error.jsonPrimitive.content)
			}
			if (output.image.isEmpty()) {
				return Outcome.Unavailable(UNAVAILABLE)
			}
			val info = json.decodeFromJsonElement(FilePreviewInfo.serializer(), description)
			return Outcome.Ok(Preview(info, output.image))
		} catch (t: Throwable) {
			return Outcome.Unavailable(UNAVAILABLE)
		}
	}

	const val UNAVAILABLE = "No preview could be made of this file"
	const val TOO_SLOW = "The preview took too long"


	/**
	 * Previews already made, and files already found to have none.
	 *
	 * An entry answers for a file only while the file looks the same. The website
	 * can't always see a file's modification time itself (the file may be readable
	 * only by the user), and then a preview is trusted for [unverifiedTtlMs].
	 */
	class Cache(
		private val maxBytes: Long,
		private val failureTtlMs: Long = 60_000,
		private val unverifiedTtlMs: Long = 5*60_000,
		private val clock: () -> Long = System::currentTimeMillis
	) {

		data class Stamp(val size: Long, val mtimeMs: Long?)

		private class Entry(val stamp: Stamp, val outcome: Outcome, val bytes: Long, val at: Long)

		// in order of use, least recent first
		private val entries = LinkedHashMap<Key,Entry>(16, 0.75f, true)

		var bytes = 0L
			private set

		val size: Int
			@Synchronized get() = entries.size

		@Synchronized
		fun get(key: Key, stamp: Stamp): Outcome? {
			val entry = entries[key]
				?: return null
			val age = clock() - entry.at
			val fresh = entry.stamp == stamp && when (entry.outcome) {
				is Outcome.Ok -> stamp.mtimeMs != null || age < unverifiedTtlMs
				else -> age < failureTtlMs
			}
			if (!fresh) {
				remove(key)
				return null
			}
			return entry.outcome
		}

		@Synchronized
		fun put(key: Key, stamp: Stamp, outcome: Outcome) {
			val cost = when (outcome) {
				is Outcome.Ok -> outcome.preview.image.size.toLong() + ENTRY_OVERHEAD
				is Outcome.Unavailable -> ENTRY_OVERHEAD
				// says nothing about the file
				Outcome.Superseded -> return
			}
			remove(key)
			if (cost > maxBytes) {
				return
			}
			entries[key] = Entry(stamp, outcome, cost, clock())
			bytes += cost
			val eldest = entries.entries.iterator()
			while (bytes > maxBytes && eldest.hasNext()) {
				bytes -= eldest.next().value.bytes
				eldest.remove()
			}
		}

		private fun remove(key: Key) {
			entries.remove(key)?.let { bytes -= it.bytes }
		}

		companion object {
			const val ENTRY_OVERHEAD = 512L
		}
	}


	/**
	 * Decides which previews run.
	 *
	 * The newest request always starts; if its owner already has [maxPerOwner]
	 * running, the oldest of those is told to stop and answers [Outcome.Superseded].
	 * Requests for a preview that is already being made share that run. Runs
	 * belong to [scope], not to the request that started them, so a result is
	 * still finished and kept when the browser has moved on.
	 */
	class Scheduler(
		private val scope: CoroutineScope,
		private val maxPerOwner: Int,
		maxRunning: Int
	) {

		private class Run(val stop: CompletableDeferred<Unit>, val result: Deferred<Outcome>)

		private val permits = Semaphore(maxRunning)
		private val lock = Mutex()
		// oldest first
		private val runs = LinkedHashMap<Key,Run>()

		/** [make] is given a signal that completes when the run should stop early. */
		suspend fun get(key: Key, make: suspend (stop: CompletableDeferred<Unit>) -> Outcome): Outcome {
			val run = lock.withLock {
				val current = runs[key]?.takeIf { !it.stop.isCompleted }
				if (current != null) {
					// wanted again: now the newest
					runs.remove(key)
					runs[key] = current
					current
				} else {
					start(key, make)
				}
			}
			return run.result.await()
		}

		// call with the lock held
		private fun start(key: Key, make: suspend (CompletableDeferred<Unit>) -> Outcome): Run {

			val live = runs.filter { (other, run) -> other.owner == key.owner && !run.stop.isCompleted }
			live.values
				.take((live.size - maxPerOwner + 1).coerceAtLeast(0))
				.forEach { it.stop.complete(Unit) }

			val stop = CompletableDeferred<Unit>()
			val result = scope.async {
				try {
					permits.withPermit {
						if (stop.isCompleted) {
							Outcome.Superseded
						} else {
							make(stop)
						}
					}
				} catch (t: Throwable) {
					log.warn("File preview failed for ${key.path}", t)
					Outcome.Unavailable(UNAVAILABLE)
				} finally {
					withContext(NonCancellable) {
						lock.withLock {
							if (runs[key]?.stop === stop) {
								runs.remove(key)
							}
						}
					}
				}
			}
			return Run(stop, result).also { runs[key] = it }
		}
	}


	private val cache = Cache(maxBytes = 64L*1024*1024)
	private val scheduler by lazy { Scheduler(Backend.instance.scope, MAX_PER_OWNER, maxRunning(Runtime.getRuntime().availableProcessors())) }

	/**
	 * A preview of [path] for [user]. The caller has already checked that the
	 * user may ask about this path, and that it is a file of [fileSize] bytes.
	 */
	suspend fun get(user: User, path: Path, fileSize: Long): Outcome {

		val pyp = Config.instance.pyp
		if (pyp.mock != null) {
			return Outcome.Unavailable("Previews are not available on this server")
		}

		// Without OS accounts every preview runs as the website's account. Keep
		// results per website user anyway, so nobody's limits or cache are shared.
		val key = Key(user.osUsername ?: "user:${user.id}", path.toString())
		val stamp = Cache.Stamp(fileSize, path.mtime()?.toMillis())
		cache.get(key, stamp)?.let { return it }

		// Apptainer refuses to start when a folder to bind is missing, and a data
		// folder made for the compute nodes need not exist on this host.
		val binds = pyp.binds.filter { it.exists() }
		val userDir = user.dir().takeIf { it.exists() }
		val outcome = scheduler.get(key) { stop ->
			// the code a job starting now would run
			var cmd = command(path, binds, userDir, pyp.container, Container.liveCode(Container.Pyp.id))
			user.osUsername?.let { username ->
				cmd = Backend.instance.userProcessors.get(username).wrap(cmd, quiet = true)
			}
			run(Backend.instance.hostProcessor, cmd, stop)
		}
		cache.put(key, stamp, outcome)
		return outcome
	}

	private suspend fun run(hostProcessor: HostProcessor, cmd: Command, stop: CompletableDeferred<Unit>): Outcome {

		val stdout = ByteArrayOutputStream()
		val stderr = ByteArrayOutputStream()
		var exitCode: Int? = null

		val process = hostProcessor.execStream(cmd, dir = Paths.get("/tmp"), stdin = true, stdout = true, stderr = true)
		val finished = process.use {
			coroutineScope {

				// The tool exits when its stdin closes: the one way to stop a
				// process this account is not allowed to signal.
				val stopper = launch {
					stop.await()
					process.stdin.close()
				}

				val finished = withTimeoutOrNull(WAIT_MS) {
					while (true) {
						when (val event = process.recvEvent()) {
							is Response.ProcessEvent.Console -> {
								val sink = when (event.kind) {
									Response.ProcessEvent.ConsoleKind.Stdout -> stdout
									Response.ProcessEvent.ConsoleKind.Stderr -> stderr
								}
								if (sink.size() + event.chunk.size <= MAX_OUTPUT_BYTES) {
									sink.write(event.chunk)
								}
							}
							is Response.ProcessEvent.Fin -> {
								exitCode = event.exitCode
								break
							}
						}
					}
					true
				}
				stopper.cancel()

				if (finished == null) {
					// should not happen: `timeout` ends the command well before this
					withContext(NonCancellable) {
						try {
							process.stdin.close()
							process.terminate(processGroup = true)
						} catch (t: Throwable) {
							// nothing more to try
						}
					}
				}
				finished != null
			}
		}
		if (!finished) {
			log.warn("File preview process did not exit: ${cmd.toShellSafeString()}")
			return Outcome.Unavailable(TOO_SLOW)
		}

		// a run that finished before it noticed it was told to stop still counts
		val output = parseOutput(stdout.toByteArray())
		if (output != null) {
			return interpret(output)
		}
		if (stop.isCompleted) {
			return Outcome.Superseded
		}

		// No result at all: the tool never ran (an older pyp container has no
		// preview tool), or `timeout` ended it.
		val said = stderr.toString(Charsets.UTF_8.name()).trim().takeLast(2000)
		logOnce("File preview produced no result, exit code $exitCode: $said\n\t${cmd.toShellSafeString()}", said.lines().lastOrNull() ?: "")
		return Outcome.Unavailable(if (exitCode == TIMEOUT_EXIT_CODE) TOO_SLOW else UNAVAILABLE)
	}

	/** what coreutils `timeout` exits with when it had to stop the command */
	private const val TIMEOUT_EXIT_CODE = 124

	// One broken setup fails the same way for every file clicked: say so once.
	private val logged = HashSet<String>()

	private fun logOnce(msg: String, signature: String) {
		val first = synchronized(logged) {
			logged.size < 64 && logged.add(signature)
		}
		if (first) {
			log.warn(msg)
		}
	}
}
