package edu.duke.bartesaghi.micromon.cluster

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe

class TestPreviousContainerPrune : DescribeSpec({

	describe("previous container prune") {

		it("runs when every remaining job uses the live container") {
			PreviousContainerPrune.lastHolderFinished(
				"pyp-1.2.0.sif",
				listOf("/containers/pyp-1.2.0.sif")
			).shouldBe(true)
		}

		it("waits while a job holds an older container") {
			PreviousContainerPrune.lastHolderFinished(
				"pyp-1.2.0.sif",
				listOf("/containers/pyp-1.2.0.sif", "/containers/pyp-1.0.0.sif")
			).shouldBe(false)
		}

		it("ignores a job that follows the live symlink") {
			PreviousContainerPrune.lastHolderFinished(
				"pyp-1.2.0.sif",
				listOf(null, "")
			).shouldBe(true)
		}

		it("uses NEXTPYP_BIN when set") {
			PreviousContainerPrune.nextpypBin("/opt/nextpyp/nextpyp").shouldBe("/opt/nextpyp/nextpyp")
			PreviousContainerPrune.nextpypBin("  ").shouldBe("nextpyp")
			PreviousContainerPrune.nextpypBin(null).shouldBe("nextpyp")
		}
	}
})
