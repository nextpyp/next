package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.services.RunStatus
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kvision.remote.ServiceException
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

		it("finds only the busy blocks of a run of several blocks") {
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

	describe("refuseIfBusy (issue 166)") {

		val name = { id: String -> "B-$id" }

		it("refuses a block that is already running") {
			val runs = listOf(run(RunStatus.Running, "a" to RunStatus.Running))
			val ex = shouldThrow<ServiceException> { refuseIfBusy(runs, listOf("a"), name) }
			ex.message shouldContain "B-a is already waiting or running"
			ex.message shouldContain "stop that run in the jobs panel"
		}

		it("refuses the whole run of several blocks when one is busy, and names only the busy ones") {
			val runs = listOf(
				run(RunStatus.Running, "b" to RunStatus.Running, "d" to RunStatus.Waiting),
			)
			val ex = shouldThrow<ServiceException> { refuseIfBusy(runs, listOf("a", "b", "c", "d"), name) }
			ex.message shouldContain "B-b, B-d are already waiting or running"
			ex.message shouldNotContain "B-a"
			ex.message shouldNotContain "B-c"
		}

		it("allows a run when no block is busy") {
			val runs = listOf(
				run(RunStatus.Running, "x" to RunStatus.Running),
				run(RunStatus.Succeeded, "a" to RunStatus.Succeeded),
			)
			shouldNotThrowAny { refuseIfBusy(runs, listOf("a", "b"), name) }
		}
	}
})
