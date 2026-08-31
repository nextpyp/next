package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestSvaClassOccupancy : FunSpec({

	test("parses 0-based class indexes to 1-based class numbers") {
		val hit = SvaClassOccupancy.parseLine("Class 0(2751): 1 3 15")
		hit?.classIndex shouldBe 0
		hit?.classNum shouldBe 1
		hit?.numParticles shouldBe 2751
	}

	test("accepts a PYP log prefix") {
		val hit = SvaClassOccupancy.parseLine(
			"2026-08-30 10:28:51 [INFO] pyp/refine/tomo_avg/sub_tomo_avg.py:488 | Class 1(1513): 13 17"
		)
		hit?.classNum shouldBe 2
		hit?.numParticles shouldBe 1513
	}

	test("ignores 3-foldedness and reference-generation lines") {
		SvaClassOccupancy.parseLine("3-foldedness(0) = 0.00620884") shouldBe null
		SvaClassOccupancy.parseLine("\tGenerating reference 0") shouldBe null
		SvaClassOccupancy.parseLine("Classes sorted by decreasing number of members:") shouldBe null
	}

	test("keeps the last count per class when several iterations are concatenated") {
		val text = """
			Class 0(100): 1 2
			Class 1(50): 3 4
			Class 0(2751): 1 3 15
			Class 1(1513): 13 17
		""".trimIndent()
		SvaClassOccupancy.latestByClass(text) shouldBe mapOf(
			1 to 2751,
			2 to 1513
		)
	}
})
