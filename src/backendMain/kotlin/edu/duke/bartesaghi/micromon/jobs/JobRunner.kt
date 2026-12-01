package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.Config
import edu.duke.bartesaghi.micromon.cleanupStackTrace
import edu.duke.bartesaghi.micromon.cluster.Cluster
import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.services.ClusterJobResultType
import edu.duke.bartesaghi.micromon.services.ContainerFetch
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.MaintenanceNotice
import edu.duke.bartesaghi.micromon.services.RunStatus
import edu.duke.bartesaghi.micromon.uniqueKey
import io.kvision.remote.ServiceException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext


/**
 * Runs jobs for a project and keeps track of their progress/status
 */
class JobRunner(val project: Project) {

	constructor (userId: String, projectId: String) : this(Database.instance.projects.getProjectOrThrow(userId, projectId))

	private val scheduler = Companion.schedulerFor(project.userId, project.projectId)

	/**
	 * Snapshot of project runs and the job graph for one scheduler pass.
	 * [Project.downstreamInfo] loads every job in the project; building it once per tick
	 * avoids repeating that (and the graph walks) for every waiting block.
	 */
	private inner class Tick(
		val runs: List<ProjectRun>,
		val downstream: Project.DownstreamInfo,
		val ancestorIds: Map<String,Set<String>>,
		val descendantIds: Map<String,Set<String>>,
		/** Blocks that haven't finished yet, so anything downstream of them isn't ready to run. */
		val unfinishedIds: Set<String>,
		val runningIds: Set<String>
	) {
		val jobsById get() = downstream.projectJobsById
	}

	private fun newTick(): Tick {

		val downstream = project.downstreamInfo()
		val runs = project.getRuns()

		val unfinishedIds = HashSet<String>()
		val runningIds = HashSet<String>()
		for (run in runs) {
			val runActive = run.status == RunStatus.Waiting || run.status == RunStatus.Running
			for (jobRun in run.jobs) {
				// a block recorded as running still holds up its downstream blocks,
				// even if its run somehow ended without it
				if (jobRun.status == RunStatus.Running) {
					runningIds.add(jobRun.jobId)
					unfinishedIds.add(jobRun.jobId)
				} else if (runActive && jobRun.status == RunStatus.Waiting) {
					unfinishedIds.add(jobRun.jobId)
				}
			}
		}

		// only the blocks we might schedule need their graph relationships resolved
		val ancestorIds = unfinishedIds.associateWith { downstream.ancestorIds(it) }
		val descendantIds = unfinishedIds.associateWith { id ->
			val job = downstream.projectJobsById[id]
				?: return@associateWith emptySet()
			downstream.jobsIterative(listOf(job)).mapTo(HashSet()) { it.idOrThrow }
		}

		return Tick(runs, downstream, ancestorIds, descendantIds, unfinishedIds, runningIds)
	}

