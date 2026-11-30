package edu.duke.bartesaghi.micromon.cluster

import com.mongodb.client.model.Projections
import com.mongodb.client.model.Updates.*
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.cluster.slurm.Template
import edu.duke.bartesaghi.micromon.linux.EnvVar
import edu.duke.bartesaghi.micromon.linux.Posix
import edu.duke.bartesaghi.micromon.linux.userprocessor.deleteAs
import edu.duke.bartesaghi.micromon.mongo.*
import edu.duke.bartesaghi.micromon.services.ClusterJobLaunchResultData
import edu.duke.bartesaghi.micromon.services.ClusterJobLog
import edu.duke.bartesaghi.micromon.services.ClusterJobResultType
import edu.duke.bartesaghi.micromon.services.RunStatus
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import org.bson.Document
import org.bson.types.ObjectId
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.NoSuchElementException
import kotlin.coroutines.coroutineContext
import kotlin.collections.ArrayList


class ClusterJob(
	/** run the job as the specified OS user, if any */
	val osUsername: String?,
	/** user-specific properties for the cluster template, if needed */
	val userProperties: Map<String,String>? = null,
	val containerId: String?,
	val commands: Commands,
	/** working directory of the command. if a container was given, this path is inside the container */
	val dir: Path,
	val env: List<EnvVar> = emptyList(),
	/**
	 * Free sbatch arguments intended for direct inclusion in a shell command.
	 * These arguments are sanitized before passing them to the shell.
	 */
	val args: List<String> = emptyList(),
	val deps: List<String> = emptyList(),
	val ownerId: String? = null,
	val ownerListener: OwnerListener? = null,
	/** the name of the job to display on the website */
	val webName: String? = null,
	/** the name of the job to display in cluster management tools (eq `squeue`) */
	val clusterName: String? = null,
	/** the type of the job, if any */
	val type: String? = null,
	/** the path of the template to use for this job */
	val template: String? = null,
	/**
	 * Login node id this job is submitted through.
	 * Null until submission resolves it, and null on jobs from before login nodes were recorded
	 * (those follow the configured default login).
	 */
	var loginId: String? = null,
	/**
	 * Absolute container path this job, and every follow-up it asks the website to submit, must use.
	 * Resolved once from the live symlink at launch. Null on jobs from before pinning existed;
	 * those follow the live symlink, which is why the first upgrade after this change still recommends a drain.
	 */
	val containerPath: String? = Container.pinnedPath(containerId),
	/**
	 * Real path of pyp's code folder this job, and its follow-ups, bind over the container's.
	 * Resolved with containerPath, so a chain keeps the code made for its container. Null when
	 * the release has no code folder, and on jobs from before: those bind the live link.
	 */
	val codePath: String? = Container.pinnedCode(containerId)
) {

	/**
	 * The cluster job arguments, but tokenized like a POSIX shell would handle them, and then parsed into a key=value map
	 * Useful when you want to read/use the arguments before sending them to a shell, or some other non-shell place
	 */
	val argsParsed: List<Pair<String?,String>> get() =
		args.flatMap { Posix.tokenize(it) }
			.map { arg ->
				val pos = arg.indexOfFirst { it == '=' }
					.takeIf { it >= 0 }
				if (pos != null) {
					val name = arg.substring(0 until pos)
						.trimStart('-')
					val value = arg.substring(pos + 1)
					name to value
				} else {
					null to arg
				}
			}

	/**
	 * How many array elements may run at once, after the site's resource limits (see [ResourceCap]).
	 * Set at submit, and not saved. Null means use [Commands.bundleSize].
	 */
	var arrayThrottle: Int? = null

	fun submit(): String? = runBlocking {
		Cluster.submit(this@ClusterJob)
	}

	class LaunchFailedException(
		val reason: String,
		val console: List<String>,
		val command: String?
	) : IllegalArgumentException("""
		|reason: $reason
		|console:
		|    ${console.joinToString("\n    ")}
		|command: $command
	""".trimMargin())

	class ValidationFailedException(
		val reason: String
	) : IllegalArgumentException(reason) {

		constructor(t: Throwable) : this(t.message ?: "(unknown reason")
	}

	interface OwnerListener {
		val id: String
		suspend fun ended(ownerId: String, resultType: ClusterJobResultType)
	}

	/** the id in the database */
	var id: String? = null
		private set

	val idOrThrow: String get() =
		id ?: throw NoSuchElementException("sbatch job has no database id")

	enum class Status(val id: String, val oldIds: List<String>? = null) {

		/** submitted to Micromon */
		Submitted("submitted"),

		/** submitted to the cluster */
		Launched("launched"),

		/** running on the cluster */
		Started("started"),

		/** a cancel was requested in Micromon */
		Canceling("canceling"),

		/** don't know what's going on anymore, so we just stopped tracking this job */
		Abandoned("abandoned"),

		/** the cluster job has ended, for any reason */
		Ended("ended", listOf("finished"));

		companion object {
			operator fun get(id: String) =
				values().find { it.id == id || it.oldIds?.contains(id) == true }
					?: throw NoSuchElementException("unknown status: $id")
		}
	}

	data class ArrayProgress(
		val numStarted: Int,
		val numEnded: Int,
		/** a subset of numEnded */
		val numCanceled: Int,
		/** a subset of numEnded */
		val numFailed: Int
	) {

		fun toDoc() = Document().apply {
			set("started", numStarted)
			set("ended", numEnded)
			set("canceled", numCanceled)
			set("failed", numFailed)
		}

		companion object {

			fun fromDoc(doc: Document) = ArrayProgress(
				numStarted = doc.getInteger("started", 0),
				// NOTE: for backwards compatibility, also check the old "finished" entry
				numEnded = doc.getInteger("ended") ?: doc.getInteger("finished") ?: 0,
				numCanceled = doc.getInteger("canceled", 0),
				numFailed = doc.getInteger("failed", 0)
			)
		}
	}

	data class Log(
		val clusterJobId: String,
		val arrayId: Int? = null,
		var submitFailure: String? = null,
		val launchScript: String? = null,
		var launchResult: LaunchResult? = null,
		var arrayProgress: ArrayProgress? = null,
		val history: MutableList<HistoryEntry> = ArrayList(),
		var result: Result? = null,
		val failures: MutableList<FailureEntry> = ArrayList()
	) {

		companion object {

			fun initDoc(doc: Document, entry: HistoryEntry) {
				doc["history"] = listOf(entry).toDBList()
			}

			fun fromDoc(doc: Document): Log {
				val rawId = doc["_id"] as? String
					?: doc["_id"]?.toString()
					?: throw IllegalArgumentException("cluster log has no _id")
				val (sbatchId, arrayId) = ClusterJobs.Log.parseId(rawId)
				return Log(
					sbatchId,
					arrayId,
					submitFailure = doc.getString("submitFailure"),
					launchScript = doc.getString("launchScript"),
					launchResult = doc.getDocument("sbatch")?.let { LaunchResult.fromDoc(it) },
					arrayProgress = doc.getDocument("arrayProgress")?.let { ArrayProgress.fromDoc(it) },
					history = ArrayList<HistoryEntry>().apply {
						val raw = doc.get("history") as? List<*> ?: return@apply
						for (item in raw) {
							val list = item as? List<*> ?: continue
							@Suppress("UNCHECKED_CAST")
							HistoryEntry.fromDBList(list as List<Any?>)?.let { add(it) }
						}
					},
					result = doc.getDocument("result")?.let { Result.fromDoc(it) },
					failures = ArrayList<FailureEntry>().apply {
						doc.getListOfDocuments("failures")
							?.forEach { add(FailureEntry.fromDoc(it)) }
					}
				)
			}
		}

		fun wasCanceled(): Boolean =
			history.any { it.status == Status.Canceling }

		fun status(): Status? =
			history.lastOrNull()?.status

		/** True once nothing further will be recorded for this job, whatever was recorded so far. */
		fun isTerminal(): Boolean =
			status() in listOf(Status.Ended, Status.Abandoned)

		/**
		 * What ending to report for a job whose log has no result, having stopped before anything could
		 * record one: a submit that failed, or a cancel that landed before the cluster ever started it.
		 */
		fun resultTypeFromHistory(): ClusterJobResultType =
			if (wasCanceled()) {
				ClusterJobResultType.Canceled
			} else {
				ClusterJobResultType.Failure
			}

		fun submittedTimestamp(): Long? =
			history.firstOrNull { it.status == Status.Submitted }?.timestamp

		fun launchedTimestamp(): Long? =
			history.firstOrNull { it.status == Status.Started }?.timestamp

		fun finishedTimestamp(): Long? =
			history.firstOrNull { it.status == Status.Ended }?.timestamp

		/**
		 * Picks a run status based on the job log.
		 */
		fun runStatus(): RunStatus =
			when (status()) {
				Status.Ended -> when (result?.type) {
					ClusterJobResultType.Success -> RunStatus.Succeeded
					ClusterJobResultType.Failure -> RunStatus.Failed
					ClusterJobResultType.Canceled -> RunStatus.Canceled
					// the results of an array job are on its elements, the job itself has none:
					// read its ending from the element counts instead
					null -> arrayProgress
						?.takeIf { it.numEnded > 0 }
						?.let { progress ->
							when {
								progress.numFailed > 0 -> RunStatus.Failed
								progress.numCanceled > 0 || wasCanceled() -> RunStatus.Canceled
								else -> RunStatus.Succeeded
							}
						}
						?: RunStatus.Failed
				}
				Status.Abandoned -> RunStatus.Failed
				Status.Canceling -> RunStatus.Canceled
				Status.Started -> RunStatus.Running
				Status.Launched -> RunStatus.Waiting
				Status.Submitted -> RunStatus.Waiting
				null -> RunStatus.Waiting
			}
	}

	data class HistoryEntry(
		val status: Status,
		val timestamp: Long = Instant.now().toEpochMilli()
	) {
		fun toDBList(): List<Any?> =
			listOf(status.id, timestamp)

		companion object {
			fun fromDBList(list: List<Any?>): HistoryEntry? {
				val statusId = list.getOrNull(0) as? String ?: return null
				val status = Status.values().find { it.id == statusId || it.oldIds?.contains(statusId) == true }
					?: return null
				val timestamp = (list.getOrNull(1) as? Number)?.toLong() ?: 0L
				return HistoryEntry(status, timestamp)
			}
		}
	}

	data class FailureEntry(
		val timestamp: Instant = Instant.now()
	) {
		fun toDoc() = Document().apply {
			set("timestamp", timestamp.toEpochMilli())
		}

		companion object {

			fun fromDoc(doc: Document) = FailureEntry(
				timestamp = Instant.ofEpochMilli((doc["timestamp"] as? Number)?.toLong() ?: 0L)
			)
		}
	}

	data class LaunchResult(
		/** the id the cluster uses for the job */
		val jobId: Long?,
		/** the console output from the cluster launcher, eg sbatch */
		val out: String,
		/** the submission command, if any */
		val command: String?,
		/** login node the job was submitted through, when recorded */
		val loginId: String? = null
	) {

		fun toDoc() = Document().apply {
			set("id", jobId)
			set("out", out)
			set("command", command)
			loginId?.let { set("loginId", it) }
		}

		companion object {

			fun fromDoc(doc: Document) = LaunchResult(
				jobId = when (val id = doc["id"]) {
					is Number -> id.toLong()
					is String -> id.toLongOrNull()
					else -> null
				},
				out = doc.getString("out") ?: "",
				command = doc.getString("command"),
				loginId = doc.getString("loginId"),
			)
		}

		fun toData() = ClusterJobLaunchResultData(
			command,
			out,
			success = jobId != null
		)
	}

	fun create(): String {
		// assign the id up front so large command payloads can be stored on the filesystem
		val dbid = ObjectId().toStringId()
		Database.instance.cluster.launches.create(dbid) {
			set("osUsername", osUsername)
			set("userProperties", userProperties)
			set("container", containerId)
			set("commands", Commands.toMongoField(dbid, commands))
			set("dir", dir.toString())
			set("env", env.map { it.toList() })
			set("args", args)
			set("deps", deps)
			set("owner", ownerId)
			set("name", webName)
			set("clusterName", clusterName)
			set("type", type)
			set("template", template)
			set("listener", ownerListener?.id)
			loginId?.let { set("loginId", it) }
			containerPath?.let { set("containerPath", it) }
			codePath?.let { set("codePath", it) }
		}
		this.id = dbid
		return dbid
	}

	/** Records the login node that will own this job, including on the launch document once it exists. */
	fun assignLogin(loginId: String) {
		this.loginId = loginId
		val dbid = id ?: return
		Database.instance.cluster.launches.update(dbid, set("loginId", loginId))
	}

	fun getLog(arrayId: Int? = null): Log? =
		getLog(idOrThrow, arrayId)

	/** Whether someone pressed Stop on this job: Stop pushes Canceling onto the base job, also for array jobs. */
	fun stopRequested(arrayId: Int? = null): Boolean =
		getLog()?.wasCanceled() == true
			|| (arrayId != null && getLog(arrayId)?.wasCanceled() == true)

	fun getLogOrThrow(arrayId: Int? = null): Log =
		getLog(arrayId) ?: throw NoSuchElementException("no log for SLURM job $id")

	/**
	 * True when live stream-log clients should treat this cluster job as finished.
	 *
	 * A result is the usual sign, but not the only one: a job whose history is terminal has stopped
	 * whether or not anything got as far as recording one, which is what a failed submit and a cancel
	 * that beat the launch both look like. Without this the stream would go on claiming to be live for
	 * a job that will never say another word.
	 */
	fun isStreamLogComplete(): Boolean {
		val log = getLog() ?: return false
		if (log.isTerminal()) {
			return true
		}
		if (!commands.isArray) {
			return log.result != null
		}
		val progress = log.arrayProgress ?: return false
		val size = commands.arraySize ?: return false
		return progress.numEnded == size
			|| (log.wasCanceled() && progress.numStarted == progress.numEnded)
	}

	/** Representative result for stream-log init/end once [isStreamLogComplete] is true. */
	fun aggregateStreamLogResult(): Result? {
		val log = getLog()
			?: return null
		if (!isStreamLogComplete()) {
			return null
		}
		// the fallback stands in for a stream that ended without a result of its own, so that a job
		// which stopped before it could record one still reads as over rather than as still running
		val fallbackType = log.resultTypeFromHistory()
		if (!commands.isArray) {
			return log.result
				?: Result(type = fallbackType, out = null)
		}
		val arraySize = commands.arraySize ?: return null
		val aggregatedType = (1 .. arraySize)
			.map { i -> getLog(i)?.result?.type ?: fallbackType }
			.reduce { acc, type ->
				when (acc) {
					ClusterJobResultType.Success -> when (type) {
						ClusterJobResultType.Success -> acc
						else -> type
					}
					else -> acc
				}
			}
		val exitCode = (1 .. arraySize)
			.mapNotNull { getLog(it)?.result?.exitCode }
			.firstOrNull { it != 0 }
		return Result(type = aggregatedType, out = null, exitCode = exitCode)
	}

	/**
	 * The result to report for one stream - an array element's when [arrayId] is given, the whole
	 * job's when not - or null while that stream can still say more.
	 *
	 * An element reports its own result, so that one which has finished stops looking live while its
	 * siblings are still going. It falls back to the job's once the job is over: an element that never
	 * ran, because the submit failed or the array was canceled first, has no result of its own and is
	 * not waiting for one either.
	 */
	fun streamLogResult(arrayId: Int?): Result? {
		if (arrayId == null) {
			return aggregateStreamLogResult()
		}
		return getLog(arrayId)?.result
			?: aggregateStreamLogResult()
	}

	fun pushHistory(status: Status, arrayId: Int? = null) {
		Database.instance.cluster.log.update(idOrThrow, arrayId,
			push("history", HistoryEntry(status).toDBList())
		)
	}

	fun pushFailure(entry: FailureEntry, arrayId: Int? = null) {
		Database.instance.cluster.log.update(idOrThrow, arrayId,
			push("failures", entry.toDoc())
		)
	}

	data class Result(
		val type: ClusterJobResultType,
		val out: String?,
		val cancelReason: String? = null,
		val exitCode: Int? = null
	) {

		fun toDoc() = Document().apply {
			set("type", type.id)
			set("out", out)
			cancelReason?.let { set("cancelReason", it) }
			exitCode?.let { set("exitCode", it) }
		}

		companion object {

			fun fromDoc(doc: Document) = Result(
				type = doc.getString("type")
					?.let { id -> ClusterJobResultType.values().find { it.id == id } }
					?: ClusterJobResultType.Failure,
				out = doc.getString("out"),
				cancelReason = doc.getString("cancelReason"),
				exitCode = doc.getInteger("exitCode")
			)

			/** non-zero exit codes indicate failure */
			fun isSuccess(exitCode: Int): Boolean =
				exitCode == 0
		}

		fun applyExitCode(exitCode: Int?): Result {

			// no exit code? no changes
			if (exitCode == null) {
				return this
			}

			// if the exit code indicates a failure, update the result type
			if (type == ClusterJobResultType.Success && !isSuccess(exitCode)) {
				return copy(type = ClusterJobResultType.Failure, exitCode = exitCode)
			}

			// otherwise, just add the exit code with no other changes
			return copy(exitCode = exitCode)
		}

		fun applyOutputSignals(): Result {
			if (type != ClusterJobResultType.Success || out.isNullOrBlank()) {
				return this
			}

			val failurePatterns = listOf(
				Regex("""ERROR\(S\):"""),
				Regex("""nextPYP \([^)]+\) failed"""),
				Regex("""Warp/M command failed"""),
			)
			return if (failurePatterns.any { it.containsMatchIn(out) }) {
				copy(type = ClusterJobResultType.Failure)
			} else {
				this
			}
		}

		/**
		 * A job that ended after someone asked to stop it was canceled, even when nothing in its output says so
		 * or it exited nonzero. Apply before [applyExitCode]. A failure its output or a failure report showed stays a failure.
		 */
		fun applyCancelRequest(cancelRequested: Boolean): Result =
			if (cancelRequested && type != ClusterJobResultType.Failure) {
				copy(type = ClusterJobResultType.Canceled)
			} else {
				this
			}

		fun applyFailures(clusterJob: ClusterJob, arrayId: Int?): Result {

			val log = clusterJob.getLog(arrayId)
				?: return this

			return if (log.failures.isNotEmpty()) {
				copy(type = ClusterJobResultType.Failure)
			} else {
				this
			}
		}
	}


	interface Listener {
		suspend fun onSubmit(clusterJob: ClusterJob) {}
		suspend fun onStart(ownerId: String?, dbid: String) {}
		suspend fun onStartArray(ownerId: String?, dbid: String, arrayId: Int, numStarted: Int) {}
		suspend fun onEndArray(ownerId: String?, dbid: String, arrayId: Int, numEnded: Int, numCanceled: Int, numFailed: Int) {}
		suspend fun onEnd(ownerId: String?, dbid: String, resultType: ClusterJobResultType) {}
	}


	fun batchPath(): Path =
		batchDir.resolve("batch-$idOrThrow.sh")

	/**
	 * Get the path to the output file.
	 * Useful for reading cluster job output.
	 */
	fun outPath(arrayIndex: Int? = null): Path =
		if (commands.isArray) {
			if (arrayIndex == null) {
				throw IllegalArgumentException("array job requires array index")
			}
			logDir.resolve("out-$idOrThrow.$arrayIndex.log")
		} else {
			logDir.resolve("out-$idOrThrow.log")
		}

	/**
	 * Reads the output of a finished job (or array element) for the database, see [OutputLimits].
	 *
	 * The file is deleted when all of it was read. When only its start and end were, it is left in place,
	 * since it is then the only complete copy, and [deleteLogFiles] removes it with the job.
	 */
	suspend fun readOutput(arrayIndex: Int? = null): String {
		val path = outPath(arrayIndex)
		val output = path.readOutputAs(osUsername)
		if (!output.truncated) {
			path.deleteAs(osUsername)
		}
		return output.text(path)
	}

	/**
	 * Create a path to describe where the output file should be written.
	 * Useful for launching cluster jobs.
	 */
	fun outPathMask(): Path =
		if (commands.isArray) {
			logDir.resolve("out-$idOrThrow.%a.log")
		} else {
			logDir.resolve("out-$idOrThrow.log")
		}

	fun delete() {

		val jobId = idOrThrow

		// delete on-disk cluster output logs
		deleteLogFiles()

		// delete streamed pyp logs and database entries
		Database.instance.pypLog.deleteAll(jobId)
		Database.instance.cluster.log.delete(jobId)
		commands.arraySize?.let { arraySize ->
			for (i in 0 until arraySize) {
				Database.instance.cluster.log.delete(jobId, i)
			}
		}
		Database.instance.cluster.launches.delete(jobId)

		// wipe the id
		id = null
	}

	private fun deleteLogFiles() {
		val jobId = idOrThrow
		val prefix = "out-$jobId"
		try {
			for (file in logDir.listFiles()) {
				val name = file.fileName.toString()
				if (name == "$prefix.log" || (name.startsWith("$prefix.") && name.endsWith(".log"))) {
					file.delete()
				}
			}
		} catch (t: Throwable) {
			Backend.log.warn("Failed to delete cluster job log files for $jobId", t)
		}
	}

	data class Dependency(
		val dependencyId: String,
		val launchId: String?
	) {

		val launchIdOrThrow: String get() =
			launchId
				?: throw NoSuchElementException("dependency job with id=$dependencyId not launched yet")
	}

	/**
	 * Resolve the job's dependency ids (that refer to micromon targets)
	 * into launch ids (that refer to cluster scheduler (eg SLURM) targets).
	 *
	 * A resolved id is only returned if the job has already been launched.
	 * Unlaunched jobs will have null resolved ids.
	 */
	fun dependencies(): List<Dependency> =
		deps.map { depId ->

			// Sometimes, pyp puts `_N` on the end of the dependency id to signal a dependency
			// on the Nth element in an array job. The database doesn't know anything about that,
			// so take it off before jobId resolution.
			val (depIdJob, depIdArray) = depId
				.split('_')
				.let { it[0] to it.getOrNull(1) }

			var launchId = Database.instance.cluster.log.get(depIdJob)
				?.let { Log.fromDoc(it) }
				?.launchResult
				?.jobId
				?.toString()

			// But then put the `_N` back on before giving the IDs to the cluster.
			if (depIdArray != null) {
				launchId = "${launchId}_$depIdArray"
			}

			Dependency(depId, launchId)
		}

	fun templateName(): String? =
		try {
			Config.instance.slurm?.let { config ->
				template?.let {
					Template.Key(config, it)
						.toTemplateOrThrow()
						.readData()
						.title
				}
			}
		} catch (t: Throwable) {
			// can't read the template metadata, so use the path
			template
		}

	fun toData(): ClusterJobLog {

		// load the main log
		val log = try {
			getLog()
		} catch (t: Throwable) {
			org.slf4j.LoggerFactory.getLogger(ClusterJob::class.java)
				.warn("Could not read the stored log for $id", t)
			null
		}
		val failedArrayIds = try {
			Database.instance.cluster.log.findArrayIdsByResultType(idOrThrow, ClusterJobResultType.Failure)
				.sorted()
		} catch (t: Throwable) {
			org.slf4j.LoggerFactory.getLogger(ClusterJob::class.java)
				.warn("Could not list failed array elements for $id", t)
			emptyList()
		}

		return ClusterJobLog(
			representativeCommand = runCatching { commands.representativeCommand() }.getOrDefault(""),
			commandParams = runCatching { commands.params() }.getOrNull(),
			submitFailure = log?.submitFailure,
			template = templateName(),
			launchScript = log?.launchScript,
			launchResult = log?.launchResult?.toData(),
			resultType = log?.result?.type,
			exitCode = log?.result?.exitCode,
			log = log?.result?.out?.collapseProgress(),
			arraySize = runCatching { commands.arraySize }.getOrNull(),
			failedArrayIds = failedArrayIds
		)
	}


	companion object {

		fun get(dbId: String): ClusterJob? =
			fromDoc(Database.instance.cluster.launches.get(dbId))

		/**
		 * The directory, user, and owner of a job, without its command list.
		 *
		 * A split job's commands are one line per micrograph or tilt series. Reading a single series
		 * log only needs to know where the project is and who may read it.
		 */
		/**
		 * The files one array element runs, without loading every other element's commands.
		 *
		 * A split job stores one command per file, grouped by bundle. Asking for one group is what the
		 * series menu needs. Commands that were spilled out of the launch document are read in full,
		 * since the file is not indexed by element.
		 */
		fun seriesFileNames(dbId: String, arrayId: Int): List<String> {
			if (arrayId < 1) {
				return emptyList()
			}
			return try {
				val doc = Database.instance.cluster.launches.commandGroup(dbId, arrayId - 1)
					?: return emptyList()
				when (doc.getString("type")) {
					CommandsGrid.ID -> {
						val group = doc.get("group") as? List<*> ?: return emptyList()
						commandFileNames(group.mapNotNull { it as? String })
					}
					Commands.EXTERNAL_ID ->
						get(dbId)?.commands?.arrayElementNames()?.getOrNull(arrayId - 1).orEmpty()
					else -> emptyList()
				}
			} catch (t: Throwable) {
				org.slf4j.LoggerFactory.getLogger(ClusterJob::class.java)
					.warn("Could not read file names for array element $arrayId of $dbId", t)
				emptyList()
			}
		}

		fun locate(dbId: String): ClusterJob? {
			val doc = Database.instance.cluster.launches.get(
				dbId,
				Projections.include("_id", "osUsername", "dir", "owner"),
			) ?: return null
			val dir = doc.getString("dir") ?: return null
			return ClusterJob(
				osUsername = doc.getString("osUsername"),
				containerId = null,
				commands = CommandsScript(emptyList(), null),
				dir = Paths.get(dir),
				ownerId = doc.getString("owner"),
			).apply {
				id = doc.getObjectId("_id").toStringId()
			}
		}

		fun getOrThrow(dbId: String): ClusterJob =
			get(dbId)
				?: throw NoSuchElementException("No cluster job found with id=$dbId")

		fun getByOwner(ownerId: String): List<ClusterJob> =
			Database.instance.cluster.launches.getByOwner(ownerId)
				.mapNotNull { fromDoc(it) }

		fun getByMicromonJob(jobId: String): List<ClusterJob> =
			Database.instance.cluster.launches.getByOwnerPrefix("$jobId/")
				.mapNotNull { fromDoc(it) }

		fun find(
			ownerId: String? = null,
			clusterName: String? = null,
			clusterNames: List<String>? = null,
			notClusterName: List<String>? = null
		): List<ClusterJob> =
			Database.instance.cluster.launches.find(ownerId, clusterName, clusterNames, notClusterName)
				.mapNotNull { fromDoc(it) }

		fun fromDoc(doc: Document?): ClusterJob? {
			if (doc == null) {
				return null
			}
			return ClusterJob(
				osUsername = doc.getString("osUsername"),
				userProperties = doc.getMap<String>("userProperties"),
				containerId = doc.getString("container"),
				commands = Commands.fromStored(doc.get("commands")),
				dir = Paths.get(doc.getString("dir")),
				env = doc.getList("env", List::class.java)
					?.map { EnvVar(it[0] as String, it[1] as String) }
					?: emptyList(),
				args = doc.getListOfStrings("args") ?: emptyList(),
				deps = doc.getListOfStrings("deps") ?: emptyList(),
				ownerId = doc.getString("owner"),
				// older versions of the listener field were Long values
				// if we see any old long values, just ignore them
				ownerListener = ownerListeners.find(doc["listener"] as? String),
				webName = doc.getString("name"),
				clusterName = doc.getString("clusterName"),
				type = doc.getString("type"),
				template = doc.getString("template"),
				loginId = doc.getString("loginId"),
				containerPath = doc.getString("containerPath"),
				codePath = doc.getString("codePath")
			).apply {
				id = doc.getObjectId("_id").toStringId()
			}
		}

		fun getLog(clusterJobId: String, arrayId: Int? = null): Log? =
			Database.instance.cluster.log.get(clusterJobId, arrayId)
				?.let { Log.fromDoc(it) }

		fun getLogs(clusterJobIds: Collection<String>): Map<String, Log> =
			Database.instance.cluster.log.getMany(clusterJobIds)
				.mapValues { Log.fromDoc(it.value) }

		private fun List<HistoryEntry>.toDBList() =
			map { it.toDBList() }

		// NOTE: listeners get added and iterated over by multiple threads,
		// so we need to use a synchronized hash map implementation here
		private val listeners = ConcurrentHashMap<Long,Listener>()

		fun listeners(): Collection<Listener> =
			listeners.values

		/**
		 * Calls [block] for every listener, and keeps going when one of them fails.
		 *
		 * One listener is one open page, more or less. A page that went away at the wrong moment
		 * must not keep the other pages from hearing the event, nor keep the caller from
		 * finishing its own bookkeeping, like telling a job's owner that the job ended.
		 */
		suspend fun notifyListeners(block: suspend (Listener) -> Unit) {
			for (listener in listeners.values) {
				try {
					block(listener)
				} catch (t: Throwable) {
					// if the caller itself was cancelled, there's no point in going on
					coroutineContext.ensureActive()
					Backend.log.error("A cluster job listener failed, continuing with the others", t)
				}
			}
		}

		/**
		 * Listen in on all the ClusterLog traffic, for curiosity's sake.
		 * It's not crucial that any particular event is received by anyone in particular.
		 */
		fun addListener(listener: Listener): Long {
			val id = listeners.uniqueKey()
			listeners[id] = listener
			return id
		}

		fun removeListener(id: Long) {
			listeners.remove(id)
		}

		class OwnerListeners {

			private val listeners = ArrayList<OwnerListener>()

			fun add(listener: OwnerListener) {

				// don't add it more than once
				if (listeners.any { it === listener }) {
					return
				}

				listeners.add(listener)
			}

			fun find(id: String?) =
				listeners.find { it.id == id }
		}
		val ownerListeners = OwnerListeners()

		/**
		 * This dir should be created by the install process.
		 * We should never need to create it from the website process.
		 */
		val batchDir get() = Config.instance.web.sharedDir.resolve("batch")

		/**
		 * This dir should be created by the install process.
		 * We should never need to create it from the website process.
		 */
		val logDir get() = Config.instance.web.sharedDir.resolve("log")
	}
}


