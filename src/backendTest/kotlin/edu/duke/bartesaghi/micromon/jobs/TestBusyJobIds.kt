package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.services.RunStatus
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import java.time.Instant


class TestBusyJobIds : DescribeSpec({

	fun run(status: RunStatus, vararg jobs: Pair<String,RunStatus>) =
		ProjectRun(Instant.now(), jobs.map { (id, s) -> JobRun(id, s) }, status)

	describe("busyJobIds (issue 166)") {

		it("finds a block waiting or running in an active run") {
			val runs = listOf(
				run(RunStatus.Running, "a" to RunStatus.Running, "b" to RunStatus.Waiting),
			)
			busyJobIds(runs, listOf("a")) shouldBe setOf("a")
			busyJobIds(runs, listOf("b")) shouldBe setOf("b")
		}

		it("keeps only the busy blocks of a run of several blocks") {
			val runs = listOf(run(RunStatus.Running, "b" to RunStatus.Running))
			busyJobIds(runs, listOf("a", "b", "c")) shouldBe setOf("b")
		}

		it("ignores finished blocks and ended runs") {
			val runs = listOf(
				run(RunStatus.Running, "a" to RunStatus.Succeeded, "b" to RunStatus.Running),
				run(RunStatus.Succeeded, "c" to RunStatus.Succeeded),
				// a block left marked running in a run that already ended is not busy
				run(RunStatus.Failed, "d" to RunStatus.Running),
				run(RunStatus.Canceled, "e" to RunStatus.Waiting),
			)
			busyJobIds(runs, listOf("a", "c", "d", "e")) shouldBe emptySet()
		}

		it("finds nothing without runs") {
			busyJobIds(emptyList(), listOf("a")) shouldBe emptySet()
		}
	}
})
