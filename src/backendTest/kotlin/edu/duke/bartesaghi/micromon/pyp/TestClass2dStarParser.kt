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
})
