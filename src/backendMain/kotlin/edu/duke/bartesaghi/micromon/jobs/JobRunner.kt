package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.Config
import edu.duke.bartesaghi.micromon.cleanupStackTrace
import edu.duke.bartesaghi.micromon.cluster.Cluster
import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.services.ClusterJobResultType
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.RunStatus
import edu.duke.bartesaghi.micromon.uniqueKey
import io.kvision.remote.ServiceException
import java.time.Instant
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean


/**
 * Runs jobs for a project and keeps track of their progress/status
 */
class JobRunner(val project: Project) {

	constructor (userId: String, projectId: String) : this(Database.instance.projects.getProjectOrThrow(userId, projectId))

	private val scheduler = Companion.schedulerFor(project.userId, project.projectId)

	/** All job IDs currently running in this project (across all runs). */
	private fun runningJobIds(runs: List<ProjectRun>): Set<String> =
		runs.flatMap { run -> run.jobs.filter { it.status == RunStatus.Running }.map { it.jobId } }
			.toSet()

	/**
	 * Snapshot of project runs and the job graph for one scheduler pass.
	 * [Project.downstreamInfo] loads every job in the project; building it once per tick
	 * avoids repeating that (and a descendant walk) for every waiting block.
	 */
	private inner class Tick(
		val runs: List<ProjectRun>,
		val downstream: Project.DownstreamInfo,
		val descendantIds: Map<String,Set<String>>
	) {
		val jobsById get() = downstream.projectJobsById
	}

	private fun newTick(): Tick {
		val downstream = project.downstreamInfo()
		val runs = project.getRuns()
		val relevantIds = HashSet<String>()
		for (run in runs) {
			if (run.status != RunStatus.Waiting && run.status != RunStatus.Running) {
				continue
			}
			for (jobRun in run.jobs) {
				if (jobRun.status == RunStatus.Waiting || jobRun.status == RunStatus.Running) {
					relevantIds.add(jobRun.jobId)
				}
			}
		}
		val descendantIds = relevantIds.associateWith { id ->
			val job = downstream.projectJobsById[id]
				?: return@associateWith emptySet()
			downstream.jobsIterative(listOf(job)).mapTo(HashSet()) { it.idOrThrow }
		}
		return Tick(runs, downstream, descendantIds)
	}

	/**
	 * True iff [jobId] can run in parallel with all [runningJobIds]: neither [jobId] nor any of those
	 * jobs is downstream of the other (they are in independent dependency chains).
	 */
	private fun isIndependentOf(tick: Tick, jobId: String, runningJobIds: Set<String>): Boolean {
		if (runningJobIds.isEmpty()) return true
		val downstreamOfJob = tick.descendantIds[jobId] ?: emptySet()
		for (runningId in runningJobIds) {
			val downstreamOfRunning = tick.descendantIds[runningId] ?: emptySet()
			if (jobId in downstreamOfRunning) return false
			if (runningId in downstreamOfJob) return false
		}
		return true
	}

	/**
	 * Initializes a new run, adds it to the running queue for the project
	 */
	suspend fun init(jobIds: List<String>) {

		// get the jobs in sorted order for processing
		val jobs = jobIds
			.map { Job.fromIdOrThrow(it) }
			.let { project.downstreamInfo().topoSort(it) }

		// save this job order to the project
		val run = ProjectRun(
			timestamp = Instant.now(),
			jobs = jobs.map {
				JobRun(it.idOrThrow, RunStatus.Waiting)
			},
			status = RunStatus.Waiting
		)
		val runId = project.pushRun(run)

		// notify listeners
		for (listener in listeners.values) {
			listener.onInit(project.userId, project.projectId, runId, run.timestamp, jobs.map { it.idOrThrow })
		}
	}

	/**
	 * Call after init() to start jobs that can run (including from independent chains).
	 * Does not wait for results so the UI stays responsive.
	 */
	suspend fun startFistJobIfIdle() {
		tryRunNextJobs()
	}