	/**
	 * True iff [jobId] can start right now: every block it depends on has finished, and no block
	 * that depends on it is already running. Blocks in independent dependency chains don't block
	 * each other, so they can run in parallel.
	 */
	private fun isReadyToRun(tick: Tick, jobId: String, runningIds: Set<String>): Boolean {

		// wait for upstream blocks that are still queued or running
		val ancestorIds = tick.ancestorIds[jobId] ?: emptySet()
		if (ancestorIds.any { it in tick.unfinishedIds }) {
			return false
		}

		// don't start a block while something that consumes its outputs is already running
		val descendantIds = tick.descendantIds[jobId] ?: emptySet()
		return descendantIds.none { it in runningIds }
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
		// throws if any of the blocks is already in an active run
		val pushed = project.pushRun(run)

		// notify listeners
		notifyListeners { listener ->
			listener.onInit(project.userId, project.projectId, pushed.idOrThrow, pushed.timestamp, pushed.jobs.map { it.jobId })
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

		// do this before the tick snapshot, since it can finish blocks (and hence change run state)
		recoverStuckRunningBlocks(project.getRuns())

		val tick = newTick()

		if (!Config.instance.web.allowParallelJobRuns) {
			tryRunNextJobSerial(tick)
			return
		}

		var runningJobIds = tick.runningIds

		for (run in tick.runs) {

			if (run.status != RunStatus.Waiting && run.status != RunStatus.Running) {
				continue
			}

			if (run.status == RunStatus.Waiting) {
				run.status = RunStatus.Running
				project.updateRunStatus(run)
				notifyListeners { listener ->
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

				if (!isReadyToRun(tick, job.idOrThrow, runningJobIds)) {
					continue
				}

				val ownerId = JobOwner(job.idOrThrow, run.idOrThrow).toString()
				if (hasActiveClusterJobs(ownerId)) {
					// cluster work is already in flight for this block (eg from a duplicate launch attempt)
					run.getJob(job.idOrThrow).status = RunStatus.Running
					project.updateRunJobStatus(run, job.idOrThrow)
					runningJobIds = runningJobIds + job.idOrThrow
					continue
				}

				run.getJob(job.idOrThrow).status = RunStatus.Running
				project.updateRunJobStatus(run, job.idOrThrow)
				runningJobIds = runningJobIds + job.idOrThrow

				launchJob(run, job, tick.downstream)
			}
		}
	}

	/**
	 * Serial mode: only one job runs in the project at a time. Starts the first waiting job whose
	 * upstream blocks have all finished. Used when [Config.instance.web.allowParallelJobRuns] is false.
	 */
	private suspend fun tryRunNextJobSerial(tick: Tick) {

		if (tick.runningIds.isNotEmpty()) {
			return
		}

		val activeRuns = tick.runs
			.filter { it.status == RunStatus.Waiting || it.status == RunStatus.Running }

		// finish any runs that have nothing left to do
		for (run in activeRuns) {
			if (run.jobs.none { it.status == RunStatus.Waiting || it.status == RunStatus.Running }) {
				finishRun(run)
			}
		}

		// find the next block to run, looking at every active run so a block blocked by an upstream
		// block in another run doesn't stall the whole project
		var nextRun: ProjectRun? = null
		var nextJobRun: JobRun? = null
		for (run in activeRuns) {
			nextJobRun = run.jobs.firstOrNull {
				it.status == RunStatus.Waiting && isReadyToRun(tick, it.jobId, tick.runningIds)
			}
			if (nextJobRun != null) {
				nextRun = run
				break
			}
		}
		val run = nextRun ?: return
		val jobRun = nextJobRun ?: return

		if (run.status == RunStatus.Waiting) {
			run.status = RunStatus.Running
			project.updateRunStatus(run)
			notifyListeners { listener ->
				listener.onStart(project.userId, project.projectId, run.idOrThrow)
			}
		}

		val ownerId = JobOwner(jobRun.jobId, run.idOrThrow).toString()
		if (hasActiveClusterJobs(ownerId)) {
			run.getJob(jobRun.jobId).status = RunStatus.Running
			project.updateRunJobStatus(run, jobRun.jobId)
			return
		}

		val job = tick.jobsById[jobRun.jobId] ?: return
		run.getJob(jobRun.jobId).status = RunStatus.Running
		project.updateRunJobStatus(run, jobRun.jobId)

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

		notifyListeners { listener ->
			listener.onStartJob(project.userId, project.projectId, run.idOrThrow, job.idOrThrow)
		}

		try {
			job.launch(run.idOrThrow)
		} catch (t: Throwable) {
			val errorMessage = when (t) {
				is ServiceException -> {
					Backend.log.warn("Job ${job.idOrThrow} failed to launch: ${t.message}")
					Backend.log.debug("Job failed to launch with user error", t.cleanupStackTrace())
					t.message
				}
				is ClusterJob.ValidationFailedException -> {
					Backend.log.warn("Job failed to launch: ${t.message}")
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
		project.updateRunStatus(run)

		// notify listeners
		notifyListeners { listener ->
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
		project.updateRunJobStatus(run, jobId)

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
		notifyListeners { listener ->
			listener.onFinishJob(project.userId, project.projectId, run.idOrThrow, jobData, status, errorMessage)
		}

		// finish the run if needed
		if (run.jobs.none { it.status == RunStatus.Waiting || it.status == RunStatus.Running }) {
			finishRun(run)
		}

		// this block's outputs are missing or out of date now,
		// so nothing waiting downstream of it can run
		if (status == RunStatus.Failed || status == RunStatus.Canceled) {
			skipDownstreamJobs(job, status)
		}

		tryRunNextJobs()
	}

	/**
	 * Cancels the blocks waiting on the outputs of [job], directly or indirectly, since those
	 * outputs will never arrive. Covers every active run, not just the one [job] ran in, so a
	 * downstream block queued separately doesn't start against stale or missing inputs.
	 */
	private suspend fun skipDownstreamJobs(job: Job, upstreamStatus: RunStatus) {

		val downstreamIds = project.downstreamInfo()
			.jobsIterative(listOf(job))
			.mapTo(HashSet()) { it.idOrThrow }
		if (downstreamIds.isEmpty()) {
			return
		}

		val verb = when (upstreamStatus) {
			RunStatus.Canceled -> "was canceled"
			else -> "failed"
		}
		val reason = "Skipped because the upstream block \"${job.name}\" $verb."

		for (run in project.getRuns()) {

			if (run.status != RunStatus.Waiting && run.status != RunStatus.Running) {
				continue
			}

			val skippedJobRuns = run.jobs
				.filter { it.status == RunStatus.Waiting && it.jobId in downstreamIds }
			if (skippedJobRuns.isEmpty()) {
				continue
			}

			for (jobRun in skippedJobRuns) {
				jobRun.status = RunStatus.Canceled
			}
			project.updateRunJobStatuses(run, skippedJobRuns.map { it.jobId })

			for (jobRun in skippedJobRuns) {
				val skippedJobData = Job.fromIdOrThrow(jobRun.jobId).data()
				notifyListeners { listener ->
					listener.onFinishJob(project.userId, project.projectId, run.idOrThrow, skippedJobData, jobRun.status, reason)
				}
			}

			if (run.jobs.none { it.status == RunStatus.Waiting || it.status == RunStatus.Running }) {
				finishRun(run)
			}
		}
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
				project.updateRunJobStatus(run, job.jobId)

				// get the job data
				val jobData = Job.fromIdOrThrow(job.jobId).data()

				// notify listeners
				notifyListeners { listener ->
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

	/**
	 * Cancels a single block in a run, along with every block waiting downstream of it
	 * (in any active run). Other blocks in the same run that don't depend on [jobId] keep going.
	 */
	suspend fun cancelJob(runId: Int, jobId: String) {

		val run = project.getRun(runId)
			?: run {
				Backend.log.warn("trying to cancel job $jobId, but can't find run $runId in project ${project.projectId}")
				return
			}

		// only blocks in this project's run can be canceled through it
		val jobRun = run.jobs.find { it.jobId == jobId }
			?: run {
				Backend.log.warn("trying to cancel job $jobId, but it's not in run $runId in project ${project.projectId}")
				return
			}

		val job = Job.fromIdOrThrow(jobId)

		when (jobRun.status) {

			RunStatus.Waiting -> {

				// not started yet, so just cancel it right now
				jobRun.status = RunStatus.Canceled
				project.updateRunJobStatus(run, jobId)

				val jobData = job.data()
				notifyListeners { listener ->
					listener.onFinishJob(project.userId, project.projectId, run.idOrThrow, jobData, jobRun.status, null)
				}

				if (run.jobs.none { it.status == RunStatus.Waiting || it.status == RunStatus.Running }) {
					finishRun(run)
				}

				skipDownstreamJobs(job, RunStatus.Canceled)
				tryRunNextJobs()
			}

			RunStatus.Running -> {

				// skip the downstream blocks now, rather than waiting for the cluster to confirm the cancel
				skipDownstreamJobs(job, RunStatus.Canceled)

				when (job.cancel(run.idOrThrow)) {

					// the cluster isn't running anything for this block anymore,
					// so there won't be a finish event later: finish it now
					Cluster.CancelResult.UnknownJob,
					Cluster.CancelResult.AllCanceled -> finished(runId, jobId, RunStatus.Canceled)

					// finished() will get called when the cluster jobs end
					Cluster.CancelResult.CancelRequested -> Unit
				}
			}

			// already done, nothing to cancel
			else -> Unit
		}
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

		/**
		 * Starts the runs that were left waiting when the website stopped (issue 122): a run saved
		 * by init() whose website stopped before startFistJobIfIdle() ran, or a run whose next
		 * block was due while the website was down. Without this, such a run waits until someone
		 * clicks Run again. Call once at startup, after the cluster and the runners are ready.
		 *
		 * This can't start a block twice: the scheduler only launches blocks still marked waiting,
		 * skips a block whose cluster jobs are already in flight, and coalesces with a Run click
		 * through the per-project scheduler state. Blocks still marked running are left to the
		 * cluster's end signal and the reconcile loop.
		 */
		fun resumeAfterRestart() {

			// while the container is missing or new jobs are paused for maintenance, a launch
			// would only fail the run; leave the runs waiting instead, so a Run click starts
			// them once the container is there or maintenance is off
			ContainerFetch.launchBlockMessage()?.let { message ->
				Backend.log.warn("Not resuming waiting runs at startup: $message")
				return
			}
			MaintenanceNotice.read()?.let { message ->
				Backend.log.warn("Not resuming waiting runs at startup: $message")
				return
			}

			val projects = try {
				Database.instance.projects.getAllRunningOrWaiting { docs ->
					docs.mapNotNull { doc ->
						val userId = doc.getString("userId") ?: return@mapNotNull null
						val projectId = doc.getString("projectId") ?: return@mapNotNull null
						userId to projectId
					}.toList()
				}
			} catch (t: Throwable) {
				Backend.log.error("Could not list projects with active runs at startup", t)
				return
			}
			if (projects.isEmpty()) {
				return
			}
			Backend.log.info("Resuming active runs of ${projects.size} project(s) after startup")

			launchEachIsolated(
				Backend.instance.scope,
				projects,
				onError = { (userId, projectId), t ->
					Backend.log.error("Could not resume the runs of project $userId/$projectId at startup", t)
				}
			) { (userId, projectId) ->
				JobRunner(userId, projectId).startFistJobIfIdle()
			}
		}

		/**
		 * Launches [block] for each item in its own coroutine of [scope]. A failure for one item
		 * goes to [onError] and does not stop the others.
		 */
		internal fun <T> launchEachIsolated(
			scope: CoroutineScope,
			items: Collection<T>,
			onError: (T, Throwable) -> Unit,
			block: suspend (T) -> Unit
		): List<kotlinx.coroutines.Job> =
			items.map { item ->
				scope.launch {
					try {
						block(item)
					} catch (t: CancellationException) {
						throw t
					} catch (t: Throwable) {
						onError(item, t)
					}
				}
			}

		// NOTE: listeners get added, removed, and iterated over by different requests at the same time,
		//       so this needs a map that's safe to change while it's being read
		private val listeners = ConcurrentHashMap<Long,Listener>()

		/**
		 * Listen in on all the ClusterJob traffic, for curiosity's sake.
		 * It's not crucial that any particular event is received by anyone in particular.
		 */
		fun addListener(listener: Listener): Long {
			synchronized(listeners) {
				val id = listeners.uniqueKey()
				listeners[id] = listener
				return id
			}
		}

		fun removeListener(id: Long) {
			listeners.remove(id)
		}

		/**
		 * Calls [block] for every listener, and keeps going when one of them fails.
		 *
		 * The callers update run and job statuses around these calls, and then go on to finish
		 * the run and start the next jobs. A page that went away at the wrong moment must not
		 * cut that short, or the run would stay marked as running with nothing left to end it.
		 */
		private suspend fun notifyListeners(block: suspend (Listener) -> Unit) {
			for (l in listeners.values) {
				try {
					block(l)
				} catch (t: Throwable) {
					// if the caller itself was cancelled, there's no point in going on
					coroutineContext.ensureActive()
					Backend.log.error("A job runner listener failed, continuing with the others", t)
				}
			}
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
