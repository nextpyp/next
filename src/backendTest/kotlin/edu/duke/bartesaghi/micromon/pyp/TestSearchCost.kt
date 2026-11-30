package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain


class TestSearchCost : FunSpec({

	test("reference refinement defaults give 1,728 poses") {
		SearchCost.referencePoses(30.0, 30.0, 30.0, 10.0, 20.0, 5.0) shouldBe SearchCost.referenceDefaultPoses
		SearchCost.referenceHint(1_728).warn shouldBe false
	}

	test("reference project values give pyp's 5,000,000 poses and warn") {
		val poses = SearchCost.referencePoses(180.0, 180.0, 180.0, 6.0, 50.0, 4.32)
		poses shouldBe 5_000_000L
		val hint = SearchCost.referenceHint(poses)
		hint.warn shouldBe true
		hint.text shouldContain "5,000,000 poses"
		hint.text shouldContain "2,894x the default (1,728)"
	}

	test("a zero range or step counts as a factor of 1") {
		SearchCost.referencePoses(0.0, 0.0, 0.0, 10.0, 0.0, 5.0) shouldBe 1L
		SearchCost.referencePoses(30.0, 30.0, 30.0, 0.0, 20.0, 0.0) shouldBe 1L
	}

	test("relion sampling: 1.8 degrees is 64x the work of 7.5 degrees") {
		SearchCost.relionSamplingDegrees("1_8") shouldBe 1.8
		SearchCost.healpixOrder(7.5) shouldBe 3
		SearchCost.healpixOrder(1.8) shouldBe 5
		SearchCost.healpixOrder(3.7) shouldBe 4
		SearchCost.healpixOrder(0.1) shouldBe 9
		SearchCost.relionWorkVsReference(1.8) shouldBe 64.0
		SearchCost.relionOrientations(7.5) shouldBe 36_864L
		SearchCost.relionHint(1.8, localSearches = false).warn shouldBe true
		SearchCost.relionHint(1.8, localSearches = false).text shouldContain "64x the work of 7.5°"
		SearchCost.relionHint(7.5, localSearches = false).warn shouldBe false
		SearchCost.relionHint(3.7, localSearches = false).warn shouldBe false
		SearchCost.relionHint(1.8, localSearches = true).warn shouldBe false
		SearchCost.relionHint(15.0, localSearches = false).text shouldContain "8x less work than 7.5°"
	}

	test("formatting") {
		SearchCost.formatCount(0) shouldBe "0"
		SearchCost.formatCount(999) shouldBe "999"
		SearchCost.formatCount(1_234_567) shouldBe "1,234,567"
		SearchCost.formatTimes(1.5) shouldBe "1.5x"
		SearchCost.formatTimes(2.0) shouldBe "2x"
	}
})