	/**
	 * Tries to start the next job from every run whose next waiting job is independent of
	 * all currently running jobs (and any jobs we start in this call). This allows multiple
	 * chains to run in parallel when they have no dependency relationship.
	 * Will start project runs as needed. Project runs are only finished when they have no jobs left.
	 * When [Config.instance.web.allowParallelJobRuns] is false, uses serial mode (one job per project at a time).
	 *
	 * Concurrent callers are coalesced: only one scheduler runs at a time per project, and any
	 * requests that arrive while it is running are picked up before it exits.
	 */
	private suspend fun tryRunNextJobs() {
		if (!scheduler.running.compareAndSet(false, true)) {
			scheduler.needsRun.set(true)
			return
		}
		try {
			do {
				scheduler.needsRun.set(false)
				tryRunNextJobsOnce()
			} while (scheduler.needsRun.get())
		} finally {
			scheduler.running.set(false)
		}
		if (scheduler.needsRun.get()) {
			tryRunNextJobs()
		}
	}

	private fun hasActiveClusterJobs(ownerId: String): Boolean {
		val jobs = ClusterJob.getByOwner(ownerId)
		if (jobs.isEmpty()) {
			return false
		}
		val logs = jobs.associateWith { it.getLog() }
		return jobs.any { job ->
			val log = logs[job]
			log == null || log.status() !in listOf(ClusterJob.Status.Ended, ClusterJob.Status.Abandoned)
		}
	}

	/** Unblocks runs where cluster work finished but owner notification was missed. */
	private suspend fun recoverStuckRunningBlocks(runs: List<ProjectRun>) {
		for (run in runs) {
			if (run.status != RunStatus.Waiting && run.status != RunStatus.Running) {
				continue
			}
			for (jobRun in run.jobs) {
				if (jobRun.status != RunStatus.Running) {
					continue
				}
				val ownerId = JobOwner(jobRun.jobId, run.idOrThrow).toString()
				Cluster.notifyOwnerIfAllClusterJobsDone(ownerId, JobRunner)
			}
		}
	}

	private suspend fun tryRunNextJobsOnce() {
		val tick = newTick()
		recoverStuckRunningBlocks(tick.runs)

		if (!Config.instance.web.allowParallelJobRuns) {
			tryRunNextJobSerial(tick)
			return
		}

		var runningJobIds = runningJobIds(tick.runs)

		for (run in tick.runs) {

			if (run.status != RunStatus.Waiting && run.status != RunStatus.Running) {
				continue
			}

			if (run.status == RunStatus.Waiting) {
				run.status = RunStatus.Running
				project.updateRun(run)
				for (listener in listeners.values) {
					listener.onStart(project.userId, project.projectId, run.idOrThrow)
				}
			}

			val waitingJobs = run.jobs.filter { it.status == RunStatus.Waiting }
			if (waitingJobs.isEmpty()) {
				if (run.jobs.none { it.status == RunStatus.Running }) {
					finishRun(run)
				}
				continue
			}

			for (jobRun in waitingJobs) {
				if (jobRun.status != RunStatus.Waiting) {
					continue
				}
				val job = tick.jobsById[jobRun.jobId] ?: continue

				if (!isIndependentOf(tick, job.idOrThrow, runningJobIds)) {
					continue
				}

				val ownerId = JobOwner(job.idOrThrow, run.idOrThrow).toString()
				if (hasActiveClusterJobs(ownerId)) {
					// cluster work is already in flight for this block (eg from a duplicate launch attempt)
					run.getJob(job.idOrThrow).status = RunStatus.Running
					project.updateRun(run)
					runningJobIds = runningJobIds + job.idOrThrow
					continue
				}

				run.getJob(job.idOrThrow).status = RunStatus.Running
				project.updateRun(run)
				runningJobIds = runningJobIds + job.idOrThrow

				launchJob(run, job, tick.downstream)
			}
		}
	}

