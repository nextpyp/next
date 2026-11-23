package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.services.TomographyMissAlignTrainService
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.bson.Document


class TestMissAlignTrainingMetrics : FunSpec({

	// shape pyp's missalign_tools.collect_missalign_training_metrics sends
	val payload = """
		{
			"iterations": [
				{
					"iteration": 1, "label": "anchoring, bin 3",
					"epochs": [1, 2], "steps": [999, 1999],
					"trainLoss": [0.0598, 0.0412], "tripletLoss": [0.0411, null],
					"precisionReg": [0.0187, 0.0150], "scoreAligned": [-0.82, -2.5],
					"scoreMisaligned": [0.14, 1.2], "meanPrecision": [0.18, 0.21],
					"learningRate": [0.0001, 0.00025],
					"tiltSeries": [{"name": "TS_01", "initialLoss": -6.81, "finalLoss": -7.14, "steps": 63}],
					"futureField": 1
				},
				{
					"iteration": 2, "label": "anchoring, bin 2",
					"epochs": [], "steps": [], "trainLoss": [], "tripletLoss": [], "precisionReg": [],
					"scoreAligned": [], "scoreMisaligned": [], "meanPrecision": [], "learningRate": [],
					"tiltSeries": []
				}
			],
			"totalIterations": 8
		}
	""".trimIndent()

	test("parses pyp's training metrics, with gaps and unknown fields") {
		val metrics = TomographyMissAlignTrainService.parseTrainingMetrics(payload)
		metrics.totalIterations shouldBe 8
		metrics.iterations.size shouldBe 2
		val first = metrics.iterations[0]
		first.label shouldBe "anchoring, bin 3"
		first.epochs shouldBe listOf(1, 2)
		first.steps shouldBe listOf(999L, 1999L)
		first.trainLoss shouldBe listOf(0.0598, 0.0412)
		first.tripletLoss shouldBe listOf(0.0411, null)
		first.tiltSeries.single().name shouldBe "TS_01"
		first.tiltSeries.single().steps shouldBe 63
		metrics.iterations[1].epochs shouldBe emptyList()
	}

	test("survives storage as a BSON document, as MissAlignTrainingMetricsCollection does") {
		val metrics = TomographyMissAlignTrainService.parseTrainingMetrics(payload)
		val stored = Document.parse(TomographyMissAlignTrainService.encodeTrainingMetrics(metrics))
		TomographyMissAlignTrainService.parseTrainingMetrics(stored.toJson()) shouldBe metrics
	}

	test("older payloads without optional fields still parse") {
		val metrics = TomographyMissAlignTrainService.parseTrainingMetrics("""{"iterations": [{"iteration": 3}]}""")
		metrics.totalIterations shouldBe null
		metrics.iterations.single().label shouldBe ""
		metrics.iterations.single().trainLoss shouldBe emptyList()
	}
})
