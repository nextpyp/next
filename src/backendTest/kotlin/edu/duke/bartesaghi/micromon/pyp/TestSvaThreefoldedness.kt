package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestSvaThreefoldedness : FunSpec({

	test("parses 0-based class indexes to 1-based class numbers") {
		val hit = SvaThreefoldedness.parseLine("3-foldedness(0) = 0.42")
		hit?.classIndex shouldBe 0
		hit?.classNum shouldBe 1
		hit?.value shouldBe 0.42
	}

	test("accepts a class prefix and scientific notation") {
		val hit = SvaThreefoldedness.parseLine("  3-foldedness(class 3) = 1.2e-1")
		hit?.classNum shouldBe 4
		hit?.value shouldBe 0.12
	}

	test("keeps the last value per class when several iterations are concatenated") {
		val text = """
			3-foldedness(0) = 0.10
			3-foldedness(1) = 0.20
			3-foldedness(0) = 0.55
		""".trimIndent()
		SvaThreefoldedness.latestByClass(text) shouldBe mapOf(
			1 to 0.55,
			2 to 0.20
		)
	}

	test("recognizes mode-1 svarun names") {
		SvaThreefoldedness.looksLikeMode1("Iteration 3 (mode 1)", "svarun") shouldBe true
		SvaThreefoldedness.looksLikeMode1("Iteration 3 (mode 2)", "svarun") shouldBe false
		SvaThreefoldedness.iterationFromName("Iteration 12 (mode 1)") shouldBe 12
	}
})