	/**
	 * Serial mode: only one job runs in the project at a time. Starts the first waiting job
	 * from the first run that has one. Used when [Config.instance.web.allowParallelJobRuns] is false.
	 */
	private suspend fun tryRunNextJobSerial(tick: Tick) {

		if (runningJobIds(tick.runs).isNotEmpty()) {
			return
		}

		val run = tick.runs
			.firstOrNull { it.status == RunStatus.Waiting || it.status == RunStatus.Running }
			?: return

		if (run.status == RunStatus.Waiting) {
			run.status = RunStatus.Running
			project.updateRun(run)
			for (listener in listeners.values) {
				listener.onStart(project.userId, project.projectId, run.idOrThrow)
			}
		}

		if (run.jobs.any { it.status == RunStatus.Running }) {
			return
		}

		val waitingJobRun = run.jobs.firstOrNull { it.status == RunStatus.Waiting }
			?: run {
				if (run.jobs.none { it.status == RunStatus.Running }) {
					finishRun(run)
				}
				return
			}

		if (waitingJobRun.status != RunStatus.Waiting) {
			return
		}

		val ownerId = JobOwner(waitingJobRun.jobId, run.idOrThrow).toString()
		if (hasActiveClusterJobs(ownerId)) {
			run.getJob(waitingJobRun.jobId).status = RunStatus.Running
			project.updateRun(run)
			return
		}

		val job = tick.jobsById[waitingJobRun.jobId] ?: return
		run.getJob(waitingJobRun.jobId).status = RunStatus.Running
		project.updateRun(run)

		launchJob(run, job, tick.downstream)
	}

	private suspend fun launchJob(run: ProjectRun, job: Job, downstream: Project.DownstreamInfo) {

		val ownerId = JobOwner(job.idOrThrow, run.idOrThrow).toString()
		if (hasActiveClusterJobs(ownerId)) {
			return
		}

		val jobsToUpdate = mutableListOf(job)
		jobsToUpdate += downstream.jobsIterative(jobsToUpdate)
		for (j in jobsToUpdate) {
			if (!j.stale) {
				j.stale = true
				j.update()
			}
		}

		for (listener in listeners.values) {
			listener.onStartJob(project.userId, project.projectId, run.idOrThrow, job.idOrThrow)
		}

		try {
			job.launch(run.idOrThrow)
		} catch (t: Throwable) {
			val errorMessage = when (t) {
				is ServiceException -> {
					Backend.log.debug("Job failed to launch with user error", t.cleanupStackTrace())
					t.message
				}
				else -> {
					Backend.log.error("Job failed to launch", t.cleanupStackTrace())
					null
				}
			}
			try {
				finished(run.idOrThrow, job.idOrThrow, RunStatus.Failed, errorMessage)
			} catch (t2: Throwable) {
				Backend.log.error("Failed to finish failed job run", t2)
			}
		}
	}

	private suspend fun finishRun(run: ProjectRun) {

		// update the project run status
		run.status = if (run.jobs.any { it.status == RunStatus.Canceled }) {
			RunStatus.Canceled
		} else if (run.jobs.any { it.status == RunStatus.Failed }) {
			RunStatus.Failed
		} else {
			RunStatus.Succeeded
		}
		project.updateRun(run)

		// notify listeners
		for (listener in listeners.values) {
			listener.onFinish(project.userId, project.projectId, run.idOrThrow, run.status)
		}
	}

	/**
	 * Call this when a job is finished running.
	 * Finishes the job run, and the project run too if needed.
	 * Tries to run the next job after finish tasks are complete.
	 */
	suspend fun finished(runId: Int, jobId: String, status: RunStatus, errorMessage: String? = null) {

		val run = project.getRun(runId)
			?: run {
				Backend.log.warn("finished job $jobId, but can't find run $runId in project ${project.projectId}")
				return
			}

		val jobRun = run.getJob(jobId)

		// only finish running jobs
		if (jobRun.status != RunStatus.Running) {
			if (jobRun.status != status) {
				Backend.log.warn("tried to finish a job that wasn't running: $runId, $jobId, $status")
			}
			return
		}

		// update the job status
		jobRun.status = status
		project.updateRun(run)

		// if the job wasn't canceled, remove any stale status
		val job = Job.fromIdOrThrow(jobId)
		if (status == RunStatus.Succeeded) {
			job.stale = false
			job.update()

			// and execute any post-run job actions
			job.finished()
		}

		// get the new job data
		val jobData = job.data()

		// notify listeners
		for (listener in listeners.values) {
			listener.onFinishJob(project.userId, project.projectId, run.idOrThrow, jobData, status, errorMessage)
		}

		// finish the run if needed
		if (run.jobs.none { it.status == RunStatus.Waiting || it.status == RunStatus.Running }) {
			finishRun(run)
		}

		tryRunNextJobs()
	}

