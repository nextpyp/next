package edu.duke.bartesaghi.micromon.pyp

import com.fasterxml.jackson.databind.ObjectMapper
import edu.duke.bartesaghi.micromon.BadJsonRpcRequestException
import edu.duke.bartesaghi.micromon.asObject
import edu.duke.bartesaghi.micromon.services.TiltSeriesProp
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestMissAlignLoss : FunSpec({

	// shape sent by pyp's missalign_tools.collect_missalign_loss
	val payload = """
		{
			"iterations": [
				{"iteration": 1, "label": "anchoring, bin 3", "initial": -10.76, "final": -11.734, "steps": 178},
				{"iteration": 8, "label": "3x3, bin 1", "initial": -9.84, "final": -10.053, "steps": 25}
			],
			"improvement": 1.187,
			"final": -10.053,
			"steps": 203
		}
	""".trimIndent()

	test("parses pyp's missalign_loss payload") {
		val loss = parseMissAlignLoss(ObjectMapper().readTree(payload).asObject())
		loss.improvement shouldBe 1.187
		loss.finalLoss shouldBe -10.053
		loss.steps shouldBe 203
		loss.iterations.size shouldBe 2
		loss.iterations[0].iteration shouldBe 1
		loss.iterations[0].label shouldBe "anchoring, bin 3"
		loss.iterations[0].initialLoss shouldBe -10.76
		loss.iterations[0].finalLoss shouldBe -11.734
		loss.iterations[1].steps shouldBe 25
	}

	test("survives a round trip through the tilt series document") {
		val loss = parseMissAlignLoss(ObjectMapper().readTree(payload).asObject())
		loss.toDoc().readMissAlignLoss() shouldBe loss
	}

	test("missing steps falls back to the sum over iterations") {
		val json = """{"iterations": [{"iteration": 1, "initial": -1.0, "final": -2.0, "steps": 4},
			{"iteration": 2, "initial": -1.0, "final": -1.5, "steps": 6}], "improvement": 1.5, "final": -1.5}"""
		val loss = parseMissAlignLoss(ObjectMapper().readTree(json).asObject())
		loss.steps shouldBe 10
		loss.iterations[0].label shouldBe ""
	}

	test("rejects a payload without the summary numbers") {
		shouldThrow<BadJsonRpcRequestException> {
			parseMissAlignLoss(ObjectMapper().readTree("""{"iterations": []}""").asObject())
		}
	}

	test("MissAlign columns are only added to the MissAlign table") {
		TiltSeriesProp.tableColumns.none { it in TiltSeriesProp.missAlignColumns } shouldBe true
		TiltSeriesProp.missAlignTableColumns shouldBe TiltSeriesProp.tableColumns + TiltSeriesProp.missAlignColumns
	}
})
