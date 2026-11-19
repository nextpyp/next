package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.services.Class2dSplitIds
import edu.duke.bartesaghi.micromon.services.ClassSelectionSplits
import edu.duke.bartesaghi.micromon.services.TwoDClassData
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Paths


class TestClass2dStarParser : FunSpec({

	test("counts data_particles rows and ignores optics") {
		val star = Files.createTempFile("class2d-star", ".star")
		try {
			star.toFile().writeText(
				"""
				# version 50001

				data_optics

				loop_
				_rlnOpticsGroupName #1
				_rlnOpticsGroup #2
				opticsGroup1            1

				# version 50001

				data_particles

				loop_
				_rlnCoordinateX #1
				_rlnCoordinateY #2
				_rlnHelicalTubeID #3
				  535.000000    49.000000            1
				  504.524481    65.623010            1
				  474.048963    82.246020            1
				""".trimIndent()
			)
			Class2dStarParser.countParticleRows(star) shouldBe 3
		} finally {
			Files.deleteIfExists(star)
		}
	}

	test("counts legacy data_ tables") {
		val star = Files.createTempFile("class2d-star-legacy", ".star")
		try {
			star.toFile().writeText(
				"""
				data_

				loop_
				_rlnCoordinateX #1
				_rlnCoordinateY #2
				10 20
				30 40
				""".trimIndent()
			)
			Class2dStarParser.countParticleRows(star) shouldBe 2
		} finally {
			Files.deleteIfExists(star)
		}
	}

	test("returns 0 when the star file is missing") {
		Class2dStarParser.countParticleRows(Paths.get("/tmp/does-not-exist-class2d.star")) shouldBe 0
	}

	test("finds data.star after stripping a _classes stem suffix") {
		val dir = Files.createTempDirectory("class2d-locate")
		try {
			val model = dir.resolve("run_it025_model.star")
			val data = dir.resolve("run_it025_data.star")
			model.toFile().writeText("data_model_classes\n")
			data.toFile().writeText("data_particles\n")
			Class2dStarParser.locateStar(dir, "run_it025", listOf("_data.star")) shouldBe data
			Class2dStarParser.locateStar(dir, "run_it025_classes", listOf("_data.star")) shouldBe data
			Class2dStarParser.locateStar(dir, "run_it025_classes", listOf("_model.star", ".star")) shouldBe model
		} finally {
			dir.toFile().deleteRecursively()
		}
	}

	test("does not fall back to model.star when looking for data.star") {
		val dir = Files.createTempDirectory("class2d-locate-fallback")
		try {
			val model = dir.resolve("run_it025_model.star")
			model.toFile().writeText("data_model_classes\n")
			Class2dStarParser.locateStar(dir, "other_stem", listOf("_data.star")) shouldBe null
			Class2dStarParser.locateStar(dir, "other_stem", listOf("_model.star", ".star")) shouldBe model
		} finally {
			dir.toFile().deleteRecursively()
		}
	}

	test("counts particles per class from model and data stars") {
		val dir = Files.createTempDirectory("class2d-counts")
		try {
			dir.resolve("run_it025_model.star").toFile().writeText(
				"""
				data_model_classes

				loop_
				_rlnReferenceImage #1
				_rlnClassDistribution #2
				_rlnEstimatedResolution #3
				000001@classes.mrcs 0.666667 8.0
				000002@classes.mrcs 0.333333 10.0
				""".trimIndent()
			)
			dir.resolve("run_it025_data.star").toFile().writeText(
				"""
				# version 50001

				data_optics

				loop_
				_rlnOpticsGroupName #1
				_rlnOpticsGroup #2
				opticsGroup1            1

				data_particles

				loop_
				_rlnCoordinateX #1
				_rlnClassNumber #2
				1.0 1
				2.0 1
				3.0 2
				""".trimIndent()
			)
			val fromStem = Class2dStarParser.parseClassTable(dir, "run_it025")
			fromStem.classes.map { it.classNum to it.numParticles } shouldBe listOf(1 to 2, 2 to 1)
			val fromSuffix = Class2dStarParser.parseClassTable(dir, "run_it025_classes")
			fromSuffix.classes.map { it.classNum to it.numParticles } shouldBe listOf(1 to 2, 2 to 1)
		} finally {
			dir.toFile().deleteRecursively()
		}
	}

	test("parses split prefixes from twoDClasses ids") {
		Class2dSplitIds.parseSplitIndex("split3_run_it200_classes") shouldBe 3
		Class2dSplitIds.fileStem("split3_run_it200_classes") shouldBe "run_it200_classes"
		Class2dSplitIds.parseSplitIndex("run_it200_classes") shouldBe null
		Class2dSplitIds.fileStem("run_it200_classes") shouldBe "run_it200_classes"
		Class2dSplitIds.iterationNumber("run_it190") shouldBe 190
		Class2dSplitIds.iterationNumber("split1_run_it200_classes") shouldBe 200
		Class2dSplitIds.iterationNumber("classes") shouldBe null
	}

	test("gives each Class2D split its own classes id") {
		val image = "/data/relion/Class2D/split2/run_it200_classes.webp"
		Class2dSplitIds.splitIndexFromPath(image) shouldBe 2
		Class2dSplitIds.storageId("run_it200", image) shouldBe "split2_run_it200"
		Class2dSplitIds.storageId("split2_run_it200", image) shouldBe "split2_run_it200"
		Class2dSplitIds.storageId("run_it200", "/data/relion/Class2D/run_it200_classes.webp") shouldBe "run_it200"
	}

	test("normalizeStem strips a trailing _classes suffix") {
		Class2dSplitIds.normalizeStem("run_it012_classes") shouldBe "run_it012"
		Class2dSplitIds.normalizeStem("split2_run_it200_classes") shouldBe "split2_run_it200"
		Class2dSplitIds.normalizeStem("run_it012") shouldBe "run_it012"
		Class2dSplitIds.storageId("run_it012_classes", null) shouldBe "run_it012"
		Class2dSplitIds.storageId(
			"run_it200_classes",
			"/data/relion/Class2D/split2/run_it200_classes.webp"
		) shouldBe "split2_run_it200"
	}

	test("indexStored merges legacy _classes ids onto normalized stems") {
		val legacy = TwoDClasses(
			ownerId = "job-1",
			twoDClassesId = "run_it012_classes",
			classes = listOf(TwoDClassData(1, 10), TwoDClassData(2, 20))
		)
		val indexed = TwoDClasses.indexStored(listOf(legacy))
		indexed["run_it012"]!!.classes.map { it.numParticles } shouldBe listOf(10, 20)
		indexed["run_it012_classes"]!!.classes.map { it.numParticles } shouldBe listOf(10, 20)
	}

	test("reads class averages from Class2D/splitN") {
		val dir = Files.createTempDirectory("class2d-split-webp")
		try {
			val splitDir = dir.resolve("split1")
			Files.createDirectory(splitDir)
			Files.write(splitDir.resolve("run_it010_classes.webp"), byteArrayOf(1, 2, 3))
			splitDir.resolve("run_it010_model.star").toFile().writeText(
				"""
				data_model_classes

				loop_
				_rlnReferenceImage #1
				_rlnClassDistribution #2
				000001@classes.mrcs 0.400000
				000002@classes.mrcs 0.600000
				""".trimIndent()
			)
			Files.write(dir.resolve("run_it000_classes.webp"), byteArrayOf(4, 5))
			dir.resolve("run_it000_model.star").toFile().writeText(
				"""
				data_model_classes

				loop_
				_rlnReferenceImage #1
				_rlnClassDistribution #2
				000001@classes.mrcs 1.000000
				""".trimIndent()
			)
			val found = TwoDClasses.iterationsOnDisk("job-1", dir)
			found.map { it.twoDClassesId } shouldBe listOf("run_it000", "split1_run_it010")
			found.first().splitIndex shouldBe null
			found.first().classes.map { it.classNum } shouldBe listOf(1)
			val split = found.last()
			split.splitIndex shouldBe 1
			split.classes.map { it.classNum } shouldBe listOf(1, 2)
			split.imageFile!!.endsWith("split1/run_it010_classes.webp") shouldBe true
		} finally {
			dir.toFile().deleteRecursively()
		}
	}

	test("finds stars under Class2D/split{k} using a prefixed id stem") {
		val dir = Files.createTempDirectory("class2d-split-locate")
		try {
			val splitDir = dir.resolve("split2")
			Files.createDirectory(splitDir)
			val model = splitDir.resolve("run_it200_model.star")
			val data = splitDir.resolve("run_it200_data.star")
			model.toFile().writeText("data_model_classes\n")
			data.toFile().writeText("data_particles\n")
			val stem = Class2dSplitIds.fileStem("split2_run_it200_classes")
			Class2dStarParser.locateStar(splitDir, stem, listOf("_data.star")) shouldBe data
			Class2dStarParser.locateStar(splitDir, stem, listOf("_model.star", ".star")) shouldBe model
		} finally {
			dir.toFile().deleteRecursively()
		}
	}

	test("legacy excludedClassNums maps to split 1 only") {
		ClassSelectionSplits.excludedForSplit(emptyMap(), listOf(2, 5), 1) shouldBe listOf(2, 5)
		ClassSelectionSplits.excludedForSplit(emptyMap(), listOf(2, 5), 2) shouldBe emptyList()
		ClassSelectionSplits.excludedForSplit(mapOf(2 to listOf(4)), listOf(2, 5), 2) shouldBe listOf(4)
	}

	test("withSplit keeps a single-split map as flat excludedClassNums") {
		val (map, flat) = ClassSelectionSplits.withSplit(emptyMap(), emptyList(), 1, listOf(3, 1))
		map shouldBe mapOf(1 to listOf(1, 3))
		flat shouldBe listOf(1, 3)
	}

	test("occupancy comes from class distribution when every class has one") {
		val classes = listOf(
			TwoDClassData(1, 0, mapOf("rlnClassDistribution" to 0.25)),
			TwoDClassData(2, 0, mapOf("rlnClassDistribution" to 0.75))
		)
		TwoDClasses.countsFromClassDistribution(classes, 200)!!.map { it.numParticles } shouldBe listOf(50, 150)
		TwoDClasses.countsFromClassDistribution(classes, 0) shouldBe null
		TwoDClasses.countsFromClassDistribution(listOf(TwoDClassData(1, 0)), 10) shouldBe null
	}

	test("softParticleCounts prefers significant samples then distribution") {
		val withSamples = listOf(
			TwoDClassData(1, 0, mapOf("rlnNrOfSignificantSamples" to 40.0, "rlnClassDistribution" to 0.4)),
			TwoDClassData(2, 0, mapOf("rlnNrOfSignificantSamples" to 60.0, "rlnClassDistribution" to 0.6))
		)
		TwoDClasses.softParticleCounts(withSamples)!!.map { it.numParticles } shouldBe listOf(40, 60)
		val withDist = listOf(
			TwoDClassData(1, 0, mapOf("rlnClassDistribution" to 0.25)),
			TwoDClassData(2, 0, mapOf("rlnClassDistribution" to 0.75))
		)
		TwoDClasses.softParticleCounts(withDist, 200)!!.map { it.numParticles } shouldBe listOf(50, 150)
		TwoDClasses.softParticleCounts(withDist, null) shouldBe null
	}

	test("reuses particle counts only when the data star mtime matches") {
		TwoDClasses.particleCountsCurrent(10L, 10L, 200) shouldBe true
		TwoDClasses.particleCountsCurrent(10L, 11L, 200) shouldBe false
		TwoDClasses.particleCountsCurrent(null, 10L, 200) shouldBe false
		TwoDClasses.particleCountsCurrent(10L, 10L, 0) shouldBe false
		TwoDClasses.particleCountsCurrent(TwoDClasses.NO_PARTICLE_STAR, TwoDClasses.NO_PARTICLE_STAR, 4) shouldBe true
	}

	test("streams a filament class subset and ignores an upstream Class2D star") {
		val dir = Files.createTempDirectory("class-select-star")
		try {
			val class2d = dir.resolve("run_it200_data.star")
			class2d.toFile().writeText("data_particles\n")
			val particles = dir.resolve("particles.star")
			particles.toFile().writeText("already filtered\n")
			Class2dStarParser.filamentRunData(dir) shouldBe null

			val source = dir.resolve("run_data.star")
			source.toFile().writeText(
				"""
				data_optics

				loop_
				_rlnOpticsGroupName #1
				opticsGroup1

				data_particles

				loop_
				_rlnClassNumber #1
				_rlnCoordinateX #2
				1 10.0
				2 20.0
				3 30.0
				1 40.0
				""".trimIndent() + "\n"
			)
			// A regular particles.star is the selection output. Do not rebuild it from Class2D.
			Class2dStarParser.filamentRunData(dir) shouldBe null
			Files.delete(particles)
			Files.createSymbolicLink(particles, source.fileName)

			Class2dStarParser.filamentRunData(dir) shouldBe source
			val out = StringBuilder()
			val kept = Class2dStarParser.filterParticlesByClass(source, setOf(1, 3)) { line ->
				out.append(line)
			}
			kept shouldBe 3
			val text = out.toString()
			text.contains("opticsGroup1") shouldBe true
			text.contains("1 10.0") shouldBe true
			text.contains("3 30.0") shouldBe true
			text.contains("1 40.0") shouldBe true
			text.contains("2 20.0") shouldBe false
		} finally {
			dir.toFile().deleteRecursively()
		}
	}
})