	suspend fun cancel(runId: Int) {

		val run = project.getRun(runId)
			?: run {
				Backend.log.warn("trying to cancel, but can't find run $runId in project ${project.projectId}")
				return
			}

		// cancel waiting jobs right now
		for (job in run.jobs) {
			if (job.status == RunStatus.Waiting) {

				// cancel the job
				job.status = RunStatus.Canceled
				project.updateRun(run)

				// get the job data
				val jobData = Job.fromIdOrThrow(job.jobId).data()

				// notify listeners
				for (listener in listeners.values) {
					listener.onFinishJob(project.userId, project.projectId, run.idOrThrow, jobData, job.status, null)
				}
			}
		}

		// ask any running jobs to cancel
		val jobsToFinish = ArrayList<JobRun>()
		var waitingForJobs = false
		for (job in run.jobs) {
			if (job.status == RunStatus.Running) {
				when (Job.fromIdOrThrow(job.jobId).cancel(run.idOrThrow)) {

					Cluster.CancelResult.UnknownJob -> {
						// the cluster doesn't know about this job, so finish it right after we're done here
						jobsToFinish.add(job)
					}

					Cluster.CancelResult.AllCanceled -> {
						// the cluster says it's all canceled, so finish it right after we're done here
						jobsToFinish.add(job)
					}

					Cluster.CancelResult.CancelRequested -> {
						// don't finish this job now, finished() should get called in the future
						waitingForJobs = true
					}
				}
			}
		}

		// finish any jobs now that aren't running on the cluster, since they won't get finish events later
		for (job in jobsToFinish) {
			finished(runId, job.jobId, RunStatus.Canceled)
		}

		// if we didn't finish any jobs now, and we're not waiting for any jobs to finish later,
		// that means finishRun() will never get called for this run, so call it now,
		// then try to run the next job
		if (jobsToFinish.isEmpty() && !waitingForJobs) {
			finishRun(run)
			tryRunNextJobs()
		}

		// otherwise, wait for the finished() calls to come in
	}


	interface Listener {
		suspend fun onInit(userId: String, projectId: String, runId: Int, timestamp: Instant, jobIds: List<String>)
		suspend fun onStart(userId: String, projectId: String, runId: Int)
		suspend fun onStartJob(userId: String, projectId: String, runId: Int, jobId: String)
		suspend fun onFinishJob(userId: String, projectId: String, runId: Int, job: JobData, status: RunStatus, launchError: String?)
		suspend fun onFinish(userId: String, projectId: String, runId: Int, status: RunStatus)
	}

	companion object : ClusterJob.OwnerListener {

		override val id = "job"

		private class SchedulerState {
			val running = AtomicBoolean(false)
			val needsRun = AtomicBoolean(false)
		}

		private val schedulers = ConcurrentHashMap<String, SchedulerState>()

		private fun schedulerFor(userId: String, projectId: String): SchedulerState =
			schedulers.getOrPut("$userId/$projectId") { SchedulerState() }

		fun init() {
			// register as an ClusterJob owner listener
			ClusterJob.ownerListeners.add(this)
		}

		private val listeners = HashMap<Long,Listener>()

		/**
		 * Listen in on all the ClusterJob traffic, for curiosity's sake.
		 * It's not crucial that any particular event is received by anyone in particular.
		 */
		fun addListener(listener: Listener): Long {
			val id = listeners.uniqueKey()
			listeners[id] = listener
			return id
		}

		fun removeListener(id: Long) {
			listeners.remove(id)
		}

		override suspend fun ended(ownerId: String, resultType: ClusterJobResultType) {

			val owner = JobOwner.fromString(ownerId) ?: return
			val job = Job.fromId(owner.jobId) ?: return
			val status = when (resultType) {
				ClusterJobResultType.Success -> RunStatus.Succeeded
				ClusterJobResultType.Failure -> RunStatus.Failed
				ClusterJobResultType.Canceled -> RunStatus.Canceled
			}

			JobRunner(job.userId, job.projectId).finished(owner.runId, job.idOrThrow, status)
		}
	}
}
