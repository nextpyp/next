package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.mongo.getListOfDocuments
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.remote.ServiceException
import org.bson.Document
import java.time.Instant


data class JobRun(
	val jobId: String,
	var status: RunStatus
) {

	fun toDoc() = Document().apply {
		set("jobId", jobId)
		set("status", status.id)
	}

	companion object {

		fun fromDoc(doc: Document) = JobRun(
			jobId = doc.getString("jobId"),
			status = RunStatus[doc.getString("status")]
		)
	}

	fun toData(runId: Int): JobRunData =
		JobRunData(
			jobId,
			status,
			ClusterJob.getByOwner(JobOwner(jobId, runId).toString())
				.map { job -> job to job.getLog() }
				.sortedBy { (_, log) -> log?.history?.firstOrNull()?.timestamp ?: Long.MAX_VALUE }
				.map { (job, log) ->

					val arrayInfo = log
						?.arrayProgress
						?.let {
							ClusterJobData.ArrayInfo(
								size = job.commands.numJobs,
								started = it.numStarted,
								ended = it.numEnded,
								canceled = it.numCanceled,
								failed = it.numFailed
							)
						}

					// pick a representative RunStatus for this cluster job
					val status = if (log?.wasCanceled() == true) {
						RunStatus.Canceled
					} else if (arrayInfo != null) {
						if (arrayInfo.ended >= arrayInfo.started) {
							if (arrayInfo.failed > 0) {
								RunStatus.Failed
							} else {
								RunStatus.Succeeded
							}
						} else if (arrayInfo.started > 0) {
							RunStatus.Running
						} else {
							RunStatus.Waiting
						}
					} else {
						val history = log?.history ?: emptyList()
						if (history.any { it.status == ClusterJob.Status.Ended }) {
							when (log?.result?.type) {
								ClusterJobResultType.Success -> RunStatus.Succeeded
								ClusterJobResultType.Failure -> RunStatus.Failed
								ClusterJobResultType.Canceled -> RunStatus.Canceled
								null -> RunStatus.Failed
							}
						} else if (history.any { it.status == ClusterJob.Status.Abandoned }) {
							RunStatus.Failed
						} else if (history.any { it.status == ClusterJob.Status.Started }) {
							RunStatus.Running
						} else {
							RunStatus.Waiting
						}
					}

					ClusterJobData(
						job.id!!,
						job.webName,
						job.clusterName,
						status,
						arrayInfo,
						log?.launchedTimestamp(),
						log?.finishedTimestamp(),
					)
				}
		)
}

data class ProjectRun(
	val timestamp: Instant,
	val jobs: List<JobRun>,
	var status: RunStatus,
	var id: Int? = null
) {

	val idOrThrow get() =
		id ?: throw IllegalStateException("project run hasn't been saved yet, so it has no id")

	fun toDoc() = Document().apply {
		set("timestamp", timestamp.toEpochMilli())
		set("jobs", jobs.map { it.toDoc() })
		set("status", status.id)
	}

	companion object {

		fun fromDoc(doci: Int, doc: Document) = ProjectRun(
			timestamp = Instant.ofEpochMilli(doc.getLong("timestamp")),
			jobs = doc.getListOfDocuments("jobs")
				?.map { JobRun.fromDoc(it) }
				?: emptyList(),
			status = RunStatus[doc.getString("status")],
			id = doci
		)
	}

	fun getJob(jobId: String) =
		jobs
			.find { it.jobId == jobId }
			?: throw java.util.NoSuchElementException("no running job with id=$jobId")

	fun toData(): ProjectRunData =
		ProjectRunData(
			idOrThrow,
			timestamp.toEpochMilli(),
			status,
			jobs.map { it.toData(idOrThrow) }
		)
}


/**
 * The blocks of [jobIds] that are already waiting or running in a run of [runs] that is
 * still active. A block must not be in two active runs: both runs write to the block's
 * one folder, and pyp's merge then counts the files of both (issue 166).
 */
fun busyJobIds(runs: List<ProjectRun>, jobIds: Collection<String>): Set<String> {
	val active = listOf(RunStatus.Waiting, RunStatus.Running)
	return runs
		.filter { it.status in active }
		.flatMap { it.jobs }
		.filter { it.jobId in jobIds && it.status in active }
		.mapTo(LinkedHashSet()) { it.jobId }
}


/**
 * Throws a [ServiceException] for the user, naming the blocks with [nameOf], when any block of
 * [jobIds] is already waiting or running in an active run of [runs] (issue 166).
 */
fun refuseIfBusy(runs: List<ProjectRun>, jobIds: Collection<String>, nameOf: (String) -> String) {
	val busy = busyJobIds(runs, jobIds)
	if (busy.isEmpty()) {
		return
	}
	val names = busy.map(nameOf)
	val verb = if (names.size == 1) "is" else "are"
	throw ServiceException(
		"${names.joinToString(", ")} $verb already waiting or running;" +
			" stop that run in the jobs panel to run it again."
	)
}
