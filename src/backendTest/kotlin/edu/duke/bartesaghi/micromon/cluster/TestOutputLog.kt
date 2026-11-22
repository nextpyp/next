package edu.duke.bartesaghi.micromon.cluster

import edu.duke.bartesaghi.micromon.RuntimeEnvironment
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import java.nio.file.Paths


@EnabledIf(RuntimeEnvironment.Host::class)
class TestOutputLog : DescribeSpec({

	fun collect(text: String, chunk: Int = 7, head: Int = 40, tail: Int = 60): HeadTailCollector {
		val c = HeadTailCollector(headBytes = head, tailBytes = tail)
		val bytes = text.toByteArray()
		var i = 0
		while (i < bytes.size) {
			val n = minOf(chunk, bytes.size - i)
			c.add(bytes.copyOfRange(i, i + n))
			i += n
		}
		return c
	}

	describe("head and tail of a cluster output") {

		it("keeps a short output whole") {
			val text = "line one\nline two\n"
			val c = collect(text)
			c.truncated shouldBe false
			c.text(Paths.get("/x")) shouldBe text
		}

		it("keeps exactly head plus tail whole") {
			val text = "a".repeat(100)
			val c = collect(text)
			c.truncated shouldBe false
			c.text(null) shouldBe text
		}

		it("keeps the start and end of a long output, cut at line ends") {
			val lines = (1..200).map { "line %03d".format(it) }
			val c = collect(lines.joinToString("\n", postfix = "\n"))
			c.truncated shouldBe true
			val out = c.text(Paths.get("/shared/log/out-x.log"))
			out shouldStartWith "line 001\n"
			out shouldEndWith "line 200\n"
			out shouldContain "left out here"
			out shouldContain "/shared/log/out-x.log"
			out shouldNotContain "line 100"
			// no half lines next to the note
			out.lines().filter { it.startsWith("line") }.forEach { it.length shouldBe 8 }
		}

		it("carries error lines over from the part it leaves out") {
			val lines = (1..200).map { "line %03d".format(it) }.toMutableList()
			lines[99] = "[\u001B[31mERROR\u001B[0m] nextPYP (sprswarm) failed"
			val out = collect(lines.joinToString("\n", postfix = "\n")).text(null)
			out shouldContain "nextPYP (sprswarm) failed"
			out.containsLogError() shouldBe true
		}

		it("does not repeat an error that is already in the tail") {
			val lines = (1..200).map { "line %03d".format(it) }.toMutableList()
			lines[198] = "ERROR(S): boom"
			val out = collect(lines.joinToString("\n", postfix = "\n")).text(null)
			out.split("ERROR(S): boom").size shouldBe 2
			out shouldNotContain "Errors from the part left out"
		}

		it("counts every byte, however the chunks fall") {
			val text = "x".repeat(1000)
			collect(text, chunk = 1).totalBytes shouldBe 1000
			collect(text, chunk = 999).totalBytes shouldBe 1000
		}
	}
})