/** Failure before Canceled before Success; null for no endings at all. */
fun worstResultType(types: Collection<ClusterJobResultType>): ClusterJobResultType? =
	when {
		types.isEmpty() -> null
		ClusterJobResultType.Failure in types -> ClusterJobResultType.Failure
		ClusterJobResultType.Canceled in types -> ClusterJobResultType.Canceled
		else -> ClusterJobResultType.Success
	}


/** One cluster job of an owner, as far as rolling up the owner's ending goes. */
data class ClusterJobAttempt(
	/** what the job does, e.g. its cluster name: a later job of the same kind is a retry of an earlier one */
	val kind: String?,
	val submittedAt: Long,
	val resultType: ClusterJobResultType
)

/**
 * The ending of an owner (a block run, say) over all its cluster jobs, not the one that ended last:
 * a split whose tasks all failed fails the run even when the merge after it ended cleanly.
 *
 * When pyp's merge finds missing outputs it submits a new split and merge (slurm_merge_retries),
 * so only the newest job of each kind counts: a retry that succeeded supersedes the failed attempt.
 */
fun rollUpAttempts(attempts: List<ClusterJobAttempt>): ClusterJobResultType? =
	worstResultType(
		attempts
			.groupBy { it.kind }
			.values
			.map { sameKind -> sameKind.maxByOrNull { it.submittedAt }!!.resultType }
	)
