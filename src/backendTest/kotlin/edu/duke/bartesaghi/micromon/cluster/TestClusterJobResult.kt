package edu.duke.bartesaghi.micromon.cluster

import edu.duke.bartesaghi.micromon.RuntimeEnvironment
import edu.duke.bartesaghi.micromon.cluster.slurm.findSlurmCancel
import edu.duke.bartesaghi.micromon.cluster.slurm.slurmCancelResultType
import edu.duke.bartesaghi.micromon.services.ClusterJobResultType
import edu.duke.bartesaghi.micromon.services.RunStatus
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe


@EnabledIf(RuntimeEnvironment.Host::class)
class TestClusterJobResult : DescribeSpec({

	fun success(out: String?) =
		ClusterJob.Result(type = ClusterJobResultType.Success, out = out)

	describe("applyOutputSignals") {

		it("keeps a clean Relion log successful") {
			success("nextPYP (relion_refine) finished successfully")
				.applyOutputSignals()
				.type shouldBe ClusterJobResultType.Success
		}

		it("fails when pyp reports the Relion wrapper failed") {
			success("nextPYP (relion_refine) failed")
				.applyOutputSignals()
				.type shouldBe ClusterJobResultType.Failure
		}

		it("fails when a Relion subprocess failed but the wrapper still exited 0") {
			success("Command failed (exit code 1): /usr/local/bin/relion_refine_mpi --o Refine3D/job001/run")
				.applyOutputSignals()
				.type shouldBe ClusterJobResultType.Failure
		}

		it("fails when Relion itself says it is stopping") {
			success("ERROR:\nNo input particles\nRELION will stop now")
				.applyOutputSignals()
				.type shouldBe ClusterJobResultType.Failure
		}

		it("does not change an already-failed result") {
			ClusterJob.Result(type = ClusterJobResultType.Failure, out = "Command failed (exit code 1): relion_refine")
				.applyOutputSignals()
				.type shouldBe ClusterJobResultType.Failure
		}

		it("ignores empty output") {
			success(null).applyOutputSignals().type shouldBe ClusterJobResultType.Success
			success("").applyOutputSignals().type shouldBe ClusterJobResultType.Success
		}
	}

	describe("findSlurmCancel") {

		it("finds the cancel line of this cluster, with its timestamp prefix and dashed host name") {
			val out = """
				|Running tomo_swarm
				|[2026-05-27T14:23:03.300] error: *** JOB 7935478 ON hpc-bartesaghi-ferc-u-x29-27 CANCELLED AT 2026-05-27T14:23:03 DUE to SIGNAL Terminated ***
				|
			""".trimMargin()
			findSlurmCancel(out) shouldBe "DUE to SIGNAL Terminated"
		}

		it("still finds the older slurmstepd lines") {
			findSlurmCancel("slurmstepd-mathpad: error: *** JOB 13 ON mathpad CANCELLED AT 2020-07-16T11:37:37 DUE TO TIME LIMIT ***") shouldBe "DUE TO TIME LIMIT"
			findSlurmCancel("slurmstepd: error: *** JOB 937 ON localhost CANCELLED AT 2022-11-17T14:56:35 ***") shouldBe ""
		}

		it("finds nothing in a log without a cancel line") {
			findSlurmCancel(null) shouldBe null
			findSlurmCancel("nextPYP (tomo_swarm) finished successfully") shouldBe null
		}
	}

	describe("slurmCancelResultType") {

		fun typeOf(line: String, stopRequested: Boolean = false) =
			slurmCancelResultType(findSlurmCancel(line)!!, stopRequested)

		it("fails a job SLURM killed at its time limit, on preemption or on a node failure") {
			typeOf("[2026-05-27T14:23:03.300] error: *** JOB 7935478 ON hpc-bartesaghi-ferc-u-x29-27 CANCELLED AT 2026-05-27T14:23:03 DUE TO TIME LIMIT ***") shouldBe ClusterJobResultType.Failure
			typeOf("slurmstepd-mathpad: error: *** JOB 13 ON mathpad CANCELLED AT 2020-07-16T11:37:37 DUE TO TIME LIMIT ***") shouldBe ClusterJobResultType.Failure
			typeOf("[2026-05-27T14:23:03.300] error: *** JOB 7935478 ON hpc-bartesaghi-ferc-u-x29-27 CANCELLED AT 2026-05-27T14:23:03 DUE TO PREEMPTION ***") shouldBe ClusterJobResultType.Failure
			typeOf("[2026-05-27T14:23:03.300] error: *** JOB 7935478 ON hpc-bartesaghi-ferc-u-x29-27 CANCELLED AT 2026-05-27T14:23:03 DUE TO NODE FAILURE ***") shouldBe ClusterJobResultType.Failure
		}

		it("cancels a job stopped with scancel, which gives a signal or no reason") {
			typeOf("[2026-05-27T14:23:03.300] error: *** JOB 7935478 ON hpc-bartesaghi-ferc-u-x29-27 CANCELLED AT 2026-05-27T14:23:03 DUE to SIGNAL Terminated ***") shouldBe ClusterJobResultType.Canceled
			typeOf("slurmstepd: error: *** JOB 937 ON localhost CANCELLED AT 2022-11-17T14:56:35 ***") shouldBe ClusterJobResultType.Canceled
		}

		it("cancels a job someone pressed Stop on, whatever the reason") {
			typeOf("slurmstepd-mathpad: error: *** JOB 13 ON mathpad CANCELLED AT 2020-07-16T11:37:37 DUE TO TIME LIMIT ***", stopRequested = true) shouldBe ClusterJobResultType.Canceled
		}
	}

	describe("applyCancelRequest") {

		it("turns a clean end after a stop request into a cancel") {
			success("").applyCancelRequest(true).type shouldBe ClusterJobResultType.Canceled
		}

		it("keeps a failure that happened before the stop request") {
			ClusterJob.Result(type = ClusterJobResultType.Failure, out = "")
				.applyCancelRequest(true)
				.type shouldBe ClusterJobResultType.Failure
		}

		it("cancels a stopped job that exited nonzero without a cancel line") {
			success("")
				.applyCancelRequest(true)
				.applyExitCode(143)
				.type shouldBe ClusterJobResultType.Canceled
		}

		it("leaves a job nobody stopped alone") {
			success("").applyCancelRequest(false).type shouldBe ClusterJobResultType.Success
		}
	}

	describe("worstResultType") {

		it("fails a run whose split failed although its merge ended last and cleanly") {
			worstResultType(listOf(ClusterJobResultType.Success, ClusterJobResultType.Failure, ClusterJobResultType.Success)) shouldBe ClusterJobResultType.Failure
			worstResultType(listOf(ClusterJobResultType.Failure, ClusterJobResultType.Canceled)) shouldBe ClusterJobResultType.Failure
		}

		it("cancels a run with a canceled job and no failed one") {
			worstResultType(listOf(ClusterJobResultType.Success, ClusterJobResultType.Canceled)) shouldBe ClusterJobResultType.Canceled
		}

		it("succeeds only when every job succeeded") {
			worstResultType(listOf(ClusterJobResultType.Success, ClusterJobResultType.Success)) shouldBe ClusterJobResultType.Success
			worstResultType(emptyList()) shouldBe null
		}
	}

	describe("rollUpAttempts") {

		val S = ClusterJobResultType.Success
		val F = ClusterJobResultType.Failure
		val C = ClusterJobResultType.Canceled

		it("fails a run whose split tasks all failed and whose merge was then stopped") {
			rollUpAttempts(listOf(
				ClusterJobAttempt("pyp_launch", 1, S),
				ClusterJobAttempt("pyp_split", 2, F),
				ClusterJobAttempt("pyp_merge", 3, C)
			)) shouldBe F
		}

		it("succeeds when pyp's merge retried the failed split tasks and the retry succeeded") {
			rollUpAttempts(listOf(
				ClusterJobAttempt("pyp_launch", 1, S),
				ClusterJobAttempt("pyp_split", 2, F),
				ClusterJobAttempt("pyp_merge", 3, S),
				ClusterJobAttempt("pyp_split", 4, S),
				ClusterJobAttempt("pyp_merge", 5, S)
			)) shouldBe S
		}

		it("fails when the retry failed too") {
			rollUpAttempts(listOf(
				ClusterJobAttempt("pyp_split", 2, F),
				ClusterJobAttempt("pyp_merge", 3, S),
				ClusterJobAttempt("pyp_split", 4, F),
				ClusterJobAttempt("pyp_merge", 5, F)
			)) shouldBe F
		}
	}

	describe("Log.runStatus") {

		fun endedArray(started: Int, ended: Int, canceled: Int, failed: Int, vararg history: ClusterJob.Status) =
			ClusterJob.Log(
				clusterJobId = "job",
				arrayProgress = ClusterJob.ArrayProgress(started, ended, canceled, failed),
				history = history.map { ClusterJob.HistoryEntry(it) }.toMutableList()
			)

		it("reads an ended array job without a result of its own from its element counts") {
			endedArray(20, 20, 0, 0, ClusterJob.Status.Submitted, ClusterJob.Status.Started, ClusterJob.Status.Ended)
				.runStatus() shouldBe RunStatus.Succeeded
			endedArray(20, 20, 0, 1, ClusterJob.Status.Submitted, ClusterJob.Status.Started, ClusterJob.Status.Ended)
				.runStatus() shouldBe RunStatus.Failed
			endedArray(20, 20, 2, 0, ClusterJob.Status.Submitted, ClusterJob.Status.Started, ClusterJob.Status.Ended)
				.runStatus() shouldBe RunStatus.Canceled
		}

		it("reads an array canceled before all its elements started as canceled") {
			endedArray(5, 5, 0, 0, ClusterJob.Status.Submitted, ClusterJob.Status.Started, ClusterJob.Status.Canceling, ClusterJob.Status.Ended)
				.runStatus() shouldBe RunStatus.Canceled
		}

		it("still reads a job that ended with no result and no elements as failed") {
			ClusterJob.Log(clusterJobId = "job", history = mutableListOf(ClusterJob.HistoryEntry(ClusterJob.Status.Ended)))
				.runStatus() shouldBe RunStatus.Failed
			endedArray(0, 0, 0, 0, ClusterJob.Status.Submitted, ClusterJob.Status.Ended)
				.runStatus() shouldBe RunStatus.Failed
		}
	}
})
