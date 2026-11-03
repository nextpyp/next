package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import kotlin.io.path.div


class TestClass3dModelCatalog : FunSpec({

	test("history uses class distribution and ignores upstream 2D class numbers") {
		val dir = Files.createTempDirectory("class3d-history")
		try {
			(dir / "run_it000_model.star").toFile().writeText(
				"""
				data_model_general

				_rlnAveragePmax                             0.000000
				_rlnNrClasses                                      2

				data_model_classes

				loop_
				_rlnReferenceImage #1
				_rlnClassDistribution #2
				_rlnEstimatedResolution #3
				_rlnAccuracyRotations #4
				Class3D/job001/run_it000_class001.mrc     0.250000    40.000000     0.000000
				Class3D/job001/run_it000_class002.mrc     0.750000    20.000000    24.150000
				""".trimIndent()
			)
			(dir / "run_it000_data.star").toFile().writeText(
				"""
				data_particles

				loop_
				_rlnClassNumber #1
				5
				5
				9
				9
				""".trimIndent()
			)
			(dir / "run_it001_model.star").toFile().writeText(
				"""
				data_model_general

				_rlnAveragePmax                             0.800000

				data_model_classes

				loop_
				_rlnReferenceImage #1
				_rlnClassDistribution #2
				_rlnEstimatedResolution #3
				_rlnAccuracyRotations #4
				Class3D/job001/run_it001_class001.mrc     0.500000    12.500000    11.350000
				Class3D/job001/run_it001_class002.mrc     0.500000   999.000000     8.060000
				""".trimIndent()
			)

			val history = Class3dModelCatalog.historyIn(dir)
			history.map { it.iteration } shouldBe listOf(0, 1)
			history[0].averagePmax shouldBe 0.0
			history[0].classes.map { it.classNum } shouldBe listOf(1, 2)
			history[0].classes.map { it.particleCount } shouldBe listOf(1, 3)
			history[0].classes.map { it.resolutionAngstrom } shouldBe listOf(40.0, 20.0)
			history[0].classes.map { it.accuracyRotations } shouldBe listOf(0.0, 24.15)
			history[1].classes.map { it.accuracyRotations } shouldBe listOf(11.35, 8.06)
			history[1].averagePmax shouldBe 0.8
			history[1].classes[1].resolutionAngstrom shouldBe null
		} finally {
			dir.toFile().deleteRecursively()
		}
	}
})
