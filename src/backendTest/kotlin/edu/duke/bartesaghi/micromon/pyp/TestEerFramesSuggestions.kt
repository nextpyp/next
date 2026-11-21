package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestEerFramesSuggestions : FunSpec({

	test("suggests factors that leave 10 to 200 averaged frames") {
		eerFramesSuggestions(1000) shouldBe listOf(
			5 to 200, 8 to 125, 10 to 100, 20 to 50, 25 to 40, 40 to 25, 50 to 20, 100 to 10
		)
	}

	test("every suggestion divides the frame count") {
		for (frames in listOf(360, 455, 1134, 2048)) {
			eerFramesSuggestions(frames).forEach { (value, resulting) ->
				(frames % value) shouldBe 0
				(value * resulting) shouldBe frames
			}
		}
	}

	test("falls back to all proper factors, and nothing for primes") {
		eerFramesSuggestions(12) shouldBe listOf(2 to 6, 3 to 4, 4 to 3, 6 to 2)
		eerFramesSuggestions(13) shouldBe emptyList()
		eerFramesSuggestions(1) shouldBe emptyList()
	}
})
