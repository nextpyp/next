package edu.duke.bartesaghi.micromon.services

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe

class TestSetupContainerCounts : DescribeSpec({

	describe("retained container counts") {

		it("counts jobs pinned to each version and marks the live one") {
			val rows = SetupContainerCounts.count(
				listOf("pyp-1.2.0.sif", "pyp-1.1.0.sif", "pyp-0.9.0.sif"),
				"pyp-1.2.0.sif",
				listOf(
					"/containers/pyp-1.2.0.sif",
					"/containers/pyp-0.9.0.sif",
					"/containers/pyp-0.9.0.sif",
					null
				)
			)
			rows.shouldBe(
				listOf(
					RetainedContainer("pyp-1.2.0.sif", 1, true),
					RetainedContainer("pyp-1.1.0.sif", 0, false),
					RetainedContainer("pyp-0.9.0.sif", 2, false)
				)
			)
		}

		it("says how many jobs still use a retained container") {
			SetupContainerCounts.line(RetainedContainer("pyp-0.9.0.sif", 2, false))
				.shouldBe("pyp-0.9.0.sif retained: 2 jobs still using it")
			SetupContainerCounts.line(RetainedContainer("pyp-1.1.0.sif", 1, false))
				.shouldBe("pyp-1.1.0.sif retained: 1 job still using it")
		}
	}
})
