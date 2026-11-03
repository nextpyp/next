package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.extractGalleryNameFromUrl
import edu.duke.bartesaghi.micromon.extractGalleryUrlWithSize
import edu.duke.bartesaghi.micromon.parseExtractGalleryName
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.awt.image.BufferedImage
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText


class TestExtractGallery : FunSpec({

	test("galleryImageURLs reads extract_gallery.txt") {
		val dir = java.nio.file.Files.createTempDirectory("extract-gallery")
		(dir / "webp").createDirectories()
		ExtractGallery.listPath(dir).writeText("a\nb\n\nc\n")
		ExtractGallery.readNames(dir) shouldBe listOf("a", "b", "c")
		ExtractGallery.imageUrls("job1", ExtractGallery.readNames(dir)).size shouldBe 3
		ExtractGallery.imageUrls("job1", ExtractGallery.readNames(dir)).first() shouldBe
			"/kv/jobs/job1/extractGallery/a/image/small"
	}

	test("diagram URL is a placeholder until a tile file exists") {
		val dir = java.nio.file.Files.createTempDirectory("extract-gallery-empty")
		ExtractGallery.diagramImageUrl("job1", dir, ExtractGalleryKind.StackAvg) shouldBe
			"img/placeholder/small"
		(dir / "webp").createDirectories()
		ExtractGallery.listPath(dir).writeText("tilt1\n")
		(dir / "webp" / "tilt1_stack_avg.webp").writeText("webp")
		ExtractGallery.diagramImageUrl("job1", dir, ExtractGalleryKind.StackAvg) shouldBe
			"/kv/jobs/job1/extractGalleryMontage/image/small"
	}

	test("previewNames falls back to webp files when the list is missing") {
		val dir = java.nio.file.Files.createTempDirectory("extract-gallery-discover")
		(dir / "webp").createDirectories()
		(dir / "webp" / "tilt2_stack_avg.webp").writeText("webp")
		(dir / "webp" / "tilt1_stack_avg.webp").writeText("webp")
		ExtractGallery.previewNames(dir, ExtractGalleryKind.StackAvg) shouldBe listOf("tilt1", "tilt2")
		ExtractGallery.diagramImageUrl("job1", dir, ExtractGalleryKind.StackAvg) shouldBe
			"/kv/jobs/job1/extractGalleryMontage/image/small"
	}

	test("galleryNames keeps ten tiles and previewNames keeps six thumbnails") {
		val dir = java.nio.file.Files.createTempDirectory("extract-gallery-counts")
		(dir / "webp").createDirectories()
		val names = (1..12).map { "tilt%02d".format(it) }
		ExtractGallery.listPath(dir).writeText(names.joinToString("\n") + "\n")
		names.forEach { name ->
			(dir / "webp" / "${name}_stack_avg.webp").writeText("webp")
		}
		ExtractGallery.galleryNames(dir, ExtractGalleryKind.StackAvg) shouldBe names.take(10)
		ExtractGallery.previewNames(dir, ExtractGalleryKind.StackAvg) shouldBe names.take(6)
	}

	test("composeTiles lays out a 2x3 grid") {
		val tiles = List(6) { BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB) }
		val out = ExtractGallery.composeTiles(tiles)
		out.width shouldBe 10 * 3 + ExtractGallery.MONTAGE_GAP * 4
		out.height shouldBe 10 * 2 + ExtractGallery.MONTAGE_GAP * 3
	}

	test("diagram URL prefers the pre-made 2x3 montage") {
		val dir = java.nio.file.Files.createTempDirectory("extract-gallery-montage")
		(dir / "webp").createDirectories()
		ExtractGallery.listPath(dir).writeText("tilt1\n")
		(dir / "webp" / "tilt1_stack_avg.webp").writeText("webp")
		(dir / "webp" / ExtractGallery.MONTAGE_NAME).writeText("montage")
		ExtractGallery.diagramImageUrl("job1", dir, ExtractGalleryKind.StackAvg) shouldBe
			"/kv/jobs/job1/extractGalleryMontage/image/small"
		ExtractGallery.montageUrl("job1") shouldBe
			"/kv/jobs/job1/extractGalleryMontage/image/small"
	}

	test("parseExtractGalleryName splits tilt-series and particle number") {
		parseExtractGalleryName("TS_001_spk0007").seriesName shouldBe "TS_001"
		parseExtractGalleryName("TS_001_spk0007").particleNumber shouldBe 7
		parseExtractGalleryName("TS_001_vir0002_spk0010").seriesName shouldBe "TS_001"
		parseExtractGalleryName("TS_001_vir0002_spk0010").particleNumber shouldBe 10
		parseExtractGalleryName("TS_001").seriesName shouldBe "TS_001"
		parseExtractGalleryName("TS_001").particleNumber shouldBe null
	}

	test("countStackParticles reads a warp export star beside an empty stacks folder") {
		val dir = java.nio.file.Files.createTempDirectory("stack-particles")
		(dir / "relion" / "stacks").createDirectories()
		(dir / "relion" / "job_particles.star").writeText(
			"""
			data_optics

			loop_
			_rlnOpticsGroup #1
			1

			data_particles

			loop_
			_rlnTomoName #1
			a.tomostar
			b.tomostar
			c.tomostar
			""".trimIndent() + "\n"
		)
		ExtractGallery.countStackParticles(dir) shouldBe 3
	}

	test("particleCount reads a SPA per-micrograph extract star") {
		val dir = java.nio.file.Files.createTempDirectory("gallery-spa-extract")
		val micrographs = dir / "relion" / "Extract" / "Micrographs"
		micrographs.createDirectories()
		(micrographs / "mic1_extract.star").writeText(
			"""
			data_particles

			loop_
			_rlnImageName #1
			00000001@Extract/Micrographs/mic1.mrcs
			00000002@Extract/Micrographs/mic1.mrcs
			00000003@Extract/Micrographs/mic1.mrcs
			""".trimIndent() + "\n"
		)
		ExtractGallery.particleCounts(dir, listOf("mic1", "missing")) shouldBe listOf(3L, 0L)
	}

	test("particleCount reads a per-series star, then warp stacks") {
		val dir = java.nio.file.Files.createTempDirectory("gallery-particle-counts")
		(dir / "relion").createDirectories()
		(dir / "relion" / "tilt1_particles.star").writeText(
			"""
			data_particles

			loop_
			_rlnTomoName #1
			tilt1
			tilt1
			""".trimIndent() + "\n"
		)
		val warp = dir / "warp" / "warp_tiltseries" / "particleseries" / "tilt2"
		warp.createDirectories()
		(warp / "tilt2_0001.mrcs").writeText("mrcs")
		(warp / "tilt2_0002.mrcs").writeText("mrcs")
		(warp / "tilt2_0003.mrcs").writeText("mrcs")
		ExtractGallery.particleCounts(dir, listOf("tilt1", "tilt2", "missing")) shouldBe listOf(2L, 3L, 0L)
	}

	test("particleCount reads a combined native-stack star by tilt-series name") {
		val dir = java.nio.file.Files.createTempDirectory("gallery-native-star")
		(dir / "relion" / "stacks").createDirectories()
		(dir / "relion" / "stacks" / "tilt1_stack.mrcs").writeText("mrcs")
		(dir / "relion" / "stacks" / "tilt2_stack.mrcs").writeText("mrcs")
		(dir / "relion" / "extract_particles.star").writeText(
			"""
			data_optics

			loop_
			_rlnOpticsGroup #1
			1

			data_particles

			loop_
			_rlnTomoName #1
			_rlnImageName #2
			tilt1 000001@stacks/tilt1_stack.mrcs
			tilt1 000012@stacks/tilt1_stack.mrcs
			tilt2 000001@stacks/tilt2_stack.mrcs
			""".trimIndent() + "\n"
		)
		ExtractGallery.particleCounts(dir, listOf("tilt1", "tilt2")) shouldBe listOf(2L, 1L)
	}

	test("countVolumeRows counts particle lines in the volumes file") {
		val dir = java.nio.file.Files.createTempDirectory("subvol-count")
		ExtractGallery.countVolumeRows(dir) shouldBe null
		val frealign = dir / "frealign"
		frealign.createDirectories()
		(frealign / "job_original_volumes.txt").writeText(
			"number\tlwedge\tfilename\n1\t-60\ta.rec\n2\t-60\tb.rec\n"
		)
		ExtractGallery.countVolumeRows(dir) shouldBe 2
	}

	test("artifactBytes sums image products and skips symlinks and metadata") {
		val dir = java.nio.file.Files.createTempDirectory("extract-bytes")
		val mics = dir / "relion" / "Extract" / "Micrographs"
		mics.createDirectories()
		(mics / "a.mrcs").writeBytes(ByteArray(100))
		(mics / "b.mrc").writeBytes(ByteArray(40))
		(mics / "a_extract.star").writeText("not an image")
		val link = mics / "linked.mrcs"
		java.nio.file.Files.createSymbolicLink(link, (mics / "a.mrcs"))
		ExtractGallery.artifactBytes(dir, ExtractArtifactKind.SpaParticles) shouldBe 140L

		val stacks = dir / "relion" / "stacks"
		stacks.createDirectories()
		(stacks / "tilt_stack.mrcs").writeBytes(ByteArray(25))
		(stacks / "particles.star").writeText("star")
		val warp = dir / "warp" / "warp_tiltseries" / "particleseries" / "tilt"
		warp.createDirectories()
		(warp / "tilt_0001.mrcs").writeBytes(ByteArray(10))
		ExtractGallery.artifactBytes(dir, ExtractArtifactKind.TomoStacks) shouldBe 35L

		val sva = dir / "sva"
		sva.createDirectories()
		(sva / "tilt_spk0001.rec").writeBytes(ByteArray(8))
		(sva / "tilt_vir0000.txt").writeText("list")
		ExtractGallery.artifactBytes(dir, ExtractArtifactKind.TomoSubvols) shouldBe 8L

		JobDataLoadContext.use(skipFilesystemCounts = true) {
			ExtractGallery.artifactBytes(dir, ExtractArtifactKind.SpaParticles) shouldBe null
		}
	}

	test("countFilms includes a final name with no newline") {
		val dir = java.nio.file.Files.createTempDirectory("stack-films")
		(dir / "job.films").writeText("a\nb\nc")
		ExtractGallery.countFilms(dir) shouldBe 3
	}

	test("JobDataLoadContext restores skipFilesystemCounts") {
		JobDataLoadContext.skipFilesystemCounts shouldBe false
		val seen = JobDataLoadContext.use(skipFilesystemCounts = true) {
			JobDataLoadContext.skipFilesystemCounts shouldBe true
			JobDataLoadContext.rememberDisplayedParticleCount("job-a", 12L)
			JobDataLoadContext.displayedParticleCount("job-a") shouldBe 12L
			JobDataLoadContext.rememberDisplayedSeriesCount("job-a", 8L)
			JobDataLoadContext.displayedSeriesCount("job-a") shouldBe 8L
			JobDataLoadContext.rememberSpaSourceCounts("src", SpaSourceCounts(3, 9))
			JobDataLoadContext.cachedSpaSourceCounts("src") shouldBe SpaSourceCounts(3, 9)
			"ok"
		}
		seen shouldBe "ok"
		JobDataLoadContext.skipFilesystemCounts shouldBe false
		JobDataLoadContext.displayedParticleCount("job-a") shouldBe null
		JobDataLoadContext.displayedSeriesCount("job-a") shouldBe null
		JobDataLoadContext.cachedSpaSourceCounts("src") shouldBe null
		JobDataLoadContext.job("job-a") shouldBe null
		JobDataLoadContext.project("user", "project") shouldBe null
	}

	test("Job.fromId uses the load cache and falls through when it is empty") {
		var loads = 0
		Job.resolveJob("missing") {
			loads += 1
			null
		} shouldBe null
		loads shouldBe 1
		JobDataLoadContext.use(skipFilesystemCounts = true) {
			var inner = 0
			Job.resolveJob("missing") {
				inner += 1
				null
			} shouldBe null
			inner shouldBe 1
		}
		JobDataLoadContext.job("missing") shouldBe null
	}

	test("extract gallery URL helpers") {
		val url = "/kv/jobs/job1/extractGallery/TS_001_spk0007/image/small"
		extractGalleryNameFromUrl(url) shouldBe "TS_001_spk0007"
		extractGalleryUrlWithSize(url, "medium") shouldBe
			"/kv/jobs/job1/extractGallery/TS_001_spk0007/image/medium"
	}

	test("isSafeName rejects path traversal") {
		ExtractGallery.isSafeName("2Dvs3D_53-11") shouldBe true
		ExtractGallery.isSafeName("TS_001_spk0007") shouldBe true
		ExtractGallery.isSafeName("") shouldBe false
		ExtractGallery.isSafeName("../secret") shouldBe false
		ExtractGallery.isSafeName("a/b") shouldBe false
		ExtractGallery.isSafeName("a\\b") shouldBe false
	}
})
