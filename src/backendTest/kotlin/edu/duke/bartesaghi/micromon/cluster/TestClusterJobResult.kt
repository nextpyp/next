package edu.duke.bartesaghi.micromon.cluster

import edu.duke.bartesaghi.micromon.RuntimeEnvironment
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
