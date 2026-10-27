package edu.duke.bartesaghi.micromon.transfers

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.bson.Document


class TestRemap : FunSpec({

	val oldJob = "aaaaaaaaaaaaaaaaaaaaaaaa"
	val newJob = "bbbbbbbbbbbbbbbbbbbbbbbb"
	val ctx = Remap.Context(
		jobIds = mapOf(oldJob to newJob),
		pathRewrites = listOf(
			"/old/project/pre-$oldJob" to "/new/project/pre-$newJob"
		),
		dirRenames = listOf("pre-$oldJob" to "pre-$newJob")
	)

	test("rewrites ids, paths, and data_set") {
		val doc = Document().apply {
			this["_id"] = "$oldJob/movie1"
			this["jobId"] = oldJob
			this["values"] = """
				data_parent = "/old/project/pre-$oldJob"
				data_set = "pre-$oldJob"
			""".trimIndent()
		}
		val out = Remap.rewriteDocument(doc, ctx)
		out.getString("_id") shouldBe "$newJob/movie1"
		out.getString("jobId") shouldBe newJob
		out.getString("values") shouldContain "/new/project/pre-$newJob"
		out.getString("values") shouldContain "data_set = \"pre-$newJob\""
	}

	test("renames representative-image keys") {
		val images = Document(oldJob, Document("timestamp", 1L))
		val out = Remap.rewriteDocument(images, ctx)
		out.get(newJob, Document::class.java).getLong("timestamp") shouldBe 1L
		out.containsKey(oldJob) shouldBe false
	}

	test("clears an input whose block was not transferred and attaches a socket") {
		val doc = Document("inputs", Document().apply {
			this["movies"] = Document("jobId", "cccccccccccccccccccccccc").append("dataId", "movies")
			this["particles"] = Document("jobId", oldJob).append("dataId", "particles")
		})
		val rewritten = Remap.rewriteDocument(doc, ctx)
		Remap.clearMissingInputs(rewritten, ctx, Remap.Attach(null, "dddddddddddddddddddddddd", "movies"))
		val inputs = rewritten.get("inputs", Document::class.java)
		inputs.get("movies", Document::class.java).getString("jobId") shouldBe "dddddddddddddddddddddddd"
		inputs.get("particles", Document::class.java).getString("jobId") shouldBe newJob
	}

	test("manifest round trip keeps the job documents") {
		val manifest = BundleManifest(
			created = 10,
			bundleRoot = "demo.nextpyp",
			sourceInstance = "http://localhost",
			mode = "full",
			includeLogs = false,
			project = BundleProject("Demo", "demo", "user", "/data/demo"),
			blocks = listOf(BundleBlock("job", "pre", 1, "Pre", "pre-job", "/data/demo/pre-job")),
			jobDocuments = listOf("""{"_id":"job"}""")
		)
		val again = BundleManifest.fromJson(manifest.toJson())
		again.bundleRoot shouldBe "demo.nextpyp"
		again.blocks.single().dirName shouldBe "pre-job"
		again.jobDocuments.single() shouldBe """{"_id":"job"}"""
	}
})
