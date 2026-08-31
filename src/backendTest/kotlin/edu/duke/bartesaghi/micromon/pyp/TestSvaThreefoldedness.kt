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

	test("parses PYP logger lines from sva_run.log") {
		val hit = SvaThreefoldedness.parseLine(
			"2026-08-30 10:35:32 [INFO] pyp/refine/tomo_avg/sub_tomo_avg.py:488 | 3-foldedness(0) = 0.00620884"
		)
		hit?.classNum shouldBe 1
		hit?.value shouldBe 0.00620884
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

	test("labels Distances vectors as Distance to reference") {
		val text = """
			Distances to prev.mrc: (0,1)
			[ 0.9 0.8 ]
		""".trimIndent()
		val scores = SvaThreefoldedness.latestScores(text)
		scores.label shouldBe SvaThreefoldedness.DISTANCE_LABEL
		scores.values shouldBe mapOf(1 to 0.9, 2 to 0.8)
	}

	test("parses Distances-to-reference vectors from later classify iterations") {
		val text = """
			2026-08-30 22:22:20 [INFO] pyp/refine/tomo_avg/sub_tomo_avg.py:493 | Distances to tomo-sva-classify-gtiVPzoMuWheTRmP_iteration_001_refined_selected_average_0.mrc: (0,9)
			2026-08-30 22:22:20 [INFO] pyp/refine/tomo_avg/sub_tomo_avg.py:493 | [ 0.00719175 0.00231606 0.00552215 0.00289539 0.0029284 0.00274114 0.0025052 0.00285047 0.00506897 0.00498782 ]
			2026-08-30 22:22:20 [INFO] pyp/refine/tomo_avg/sub_tomo_avg.py:493 | Class 1 selected as next reference.
		""".trimIndent()
		SvaThreefoldedness.latestByClass(text) shouldBe mapOf(
			1 to 0.00719175,
			2 to 0.00231606,
			3 to 0.00552215,
			4 to 0.00289539,
			5 to 0.0029284,
			6 to 0.00274114,
			7 to 0.0025052,
			8 to 0.00285047,
			9 to 0.00506897,
			10 to 0.00498782
		)
	}

	test("keeps 3-fold symmetry score when those lines are present") {
		val scores = SvaThreefoldedness.latestScores("3-foldedness(0) = 0.42")
		scores.label shouldBe SvaThreefoldedness.METADATA_LABEL
		scores.values shouldBe mapOf(1 to 0.42)
	}

	test("prefers explicit 3-foldedness lines over a Distances vector") {
		val text = """
			Distances to prev.mrc: (0,1)
			[ 0.9 0.8 ]
			3-foldedness(0) = 0.11
			3-foldedness(1) = 0.22
		""".trimIndent()
		SvaThreefoldedness.latestByClass(text) shouldBe mapOf(
			1 to 0.11,
			2 to 0.22
		)
	}
})
