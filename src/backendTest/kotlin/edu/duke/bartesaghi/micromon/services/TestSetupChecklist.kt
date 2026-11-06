package edu.duke.bartesaghi.micromon.services

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe

class TestSetupChecklist : DescribeSpec({

	describe("setup checklist") {

		it("lists an empty bind list and a cluster webhost as still to do") {
			val items = SetupChecklist.items(
				bindsEmpty = true,
				hostLocal = true,
				auth = AuthType.Login,
				slurm = true,
				webhostWarning = "web.webhost still points at this machine, so cluster jobs cannot call the website.",
				fetchState = "downloading",
				pending = true,
				latest = "0.9.0",
				installed = "0.8.0"
			)
			items.map { it.id }.shouldContain("binds")
			items.first { it.id == "binds" }.pending.shouldBe(true)
			items.first { it.id == "slurm" }.manual.shouldBe(true)
			items.first { it.id == "fetch" }.command.shouldBe("nextpyp fetch-status --watch")
			items.first { it.id == "update" }.detail.contains("0.9.0").shouldBe(true)
		}

		it("has nothing pending once data folders and the container are in place") {
			val items = SetupChecklist.items(
				bindsEmpty = false,
				hostLocal = true,
				auth = AuthType.Login,
				slurm = false,
				webhostWarning = null,
				fetchState = "verified",
				pending = false,
				latest = null,
				installed = "0.8.0"
			)
			items.any { it.pending }.shouldBe(false)
		}
	}
})
