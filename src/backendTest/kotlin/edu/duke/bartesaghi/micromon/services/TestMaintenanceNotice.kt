package edu.duke.bartesaghi.micromon.services

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

class TestMaintenanceNotice : DescribeSpec({

	describe("maintenance banner") {

		it("is absent when the flag is missing") {
			MaintenanceNotice.message(null).shouldBe(null)
		}

		it("names the pause and the command that clears it") {
			val text = MaintenanceNotice.message("why=upgrade by alice")
			text!!.shouldContain("New jobs are paused.")
			text.shouldContain("why=upgrade by alice")
			text.shouldContain("nextpyp maintenance off")
		}
	}
})
