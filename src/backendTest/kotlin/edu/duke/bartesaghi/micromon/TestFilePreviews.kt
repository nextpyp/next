package edu.duke.bartesaghi.micromon

import edu.duke.bartesaghi.micromon.FilePreviews.Cache
import edu.duke.bartesaghi.micromon.FilePreviews.Key
import edu.duke.bartesaghi.micromon.FilePreviews.Outcome
import edu.duke.bartesaghi.micromon.services.FilePreview
import edu.duke.bartesaghi.micromon.services.FilePreviewInfo
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeout
import java.nio.ByteBuffer
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicInteger


class TestFilePreviews : FunSpec({

	fun stream(description: String, image: ByteArray): ByteArray {
		val json = description.toByteArray(Charsets.UTF_8)
		return FilePreviews.MARKER +
			ByteBuffer.allocate(8).putInt(json.size).putInt(image.size).array() +
			json +
			image
	}

	fun ok(bytes: Int = 100): Outcome.Ok =
		Outcome.Ok(FilePreviews.Preview(FilePreviewInfo("mrc", 8, 8), ByteArray(bytes)))


	context("supported files") {

		test("goes by extension, whatever its case") {
			FilePreview.supports("movie.mrc") shouldBe true
			FilePreview.supports("stack.MRCS") shouldBe true
			FilePreview.supports("FoilHole_1_Fractions.mrc.eer") shouldBe true
			FilePreview.supports("frames.tiff") shouldBe true
			FilePreview.supports("CountRef.dm4") shouldBe true
			FilePreview.supports("tomogram.rec") shouldBe true
		}

		test("leaves everything else alone") {
			FilePreview.supports("particles.star") shouldBe false
			FilePreview.supports("mrc") shouldBe false
			FilePreview.supports("movie.mrc.bz2") shouldBe false
			FilePreview.supports("") shouldBe false
		}
	}


	context("caption") {

		test("single image") {
			FilePreviewInfo("mrc", 4096, 4096).caption() shouldBe "4096 × 4096"
		}

		test("middle slice of a volume, counted from one") {
			FilePreviewInfo("mrc", 928, 928, 464, FilePreviewInfo.MODE_SLICE, section = 232, pixelA = 13.68)
				.caption() shouldBe "928 × 928 × 464 · slice 233 · 13.68 Å/px"
		}

		test("a slice across X or Y names its plane") {
			FilePreviewInfo("mrc", 512, 124, 720, FilePreviewInfo.MODE_SLICE, section = 62, axis = "y")
				.caption() shouldBe "512 × 124 × 720 · XZ slice 63"
			FilePreviewInfo("mrc", 124, 512, 720, FilePreviewInfo.MODE_SLICE, section = 62, axis = "x")
				.caption() shouldBe "124 × 512 × 720 · YZ slice 63"
			FilePreviewInfo("mrc", 512, 512, 100, FilePreviewInfo.MODE_SLICE, section = 50, axis = "z")
				.caption() shouldBe "512 × 512 × 100 · slice 51"
		}

		test("average of a movie") {
			FilePreviewInfo("tiff", 5760, 4092, 56, FilePreviewInfo.MODE_AVERAGE, frames = 56)
				.caption() shouldBe "5760 × 4092 × 56 · average of 56 frames"
		}

		test("average that ran out of time says how far it got") {
			FilePreviewInfo("mrc", 4096, 4096, 300, FilePreviewInfo.MODE_AVERAGE, frames = 120, partial = true)
				.caption() shouldBe "4096 × 4096 × 300 · average of the first 120 frames"
		}

		test("average of the middle frames names them, counted from one") {
			FilePreviewInfo("eer", 4096, 4096, 434, FilePreviewInfo.MODE_AVERAGE, frames = 22, firstFrame = 214)
				.caption() shouldBe "4096 × 4096 × 434 · average of frames 215–236"
			FilePreviewInfo("tiff", 5760, 4092, 3, FilePreviewInfo.MODE_AVERAGE, frames = 1, firstFrame = 1)
				.caption() shouldBe "5760 × 4092 × 3 · frame 2"
			FilePreviewInfo("mrc", 4096, 4096, 60, FilePreviewInfo.MODE_AVERAGE, frames = 2, firstFrame = 28, partial = true)
				.caption() shouldBe "4096 × 4096 × 60 · average of frames 29–30, stopped early"
		}

		test("pixel size keeps two decimals") {
			FilePreviewInfo("mrc", 10, 10, pixelA = 1.0).caption() shouldBe "10 × 10 · 1.00 Å/px"
			FilePreviewInfo("mrc", 10, 10, pixelA = 0.826).caption() shouldBe "10 × 10 · 0.83 Å/px"
			FilePreviewInfo("mrc", 10, 10, pixelA = 0.0).caption() shouldBe "10 × 10"
		}
	}


	context("command") {

		val path = Paths.get("/data/set 1/movie; rm -rf x.mrc")
		val binds = listOf(Paths.get("/data"), Paths.get("/nfs/lab"))
		val container = Paths.get("/shared/containers/pyp.sif")

		test("limits its own time, binds read-only, and passes the path as one argument") {
			val cmd = FilePreviews.command(path, binds, Paths.get("/shared/os-users/ada"), container, null)
			cmd.program shouldBe "timeout"
			cmd.args.shouldContainInOrder(
				"-k", "2", FilePreviews.KILL_SECONDS.toString(),
				"nice", "-n", FilePreviews.NICENESS.toString(),
				"ionice", "-t", "-c", "2", "-n", "7",
				"apptainer", "--quiet", "exec", "--no-home",
				"--bind=/data:/data:ro",
				"--bind=/nfs/lab:/nfs/lab:ro",
				"--bind=/shared/os-users/ada:/shared/os-users/ada:ro",
				"/shared/containers/pyp.sif",
				"/opt/pyp/bin/run/preview"
			)
			// nothing after the end of options but the path, spaces and all
			cmd.args.takeLast(2) shouldBe listOf("--", path.toString())
			cmd.args shouldContain "--cancel-on-stdin-close"
			cmd.args.shouldContainInOrder("--max-seconds", FilePreviews.TOOL_SECONDS.toString())
		}

		test("the tool gives up before anything has to stop it") {
			(FilePreviews.TOOL_SECONDS < FilePreviews.KILL_SECONDS) shouldBe true
			(FilePreviews.KILL_SECONDS*1000L < FilePreviews.WAIT_MS) shouldBe true
		}

		test("runs on half the processors, but never fewer than one user may use, nor more than the cap") {
			FilePreviews.maxRunning(1) shouldBe FilePreviews.MAX_PER_OWNER
			FilePreviews.maxRunning(2) shouldBe 2
			FilePreviews.maxRunning(4) shouldBe 2
			FilePreviews.maxRunning(8) shouldBe 4
			FilePreviews.maxRunning(12) shouldBe 6
			FilePreviews.maxRunning(128) shouldBe FilePreviews.MAX_RUNNING
		}

		test("pyp's code goes over the container's copy, and its programs stay") {
			val cmd = FilePreviews.command(path, binds, null, container, "/home/dev/pyp")
			cmd.args.shouldContainAll(
				"--bind=/home/dev/pyp/src:/opt/pyp/src:ro",
				"--bind=/home/dev/pyp/bin:/opt/pyp/bin:ro",
				"--bind=/home/dev/pyp/config:/opt/pyp/config:ro",
				"--bind=/home/dev/pyp/nextpyp.toml:/opt/pyp/nextpyp.toml:ro"
			)
			cmd.args.none { it.endsWith(":/opt/pyp:ro") || "/opt/pyp/external" in it } shouldBe true
			cmd.args.none { it.startsWith("--bind=/shared/os-users") } shouldBe true
		}

		test("without a code folder the container's own tool runs") {
			val cmd = FilePreviews.command(path, binds, null, container, null)
			cmd.args.none { "/opt/pyp" in it && it.startsWith("--bind=") } shouldBe true
		}

		test("a folder the bind syntax can't express is left out rather than misread") {
			val cmd = FilePreviews.command(path, listOf(Paths.get("/data"), Paths.get("/odd:name"), Paths.get("/a,b")), null, container, null)
			cmd.args shouldContain "--bind=/data:/data:ro"
			cmd.args.count { it.startsWith("--bind=") } shouldBe 1
		}
	}


	context("tool output") {

		val description = """{"format":"mrc","nx":928,"ny":928,"nz":464,"mode":"slice","section":232,"dtype":"int16","size":799179776,"mtimeNs":1686589839621387000,"pixelA":13.68,"width":464,"height":464}"""
		val image = ByteArray(300) { it.toByte() }

		test("reads the description and the image") {
			val output = FilePreviews.parseOutput(stream(description, image)).shouldNotBeNull()
			output.description shouldBe description
			output.image.toList() shouldBe image.toList()
		}

		test("finds the result among whatever else was printed") {
			val noisy = "helper: running command\n".toByteArray() + stream(description, image) + "\nhelper: done\n".toByteArray()
			val output = FilePreviews.parseOutput(noisy).shouldNotBeNull()
			output.description shouldBe description
			output.image.size shouldBe image.size
		}

		test("rejects output with no result in it") {
			FilePreviews.parseOutput(ByteArray(0)).shouldBeNull()
			FilePreviews.parseOutput("bash: /opt/pyp/bin/run/preview: No such file or directory\n".toByteArray()).shouldBeNull()
			FilePreviews.parseOutput(FilePreviews.MARKER).shouldBeNull()
		}

		test("rejects a result that was cut short") {
			val whole = stream(description, image)
			FilePreviews.parseOutput(whole.copyOf(whole.size - 1)).shouldBeNull()
			FilePreviews.parseOutput(whole.copyOf(FilePreviews.MARKER.size + 4)).shouldBeNull()
		}

		test("rejects lengths that make no sense") {
			val bad = FilePreviews.MARKER + ByteBuffer.allocate(8).putInt(-1).putInt(5).array() + ByteArray(50)
			FilePreviews.parseOutput(bad).shouldBeNull()
			val huge = FilePreviews.MARKER + ByteBuffer.allocate(8).putInt(Int.MAX_VALUE).putInt(Int.MAX_VALUE).array() + ByteArray(50)
			FilePreviews.parseOutput(huge).shouldBeNull()
		}

		test("a description becomes what the browser is told, without the tool's extra fields") {
			val outcome = FilePreviews.interpret(FilePreviews.ToolOutput(description, image))
			val preview = outcome.shouldBeInstanceOf<Outcome.Ok>().preview
			preview.info shouldBe FilePreviewInfo("mrc", 928, 928, 464, "slice", section = 232, pixelA = 13.68)
			preview.image.size shouldBe image.size
			preview.infoJson.contains("mtimeNs") shouldBe false
			// goes out as a response header
			preview.infoJson.all { it.code in 32..126 } shouldBe true
		}

		test("the tool's reason for not making a preview is passed on") {
			val outcome = FilePreviews.interpret(FilePreviews.ToolOutput("""{"error":"The file is not an EER movie","kind":"unsupported"}""", ByteArray(0)))
			outcome.shouldBeInstanceOf<Outcome.Unavailable>().reason shouldBe "The file is not an EER movie"
		}

		test("anything unreadable is a plain failure") {
			FilePreviews.interpret(FilePreviews.ToolOutput("not json", image))
				.shouldBeInstanceOf<Outcome.Unavailable>().reason shouldBe FilePreviews.UNAVAILABLE
			FilePreviews.interpret(FilePreviews.ToolOutput("""{"nx":"wide"}""", image))
				.shouldBeInstanceOf<Outcome.Unavailable>()
			FilePreviews.interpret(FilePreviews.ToolOutput(description, ByteArray(0)))
				.shouldBeInstanceOf<Outcome.Unavailable>()
		}
	}


	context("cache") {

		val key = Key("ada", "/data/movie.mrc")
		val stamp = Cache.Stamp(1000, 5000)

		test("answers while the file looks the same") {
			val cache = Cache(maxBytes = 1_000_000)
			val preview = ok()
			cache.put(key, stamp, preview)
			cache.get(key, stamp) shouldBeSameInstanceAs preview
		}

		test("forgets a preview when the file's size or time changes") {
			val cache = Cache(maxBytes = 1_000_000)
			cache.put(key, stamp, ok())
			cache.get(key, stamp.copy(size = 1001)).shouldBeNull()
			cache.put(key, stamp, ok())
			cache.get(key, stamp.copy(mtimeMs = 5001)).shouldBeNull()
			cache.size shouldBe 0
			cache.bytes shouldBe 0
		}

		test("never answers one user with another's preview") {
			val cache = Cache(maxBytes = 1_000_000)
			cache.put(key, stamp, ok())
			cache.get(Key("bob", key.path), stamp).shouldBeNull()
		}

		test("trusts a preview only briefly when the file's time can't be seen") {
			var now = 0L
			val cache = Cache(maxBytes = 1_000_000, unverifiedTtlMs = 300_000, clock = { now })
			val unseen = Cache.Stamp(1000, null)
			cache.put(key, unseen, ok())
			now = 299_999
			cache.get(key, unseen).shouldNotBeNull()
			now = 300_000
			cache.get(key, unseen).shouldBeNull()
		}

		test("keeps a preview indefinitely when the file's time can be seen") {
			var now = 0L
			val cache = Cache(maxBytes = 1_000_000, clock = { now })
			cache.put(key, stamp, ok())
			now = 86_400_000
			cache.get(key, stamp).shouldNotBeNull()
		}

		test("retries a failure after a while") {
			var now = 0L
			val cache = Cache(maxBytes = 1_000_000, failureTtlMs = 60_000, clock = { now })
			cache.put(key, stamp, Outcome.Unavailable("no"))
			now = 59_999
			cache.get(key, stamp).shouldBeInstanceOf<Outcome.Unavailable>()
			now = 60_000
			cache.get(key, stamp).shouldBeNull()
		}

		test("does not remember that a preview was superseded") {
			val cache = Cache(maxBytes = 1_000_000)
			cache.put(key, stamp, Outcome.Superseded)
			cache.get(key, stamp).shouldBeNull()
		}

		test("stays within its size by dropping what was used least recently") {
			val each = 1000 + Cache.ENTRY_OVERHEAD
			val cache = Cache(maxBytes = each*3)
			val keys = (0 until 4).map { Key("ada", "/data/$it.mrc") }
			for (k in keys.take(3)) {
				cache.put(k, stamp, ok(1000))
			}
			// use the oldest, so the second becomes the one to drop
			cache.get(keys[0], stamp).shouldNotBeNull()
			cache.put(keys[3], stamp, ok(1000))

			cache.size shouldBe 3
			cache.bytes shouldBe each*3
			cache.get(keys[1], stamp).shouldBeNull()
			cache.get(keys[0], stamp).shouldNotBeNull()
			cache.get(keys[2], stamp).shouldNotBeNull()
			cache.get(keys[3], stamp).shouldNotBeNull()
		}

		test("replacing an entry does not count it twice") {
			val cache = Cache(maxBytes = 1_000_000)
			cache.put(key, stamp, ok(1000))
			cache.put(key, stamp, ok(2000))
			cache.size shouldBe 1
			cache.bytes shouldBe 2000 + Cache.ENTRY_OVERHEAD
		}

		test("does not keep something larger than the whole cache") {
			val cache = Cache(maxBytes = 1000)
			cache.put(key, stamp, ok(5000))
			cache.size shouldBe 0
		}
	}


	context("scheduler") {

		val scope = CoroutineScope(Dispatchers.Default)

		fun key(owner: String, n: Int) = Key(owner, "/data/$n.mrc")

		/** a preview that runs until released, or until told to stop */
		class Job {
			val started = CompletableDeferred<Unit>()
			val release = CompletableDeferred<Outcome>()
			suspend fun run(stop: CompletableDeferred<Unit>): Outcome {
				started.complete(Unit)
				return kotlinx.coroutines.selects.select {
					release.onAwait { it }
					stop.onAwait { Outcome.Superseded }
				}
			}
		}

		test("requests for the same preview share one run") {
			val scheduler = FilePreviews.Scheduler(scope, maxPerOwner = 2, maxRunning = 6)
			val job = Job()
			val runs = AtomicInteger()
			val make: suspend (CompletableDeferred<Unit>) -> Outcome = { stop ->
				runs.incrementAndGet()
				job.run(stop)
			}
			val first = scope.async { scheduler.get(key("ada", 1), make) }
			withTimeout(5000) { job.started.await() }
			val second = scope.async { scheduler.get(key("ada", 1), make) }
			val preview = ok()
			job.release.complete(preview)
			withTimeout(5000) { listOf(first, second).awaitAll() }.forEach { it shouldBeSameInstanceAs preview }
			runs.get() shouldBe 1
		}

		test("a user's newest request starts at once and stops their oldest") {
			val scheduler = FilePreviews.Scheduler(scope, maxPerOwner = 2, maxRunning = 6)
			val jobs = List(3) { Job() }
			val results = jobs.mapIndexed { i, job ->
				scope.async { scheduler.get(key("ada", i)) { stop -> job.run(stop) } }
					.also { withTimeout(5000) { job.started.await() } }
			}
			// the third pushed the first out
			withTimeout(5000) { results[0].await() } shouldBe Outcome.Superseded
			results[1].isCompleted shouldBe false
			results[2].isCompleted shouldBe false

			val preview = ok()
			jobs[1].release.complete(preview)
			jobs[2].release.complete(preview)
			withTimeout(5000) { results[1].await() } shouldBeSameInstanceAs preview
			withTimeout(5000) { results[2].await() } shouldBeSameInstanceAs preview
		}

		test("asking again for a running preview makes it the newest, not the next to stop") {
			val scheduler = FilePreviews.Scheduler(scope, maxPerOwner = 2, maxRunning = 6)
			val jobs = List(3) { Job() }
			val first = scope.async { scheduler.get(key("ada", 0)) { stop -> jobs[0].run(stop) } }
			withTimeout(5000) { jobs[0].started.await() }
			val second = scope.async { scheduler.get(key("ada", 1)) { stop -> jobs[1].run(stop) } }
			withTimeout(5000) { jobs[1].started.await() }
			// wanted again
			val again = scope.async { scheduler.get(key("ada", 0)) { error("already running") } }
			// give the repeat request time to register before the third arrives
			kotlinx.coroutines.delay(200)
			val third = scope.async { scheduler.get(key("ada", 2)) { stop -> jobs[2].run(stop) } }
			withTimeout(5000) { jobs[2].started.await() }

			withTimeout(5000) { second.await() } shouldBe Outcome.Superseded
			val preview = ok()
			jobs[0].release.complete(preview)
			jobs[2].release.complete(preview)
			withTimeout(5000) { listOf(first, again, third).awaitAll() }.forEach { it shouldBeSameInstanceAs preview }
		}

		test("one user's requests never stop another's") {
			val scheduler = FilePreviews.Scheduler(scope, maxPerOwner = 1, maxRunning = 6)
			val ada = Job()
			val bob = Job()
			val adaResult = scope.async { scheduler.get(key("ada", 1)) { stop -> ada.run(stop) } }
			withTimeout(5000) { ada.started.await() }
			val bobResult = scope.async { scheduler.get(key("bob", 1)) { stop -> bob.run(stop) } }
			withTimeout(5000) { bob.started.await() }
			adaResult.isCompleted shouldBe false

			val preview = ok()
			ada.release.complete(preview)
			bob.release.complete(preview)
			withTimeout(5000) { listOf(adaResult, bobResult).awaitAll() }.forEach { it shouldBeSameInstanceAs preview }
		}

		test("a stopped preview can be asked for again") {
			val scheduler = FilePreviews.Scheduler(scope, maxPerOwner = 1, maxRunning = 6)
			val first = Job()
			// slow to notice it was stopped, as a real process would be
			val lingering = CompletableDeferred<Unit>()
			val firstResult = scope.async {
				scheduler.get(key("ada", 1)) { stop ->
					first.started.complete(Unit)
					stop.await()
					lingering.await()
					Outcome.Superseded
				}
			}
			withTimeout(5000) { first.started.await() }
			val other = Job()
			val otherResult = scope.async { scheduler.get(key("ada", 2)) { stop -> other.run(stop) } }
			withTimeout(5000) { other.started.await() }

			// the first is still winding down: this must be a fresh run, not a share of the stopped one
			val retry = Job()
			val retryResult = scope.async { scheduler.get(key("ada", 1)) { stop -> retry.run(stop) } }
			withTimeout(5000) { retry.started.await() }
			val preview = ok()
			retry.release.complete(preview)
			withTimeout(5000) { retryResult.await() } shouldBeSameInstanceAs preview

			lingering.complete(Unit)
			withTimeout(5000) { firstResult.await() } shouldBe Outcome.Superseded
			withTimeout(5000) { otherResult.await() } shouldBe Outcome.Superseded
		}

		test("no more run at once than the server allows") {
			val scheduler = FilePreviews.Scheduler(scope, maxPerOwner = 2, maxRunning = 2)
			val running = AtomicInteger()
			val most = AtomicInteger()
			val release = CompletableDeferred<Unit>()
			val twoStarted = CompletableDeferred<Unit>()
			val results = (0 until 5).map { i ->
				scope.async {
					scheduler.get(key("user$i", i)) {
						val now = running.incrementAndGet()
						most.accumulateAndGet(now, ::maxOf)
						if (now == 2) {
							twoStarted.complete(Unit)
						}
						release.await()
						running.decrementAndGet()
						ok()
					}
				}
			}
			withTimeout(5000) { twoStarted.await() }
			kotlinx.coroutines.delay(200)
			running.get() shouldBe 2
			release.complete(Unit)
			withTimeout(5000) { results.awaitAll() }.forEach { it.shouldBeInstanceOf<Outcome.Ok>() }
			most.get() shouldBe 2
		}

		test("a run that throws is a failed preview, and the next request starts over") {
			val scheduler = FilePreviews.Scheduler(scope, maxPerOwner = 2, maxRunning = 6)
			val failed = withTimeout(5000) { scheduler.get(key("ada", 1)) { throw IllegalStateException("no container") } }
			failed.shouldBeInstanceOf<Outcome.Unavailable>().reason shouldBe FilePreviews.UNAVAILABLE
			val preview = ok()
			withTimeout(5000) { scheduler.get(key("ada", 1)) { preview } } shouldBeSameInstanceAs preview
		}
	}
})
