package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestMiloClassLabels : FunSpec({

	test("parseDetectMiloClassLabels splits a comma-separated list") {
		parseDetectMiloClassLabels("1, 3, 5") shouldBe listOf(1, 3, 5)
		parseDetectMiloClassLabels("2,2,4") shouldBe listOf(2, 4)
		parseDetectMiloClassLabels("") shouldBe emptyList()
		parseDetectMiloClassLabels(null) shouldBe emptyList()
		parseDetectMiloClassLabels("0, -1, x, 7") shouldBe listOf(7)
	}

	test("includedMiloClusters keeps named classes") {
		includedMiloClusters(listOf(2, 4), exclude = false, numClusters = 5) shouldBe listOf(2, 4)
	}

	test("includedMiloClusters inverts named classes when excluding") {
		includedMiloClusters(listOf(2, 4), exclude = true, numClusters = 5) shouldBe listOf(1, 3, 5)
	}

	test("includedMiloClusters ignores empty or out-of-range labels") {
		includedMiloClusters(emptyList(), exclude = false, numClusters = 5) shouldBe emptyList()
		includedMiloClusters(listOf(9), exclude = false, numClusters = 5) shouldBe emptyList()
		includedMiloClusters(listOf(1), exclude = false, numClusters = 0) shouldBe emptyList()
	}
})
