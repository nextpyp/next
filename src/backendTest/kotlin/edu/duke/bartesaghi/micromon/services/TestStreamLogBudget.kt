package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.RuntimeEnvironment
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain


@EnabledIf(RuntimeEnvironment.Host::class)
class TestStreamLogBudget : DescribeSpec({

	val debug = 10
	val info = 20
	val error = 40

	fun msg(level: Int, text: String) =
		StreamLogMsg(timestamp = 1L, level = level, path = "p", line = 1, msg = text)

	describe("stream log budget") {

		it("lets records through until the element's allowance runs out, then notes it once") {
			val budget = StreamLogBudget(maxBytesPerElement = 100, maxBytesPerRecord = 1000)
			budget.admit("job", 1, msg(info, "a".repeat(60))).size shouldBe 1
			budget.admit("job", 1, msg(debug, "b".repeat(30))).size shouldBe 1

			val over = budget.admit("job", 1, msg(debug, "c".repeat(30)))
			over.size shouldBe 1
			over[0].level shouldBe StreamLogBudget.warningLevel
			over[0].msg shouldContain "not shown here"

			budget.admit("job", 1, msg(info, "d".repeat(30))).shouldBeEmpty()
		}

		it("lets a small record use the room a large one could not") {
			val budget = StreamLogBudget(maxBytesPerElement = 100, maxBytesPerRecord = 1000)
			budget.admit("job", 1, msg(info, "a".repeat(80)))
			budget.admit("job", 1, msg(info, "b".repeat(50)))
			budget.admit("job", 1, msg(info, "c".repeat(10))).single().msg shouldBe "c".repeat(10)
		}

		it("always lets warnings, errors and progress through") {
			val budget = StreamLogBudget(maxBytesPerElement = 10, maxBytesPerRecord = 1000)
			budget.admit("job", 1, msg(info, "a".repeat(20)))
			budget.admit("job", 1, msg(error, "boom")).single().msg shouldBe "boom"
			budget.admit("job", 1, msg(StreamLogBudget.progressLevel, " 50%|#####")).single().level shouldBe StreamLogBudget.progressLevel
		}

		it("keeps a separate allowance for each element") {
			val budget = StreamLogBudget(maxBytesPerElement = 10, maxBytesPerRecord = 1000)
			budget.admit("job", 1, msg(info, "a".repeat(20)))
			budget.admit("job", 2, msg(info, "b".repeat(5))).single().msg shouldBe "bbbbb"
		}

		it("shortens one huge record to its start and end") {
			val budget = StreamLogBudget(maxBytesPerElement = 1_000_000, maxBytesPerRecord = 100)
			val text = "S" + "m".repeat(1000) + "E"
			val out = budget.admit("job", 1, msg(debug, text)).single().msg
			out.first() shouldBe 'S'
			out.last() shouldBe 'E'
			out shouldContain "left out here"
		}

		it("starts over once an element has ended") {
			val budget = StreamLogBudget(maxBytesPerElement = 10, maxBytesPerRecord = 1000)
			budget.admit("job", 1, msg(info, "a".repeat(20)))
			budget.forget("job", null)
			budget.admit("job", 1, msg(info, "b".repeat(5))).single().msg shouldBe "bbbbb"
		}
	}
})
