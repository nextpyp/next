package edu.duke.bartesaghi.micromon.services

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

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

	describe("resource limits") {

		fun limit(key: String) = SetupChecklist.limits.first { it.key == key }

		it("accepts a whole number at the minimum or above, or empty for no limit") {
			SetupChecklist.limitProblem(limit("web.maxCpusPerJob"), "64").shouldBe(null)
			SetupChecklist.limitProblem(limit("web.maxCpusPerJob"), "").shouldBe(null)
			SetupChecklist.limitProblem(limit("web.maxGpusPerJob"), "0").shouldBe(null)
		}

		it("refuses anything else") {
			SetupChecklist.limitProblem(limit("web.maxCpusPerJob"), "0")
				.shouldBe("web.maxCpusPerJob must be at least 1, or empty for no limit.")
			SetupChecklist.limitProblem(limit("web.maxMemoryGiBPerCpu"), "lots")
				.shouldBe("web.maxMemoryGiBPerCpu must be a whole number, or empty for no limit.")
			SetupChecklist.limitProblem(limit("web.maxGpusPerJob"), "-1").shouldNotBe(null)
			SetupChecklist.limitProblem(limit("web.allowParallelJobRuns"), "yes")
				.shouldBe("web.allowParallelJobRuns must be true or false.")
			SetupChecklist.limitProblem(limit("web.allowParallelJobRuns"), "false").shouldBe(null)
		}

		it("covers every limit the website reads") {
			SetupChecklist.limits.map { it.key }.shouldBe(listOf(
				"web.maxProjectsPerUser",
				"web.allowParallelJobRuns",
				"web.maxCpusPerJob",
				"web.maxGpusPerJob",
				"web.maxCpusPerGpu",
				"web.maxMemoryGiBPerCpu",
			))
		}

		it("reads what is waiting in the pending file") {
			SetupChecklist.parsePending(
				"# user = admin\n# time = now\nweb.maxCpusPerJob = \"64\"\nweb.maxGpusPerJob = \"\"\n"
			).shouldBe(mapOf("web.maxCpusPerJob" to "64", "web.maxGpusPerJob" to ""))
		}
	}
})
