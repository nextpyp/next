package edu.duke.bartesaghi.micromon.pyp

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
})
