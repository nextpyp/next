package edu.duke.bartesaghi.micromon.cluster

import com.mongodb.client.model.Updates
import com.mongodb.client.model.Updates.push
import com.mongodb.client.model.Updates.set
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.cluster.slurm.SBatch
import edu.duke.bartesaghi.micromon.cluster.standalone.PseudoCluster
import edu.duke.bartesaghi.micromon.linux.InstanceFile
import edu.duke.bartesaghi.micromon.linux.userprocessor.deleteAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.editPermissionsAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeStringAs
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.services.ClusterJobResultType
import edu.duke.bartesaghi.micromon.services.ClusterMode
import edu.duke.bartesaghi.micromon.services.ContainerFetch
import edu.duke.bartesaghi.micromon.services.StreamLog
import edu.duke.bartesaghi.micromon.sessions.Session
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap


interface Cluster {

	val clusterMode: ClusterMode

	val commandsConfig: Commands.Config

	/**
	 * Throw an error if the job is somehow not valid.
	 * If the user should be notified about the error, throw a ClusterJob.ValidationFailedException specifically
	 */
	fun validate(job: ClusterJob)

	/**
	 * Builds the batch script to run the job.
	 */
	suspend fun buildScript(clusterJob: ClusterJob, commands: String): String {
		// by default, just wrap the commands in a simple bash script, with no other fanfare
		// otherwise, can be overridden in subclasses (like SBatch)
		return """
			|#!/bin/bash
			|set -o pipefail
			|
			|$commands
		""".trimMargin()
	}

	suspend fun launch(clusterJob: ClusterJob, scriptPath: Path): ClusterJob.LaunchResult?

	suspend fun waitingReason(clusterJob: ClusterJob, launchResult: ClusterJob.LaunchResult): String?

	suspend fun cancel(clusterJobs: List<ClusterJob>)

	suspend fun jobResult(clusterJob: ClusterJob, arrayIndex: Int?): ClusterJob.Result

	/**
	 * Whether the cluster still knows this launched job (queued or running).
	 * Returns null if this backend cannot tell; false if the job is gone.
	 */
	suspend fun isKnownToCluster(clusterJob: ClusterJob, launchResult: ClusterJob.LaunchResult): Boolean? =
		null


	companion object {

		val instance: Cluster =
			Config.instance.let { config ->
				// prefer the slurm cluster if available
				if (config.slurm != null) {
					SBatch(config.slurm)
				} else {
					// otherwise, fall back to the pseudo-cluster
					PseudoCluster(config.standalone ?: Config.Standalone())
				}
			}

		private val containerizeScript = InstanceFile(ClusterJob.batchDir.resolve("containerize.sh"))

		private const val RECONCILE_INTERVAL_MS = 60_000L
		private const val RECONCILE_GRACE_MS = 120_000L

		fun startReconcileLoop() {
			Backend.instance.scope.launch {
				delay(RECONCILE_INTERVAL_MS)
				while (true) {
					try {
						reconcileLostClusterJobs()
					} catch (t: Throwable) {
						Backend.log.error("Cluster job reconcile failed", t.cleanupStackTrace())
					}
					delay(RECONCILE_INTERVAL_MS)
				}
			}
		}

		/**
		 * Completes jobs that the cluster no longer knows about, but whose webrpc end signal never arrived.
		 */
		internal suspend fun reconcileLostClusterJobs() {
			val nowMs = Instant.now().toEpochMilli()
			val docs = Database.instance.cluster.log.findParentsWithoutResult()
			for (doc in docs) {
				val clusterJobId = doc.getString("_id") ?: continue
				val job = ClusterJob.get(clusterJobId) ?: continue
				val log = ClusterJob.Log.fromDoc(doc)
				if (log.isTerminal()) {
					continue
				}
				val lastTs = log.history.maxOfOrNull { it.timestamp } ?: continue
				if (nowMs - lastTs < RECONCILE_GRACE_MS) {
					continue
				}
				val launchResult = log.launchResult
				if (launchResult?.jobId == null) {
					continue
				}
				val known = try {
					instance.isKnownToCluster(job, launchResult)
				} catch (t: Throwable) {
					Backend.log.warn("Failed to query cluster for job $clusterJobId", t.cleanupStackTrace())
					continue
				}
				if (known != false) {
					continue
				}
				Backend.log.warn(
					"Cluster no longer knows job {} ({}); synthesizing end after missed webrpc",
					clusterJobId, job.webName
				)
				synthesizeLostEnd(job)
			}
		}

		private suspend fun synthesizeLostEnd(job: ClusterJob) {
			val id = job.idOrThrow
			val arraySize = job.commands.arraySize
			if (arraySize != null) {
				for (i in 1..arraySize) {
					ended(id, i, 1)
				}
			}
			if (job.getLog()?.isTerminal() != true) {
				ended(id, null, 1)
			}
		}

		suspend fun waitingReason(clusterJob: ClusterJob): String {

			// see if the job is still waiting
			val log = clusterJob.getLog()
				?: return "Unknown reason, no job log was found"
			return when (log.status()) {

				null, ClusterJob.Status.Submitted -> "Job is waiting to submit to the cluster"

				ClusterJob.Status.Launched -> {

					// ask the cluster about the job status
					val launchResult = log.launchResult
						?: return "Unknown reason: the job has been sent to the cluster, but the job's cluster id was lost"
					return instance.waitingReason(clusterJob, launchResult)
						?: "Unknown reason: the job has been sent to the cluster, but the cluster is not aware of this job"
				}

				ClusterJob.Status.Started -> "Job is no longer waiting, it has started"
				ClusterJob.Status.Ended -> "Job is no longer waiting, it has ended"
				ClusterJob.Status.Canceling -> "Job is no longer waiting, it has been canceled"
				ClusterJob.Status.Abandoned -> "Job is no longer waiting, it has been abandoned"
			}
		}

		suspend fun submit(clusterJob: ClusterJob): String? {
			try {
				return submitFragile(clusterJob)
			} catch (t: Throwable) {

				try {
					recoverFailedSubmit(clusterJob, t)
				} catch (t2: Throwable) {
					Backend.log.error("Failed cluster job submission recovery failed too!", t2.cleanupStackTrace())
				}

				// bubble up the original error so callers know about the failure too
				throw t
			}
		}

		private suspend fun recoverFailedSubmit(clusterJob: ClusterJob, t: Throwable) {

			// we don't know quite where the job submission failed, so just try to recover as best we can

			val clusterJobId = clusterJob.id
				?: return

			// we'll never get any future events about this job, so end it now
			Database.instance.cluster.log.update(clusterJobId, null,
				push("history", ClusterJob.HistoryEntry(ClusterJob.Status.Ended).toDBList()),

				// also record error information, wherever we can get it
				when (t) {

					is ClusterJob.LaunchFailedException ->
						set("sbatch", ClusterJob.LaunchResult(
							null,
							t.console.joinToString("\n"),
							t.command
						).toDoc())

					is ClusterJob.ValidationFailedException ->
						set("submitFailure", t.message ?: "(unknown validation reason)")

					else ->
						set("submitFailure", "Internal Error")
				}
			)

			// a log panel can already be open on this job, since it was submitted before this failed, so
			// end the stream it is watching rather than leaving it live forever
			StreamLog.endAll(clusterJobId, ClusterJob.Result(
				type = ClusterJobResultType.Failure,
				out = null,
			))

			// send events to listeners
			ClusterJob.notifyListeners { listener ->
				listener.onEnd(clusterJob.ownerId, clusterJobId, ClusterJobResultType.Failure)
			}
			clusterJob.commands.arraySize?.let { arraySize ->
				// none of the array jobs will actually start (or end), but send the numbers to the client anyway
				// so the UI does something intelligent instead of showing N unlaunched array jobs
				ClusterJob.notifyListeners { listener ->
					listener.onStartArray(clusterJob.ownerId, clusterJobId, 0, arraySize)
					listener.onEndArray(clusterJob.ownerId, clusterJobId, 0, arraySize, 0, arraySize)
				}
			}
		}

		private suspend fun submitFragile(clusterJob: ClusterJob): String? {

			// nextpyp maintenance writes this file. The service account cannot, and the
			// directory is already visible inside the container.
			val maintenance = Config.instance.web.sharedExecDir.resolve("maintenance")
			if (java.nio.file.Files.isRegularFile(maintenance)) {
				val detail = try {
					java.nio.file.Files.readString(maintenance).trim()
				} catch (t: Throwable) {
					""
				}
				throw ClusterJob.ValidationFailedException(
					"upgrade pending; new jobs are paused. Clear it with: nextpyp maintenance off" +
						if (detail.isEmpty()) "" else "\n$detail"
				)
			}

			if (Config.instance.pyp.mock == null) {
				val status = try {
					ContainerFetch.read(Config.instance.web.sharedExecDir.resolve("containers"))
				} catch (t: Throwable) {
					null
				}
				val exists = java.nio.file.Files.exists(Config.instance.pyp.container)
				val blocked = ContainerFetch.blockMessage(status, exists)
				if (blocked != null) {
					throw ClusterJob.ValidationFailedException(blocked)
				}
			}

			// create the cluster job id
			if (clusterJob.id != null) {
				throw IllegalStateException("job already submitted")
			}
			val clusterJobId = clusterJob.create()

			// DEBUG
			//println("Cluster.submit() ${job.name}($dbid), array=${job.commands.arraySize}")

			// make sure the owner listener is registered correctly
			if (clusterJob.ownerListener != null && ClusterJob.ownerListeners.find(clusterJob.ownerListener.id) == null) {
				throw IllegalArgumentException("""
					|Owner listener ${clusterJob.ownerListener.id} is not registered with ClusterJob.
					|Add it with ClusterJob.ownerListeners.add().
				""".trimMargin())
			}

			// init the log
			Database.instance.cluster.log.create(clusterJobId) {
				ClusterJob.Log.initDoc(this, ClusterJob.HistoryEntry(ClusterJob.Status.Submitted))
			}

			// send events to listeners
			ClusterJob.notifyListeners { listener ->
				listener.onSubmit(clusterJob)
			}

			// a newly submitted child job may unblock owner completion for its block
			val ownerId = clusterJob.ownerId
			val ownerListener = clusterJob.ownerListener
			if (ownerId != null && ownerListener != null) {
				notifyOwnerIfAllClusterJobsDone(ownerId, ownerListener)
			}

			// the job launcher checks arguments already,
			// but check them here too, so we can fail earlier
			// but wait until at least after the submission event went out, so failures here can be shown in the UI
			instance.validate(clusterJob)

			// apply the site's per-job CPU and GPU limits, if any
			applyResourceCap(clusterJob)

			// write the container launcher script, if needed
			containerizeScript.createIfNeeded {
				containerizeScript.path.writeString(Container.launchScript())
				containerizeScript.path.editPermissions {
					add(PosixFilePermission.OWNER_EXECUTE)
					add(PosixFilePermission.GROUP_READ)
					add(PosixFilePermission.GROUP_EXECUTE)
					add(PosixFilePermission.OTHERS_READ)
					add(PosixFilePermission.OTHERS_EXECUTE)
				}
			}

			// write the script files
			fun cmdWebrpc(vararg args: String): String =
				if (Config.instance.pyp.mock != null) {
					Container.MockPyp.cmdWebrpc(*args)
				} else {
					Container.Pyp.cmdWebrpc(*args)
				}
			val commands = clusterJob.commands.render(clusterJob, instance.commandsConfig)
			var script = instance.buildScript(clusterJob, """
				|# send info to the command via envvars
				|export NEXTPYP_WEBHOST="${Config.instance.web.webhost}"
				|export NEXTPYP_TOKEN="${JsonRpc.token}"
				|export NEXTPYP_WEBID="$clusterJobId"
				|export NEXTPYP_CONTAINERIZE="${containerizeScript.path}"
				|
				|# apptainer behaves differently when run from the home folder (like ignoring --no-home)
				|# so start in an explicitly-defined non-home folder
				|cd /tmp || exit 1
				|
				|# send cluster job events to the website
				|${cmdWebrpc("slurm_started")}
				|trap "${cmdWebrpc("slurm_ended", "--exit=\\$?").replace("\"", "\\\"")}" exit
				|
				|# run the commands
				|${commands.joinToString("\n")}
			""".trimMargin())
			// NOTE: Commands.render() adds a `cd | exit` command to protect against pyp mayhem, so it's redundant to do it here too
			//       however, we still need one to protect against apptainer mayhem with the home folder
			val scriptPath = clusterJob.batchPath()
			scriptPath.writeStringAs(clusterJob.osUsername, script)
			scriptPath.editPermissionsAs(clusterJob.osUsername) {
				add(PosixFilePermission.OWNER_EXECUTE)
			}

			// now that we've written the script to the filesystem, redact any sensitive information before archiving it
			val secrets = listOf(
				// like security tokens
				Regex("NEXTPYP_TOKEN\\s*=\\s*\"?(\\S*)\"?") to "NEXTPYP_TOKEN=(redacted)"
			)
			script = script.lines()
				.joinToString("\n") { line ->

					@Suppress("NAME_SHADOWING")
					var line = line

					// scrub out any secrets
					for ((secret, replacement) in secrets) {
						line = secret.replace(line, replacement)
					}

					line
				}

			// archive the launch script
			Database.instance.cluster.log.update(clusterJobId, null,
				set("launchScript", script)
			)

			// try to launch the job on the cluster
			val launchResult = instance.launch(clusterJob, scriptPath)
				?: run {
					// job was canceled during the launch process:

					// clean up files we just created, since the job finish handler will never run
					scriptPath.deleteAs(clusterJob.osUsername)
					for (file in clusterJob.commands.filesToDelete(clusterJob)) {
						file.deleteAs(clusterJob.osUsername)
					}

					return null
				}

			// launch succeeded, update the database with the launch result
			Database.instance.cluster.log.update(clusterJobId, null,
				push("history", ClusterJob.HistoryEntry(ClusterJob.Status.Launched).toDBList()),
				set("sbatch", launchResult.toDoc())
			)

			return clusterJobId
		}

		/**
		 * Refuses a job one of whose elements alone breaks a site limit,
		 * and limits how many elements of an array run at once so they stay within the limits together.
		 */
		private fun applyResourceCap(clusterJob: ClusterJob) {

			val cap = ResourceCap.from(Config.instance.web)
				?: return
			if (clusterJob.ownerIsAdmin()) {
				return
			}

			val request = try {
				ResourceRequest.parse(clusterJob.argsParsed)
			} catch (t: IllegalArgumentException) {
				throw ClusterJob.ValidationFailedException(t)
			}

			val problems = cap.problems(request)
			if (problems.isNotEmpty()) {
				throw ClusterJob.ValidationFailedException(problems.joinToString("\n"))
			}

			clusterJob.commands.arraySize?.let { arraySize ->
				clusterJob.arrayThrottle = cap.throttle(request, arraySize, clusterJob.commands.bundleSize)
			}
		}

		/** Users with the Admin permission are not held to the site's resource limits. */
		private fun ClusterJob.ownerIsAdmin(): Boolean {

			// without logins, everyone is the administrator
			if (!Config.instance.web.auth.hasUsers) {
				return true
			}

			val userId = when (val owner = findOwner()) {
				is ClusterJobOwner.Job -> owner.job.userId
				is ClusterJobOwner.Session -> owner.session.userId
				is ClusterJobOwner.SessionExport -> runCatching { Session.fromId(owner.export.sessionId) }.getOrNull()?.userId
				is ClusterJobOwner.Transfer -> owner.transfer.userId
				null -> null
			} ?: return false

			return Database.instance.users.getUser(userId)?.isAdmin == true
		}

		suspend fun started(clusterJobId: String, arrayId: Int?) {

			// get the job, if any
			val job = ClusterJob.get(clusterJobId) ?: return

			val existing = job.getLog()?.status()
			if (existing in listOf(
					ClusterJob.Status.Canceling,
					ClusterJob.Status.Ended,
					ClusterJob.Status.Abandoned
				)
			) {
				Backend.log.warn(
					"Ignoring slurm_started for cluster job {} (array {}) in status {}",
					clusterJobId, arrayId, existing
				)
				return
			}

			// DEBUG
			//println("SBatch.started() ${job.name}($dbid), $arrayId")

			// record the job start
			job.pushHistory(ClusterJob.Status.Started, arrayId)

			// update array progress, if needed
			if (arrayId != null) {
				Database.instance.cluster.log.update(clusterJobId, null,
					Updates.inc("arrayProgress.started", 1)
				)
			}

			// is this the first start for this job?
			val log = job.getLogOrThrow()
			val arrayProgress = log.arrayProgress
			if (arrayProgress == null || arrayProgress.numStarted == 1) {

				if (arrayProgress != null) {
					// update the base job too
					job.pushHistory(ClusterJob.Status.Started)
				}

				// yup, send events to listeners
				ClusterJob.notifyListeners { listener ->
					listener.onStart(job.ownerId, clusterJobId)
				}
			}

			// send array events to listeners if needed
			if (arrayProgress != null) {
				ClusterJob.notifyListeners { listener ->
					listener.onStartArray(job.ownerId, clusterJobId, arrayId.arrayIdOrThrow(), arrayProgress.numStarted)
				}
			}
		}

		suspend fun ended(clusterJobId: String, arrayId: Int?, exitCode: Int?) {

			// get the job, if any
			val clusterJob = ClusterJob.get(clusterJobId) ?: return

			if (clusterJob.getLog(arrayId)?.isTerminal() == true) {
				return
			}

			// DEBUG
			//println("Cluster.ended() ${clusterJob.webName}(${clusterJob.id}), $arrayId, exitCode=$exitCode")

			// read the job output and cleanup
			// NOTE: this involves potentially slow operations (like SSH)
			//       so do it before updating the database state
			val result = instance.jobResult(clusterJob, arrayId)
				// then apply any failure signals to the cluster job result
				.applyOutputSignals()
				.applyFailures(clusterJob, arrayId)
				// a job that ends after Stop was canceled, whatever its exit code (a SIGTERM exits nonzero),
				// unless its output or a failure report already said it failed
				.applyCancelRequest(clusterJob.stopRequested(arrayId))
				.applyExitCode(exitCode)

			// save the result to the database
			Database.instance.cluster.log.update(clusterJobId, arrayId,
				set("result", result.toDoc())
			)

			// record the job end, after the result rather than before it: readers take a terminal history
			// as the job's last word, so a client connecting between the two would otherwise see a job
			// that ended with no result and report the failure that usually means
			clusterJob.pushHistory(ClusterJob.Status.Ended, arrayId)

			// tell anyone watching this element's stream that it is over
			// only for array elements: a non-array job's stream ends through the jobAllEnded branch
			// below, which is the same moment and the same result
			if (arrayId != null) {
				StreamLog.end(clusterJobId, arrayId, result)
			}

			// update array progress, if needed
			if (arrayId != null) {
				val updates = mutableListOf(
					Updates.inc("arrayProgress.ended", 1)
				)
				when (result.type) {
					ClusterJobResultType.Success -> Unit
					ClusterJobResultType.Failure -> updates.add(Updates.inc("arrayProgress.failed", 1))
					ClusterJobResultType.Canceled -> updates.add(Updates.inc("arrayProgress.canceled", 1))
				}
				Database.instance.cluster.log.update(clusterJobId, null, updates)
			}

			// is the job all ended?
			val log = clusterJob.getLogOrThrow()
			val progress = log.arrayProgress
			@Suppress("SimplifyBooleanWithConstants")
			val jobAllEnded = false

				// if not an array job
				|| progress == null

				// if all array elements ended
				|| progress.numEnded == clusterJob.commands.arraySize

				// if the job was canceled and all started array elements ended
				|| (log.wasCanceled() && progress.numStarted == progress.numEnded)

			// DEBUG
			//println("\tall ended? jobAllEnded")

			// send array events to listeners, if needed
			if (progress != null) {
				ClusterJob.notifyListeners { listener ->
					listener.onEndArray(clusterJob.ownerId, clusterJobId, arrayId.arrayIdOrThrow(), progress.numEnded, progress.numCanceled, progress.numFailed)
				}
			}

			// if all array jobs ended, update the base job too
			if (arrayId != null && jobAllEnded && log.status() != ClusterJob.Status.Ended) {

				// DEBUG
				//println("\tend main job")

				clusterJob.pushHistory(ClusterJob.Status.Ended)
			}

			if (jobAllEnded) {

				clusterJob.aggregateStreamLogResult()?.let { streamResult ->
					StreamLog.end(clusterJobId, null, streamResult)
				}

				// send events to listeners
				// an array job ends as the worst of its elements, not as the element that happened to end last
				val endType =
					if (progress != null) {
						when {
							progress.numFailed > 0 -> ClusterJobResultType.Failure
							progress.numCanceled > 0 || log.wasCanceled() -> ClusterJobResultType.Canceled
							else -> ClusterJobResultType.Success
						}
					} else {
						result.type
					}
				ClusterJob.notifyListeners { listener ->
					listener.onEnd(clusterJob.ownerId, clusterJobId, endType)
				}

				// cleanup remote files, eventually
				slowIOs {
					clusterJob.batchPath().deleteAs(clusterJob.osUsername)
					for (file in clusterJob.commands.filesToDelete(clusterJob)) {
						file.deleteAs(clusterJob.osUsername)
					}
					// The shell command deletes the previous container only when no job still holds it.
					PreviousContainerPrune.afterJobEnded(clusterJobId)
				}

				// does this have an owner that's listening?
				if (clusterJob.ownerId != null && clusterJob.ownerListener != null) {
					notifyOwnerIfAllClusterJobsDone(clusterJob.ownerId, clusterJob.ownerListener)
				}
			}
		}

		private val ownerNotifyRecheckPending = ConcurrentHashMap.newKeySet<String>()

		private fun isTerminalClusterJob(log: ClusterJob.Log?): Boolean =
			log?.isTerminal() == true

		private fun launchJobsEndedWithFailure(jobs: List<ClusterJob>, logs: Map<ClusterJob, ClusterJob.Log?>): Boolean =
			jobs.filter { it.type == "launch" }.all { job ->
				val log = logs[job]
				log?.wasCanceled() == true
					|| log?.result?.type == ClusterJobResultType.Failure
					|| log?.result?.type == ClusterJobResultType.Canceled
			}

		/**
		 * The ending of one cluster job: for an array job, the worst ending of its elements.
		 * An element with no result failed, unless the job was stopped before it could run.
		 */
		private fun clusterJobResultType(job: ClusterJob, log: ClusterJob.Log): ClusterJobResultType {
			val arraySize = job.commands.arraySize
				?: return log.result?.type ?: log.resultTypeFromHistory()
			return worstResultType((1 .. arraySize).map { i ->
				val elementLog = job.getLog(i)
				elementLog?.result?.type
					?: if (log.wasCanceled() || elementLog?.wasCanceled() == true) {
						ClusterJobResultType.Canceled
					} else {
						ClusterJobResultType.Failure
					}
			}) ?: log.resultTypeFromHistory()
		}

		/** The ending of an owner (a block run, say) from all its ended cluster jobs, see [rollUpAttempts]. */
		private fun ownerResultType(jobs: List<ClusterJob>, logs: Map<ClusterJob, ClusterJob.Log?>): ClusterJobResultType =
			rollUpAttempts(
				jobs.mapNotNull { job ->
					logs[job]
						?.takeIf { isTerminalClusterJob(it) }
						?.let { log ->
							ClusterJobAttempt(
								// pyp names a retry like the attempt it replaces ("pyp_<jobtype>", "Split"/"Merge")
								kind = "${job.clusterName}|${job.webName}|${job.commands.isArray}",
								submittedAt = log.submittedTimestamp() ?: Instant.EPOCH.toEpochMilli(),
								resultType = clusterJobResultType(job, log)
							)
						}
				}
			) ?: ClusterJobResultType.Failure

		/**
		 * Notifies [ownerListener] when every cluster job for [ownerId] has reached a terminal state.
		 *
		 * Uses "no active jobs remain" rather than counting ended jobs, so jobs with missing logs or
		 * leftover duplicate submissions cannot block completion forever.
		 *
		 * When only a successful launch job has finished and no child jobs exist yet, waits once
		 * (5s) before notifying so split/merge jobs submitted via webrpc can register.
		 */
		suspend fun notifyOwnerIfAllClusterJobsDone(
			ownerId: String,
			ownerListener: ClusterJob.OwnerListener,
			allowLaunchOnlyDefer: Boolean = true
		) {
			val jobs = ClusterJob.getByOwner(ownerId)
			if (jobs.isEmpty()) {
				return
			}

			val logs = jobs.associateWith { it.getLog() }

			if (jobs.any { job -> !isTerminalClusterJob(logs[job]) }) {
				return
			}

			val nonLaunchJobs = jobs.filter { it.type != "launch" }
			if (nonLaunchJobs.isEmpty() && allowLaunchOnlyDefer) {
				if (!launchJobsEndedWithFailure(jobs, logs)) {
					scheduleOneTimeOwnerRecheck(ownerId, ownerListener)
					return
				}
			}

			ownerNotifyRecheckPending.remove(ownerId)
			ownerListener.ended(ownerId, ownerResultType(jobs, logs))
		}

		private fun scheduleOneTimeOwnerRecheck(ownerId: String, ownerListener: ClusterJob.OwnerListener) {
			if (!ownerNotifyRecheckPending.add(ownerId)) {
				return
			}
			Backend.instance.scope.launch {
				delay(5_000)
				ownerNotifyRecheckPending.remove(ownerId)
				notifyOwnerIfAllClusterJobsDone(ownerId, ownerListener, allowLaunchOnlyDefer = false)
			}
		}

		suspend fun cancelAll(ownerId: String): CancelResult {

			// DEBUG
			//println("Cluster.cancel() $ownerId")

			val clusterJobs = ClusterJob.getByOwner(ownerId)
				.takeIf { it.isNotEmpty() }
				?: return CancelResult.UnknownJob

			val waitOnCluster = cancelJobs(ownerId, clusterJobs)

			return if (waitOnCluster) {
				CancelResult.CancelRequested
			} else {

				// no job ended signals will show up later, so tell the owner listener we've ended now, if needed
				// Look up by the listener id stored on the jobs (`job`, `spr-session`, …), not by ownerId
				// (a session/job id), which never matches OwnerListener.id.
				clusterJobs
					.firstNotNullOfOrNull { it.ownerListener }
					?.ended(ownerId, ClusterJobResultType.Canceled)

				CancelResult.AllCanceled
			}
		}

		/**
		 * Cancels one cluster job and leaves the other jobs of its owner running,
		 * so the owner listener is not told the owner has ended.
		 */
		suspend fun cancelOne(clusterJob: ClusterJob): CancelResult {
			val ownerId = clusterJob.ownerId
			return if (cancelJobs(ownerId, listOf(clusterJob))) {
				CancelResult.CancelRequested
			} else {
				CancelResult.AllCanceled
			}
		}

		/** Returns true when the cluster will send end signals for some of the jobs later. */
		private suspend fun cancelJobs(ownerId: String?, clusterJobs: List<ClusterJob>): Boolean {

			val jobsToCancel = ArrayList<ClusterJob>()
			var waitOnCluster = false

			for (clusterJob in clusterJobs) {

				val clusterJobId = clusterJob.id ?: continue
				var updateClusterJobStatus: ClusterJob.Status? = null

				val log = clusterJob.getLog()
				when (log?.status()) {

					null, ClusterJob.Status.Submitted -> {

						// tell the job it got canceled
						clusterJob.pushHistory(ClusterJob.Status.Canceling)

						// the cluster doesn't know about this job yet, so end it now
						updateClusterJobStatus = ClusterJob.Status.Ended
					}

					ClusterJob.Status.Launched -> {

						// tell the job it got canceled
						clusterJob.pushHistory(ClusterJob.Status.Canceling)

						jobsToCancel.add(clusterJob)

						// the cluster knows about this job, but we haven't gotten a start signal yet
						// so we won't get an ended signal when we cancel it either
						// so end it now
						updateClusterJobStatus = ClusterJob.Status.Ended
					}

					ClusterJob.Status.Started -> {

						// tell the job it got canceled
						clusterJob.pushHistory(ClusterJob.Status.Canceling)

						jobsToCancel.add(clusterJob)

						// the cluster knows about this job and it was started,
						// which means we'll get an end signal when the cluster cancels it
						waitOnCluster = true
					}

					ClusterJob.Status.Canceling -> {

						// we already tried to cancel the job once, and haven't heard that it ended,
						// so ask the cluster again, in case the first request never got there:
						// otherwise the job could keep running with nothing tracking it anymore
						jobsToCancel.add(clusterJob)

						// then abandon the job entirely, rather than wait on the cluster a second time
						updateClusterJobStatus = ClusterJob.Status.Abandoned
					}

					ClusterJob.Status.Abandoned, ClusterJob.Status.Ended -> {
						// nothing to do
					}
				}

				if (updateClusterJobStatus != null) {
					clusterJob.pushHistory(updateClusterJobStatus)

					// the cluster will send no end signal for this one, so end the stream a log panel
					// may be watching rather than leaving it live forever
					StreamLog.endAll(clusterJobId, ClusterJob.Result(
						type = ClusterJobResultType.Canceled,
						out = null,
					))

					ClusterJob.notifyListeners { listener ->
						listener.onEnd(ownerId, clusterJobId, ClusterJobResultType.Canceled)
					}
				}
			}

			if (jobsToCancel.isNotEmpty()) {
				instance.cancel(jobsToCancel)
			}

			return waitOnCluster
		}

		fun deleteAll(ownerId: String) {
			for (clusterJob in ClusterJob.getByOwner(ownerId)) {
				clusterJob.delete()
			}
		}

		fun deleteAll(ownerIds: List<String>) {
			for (ownerId in ownerIds) {
				deleteAll(ownerId)
			}
		}
	}

	enum class CancelResult {
		UnknownJob,
		CancelRequested,
		AllCanceled
	}
}

fun Int?.arrayIdOrThrow(): Int =
	this ?: throw NoSuchElementException("Array job has no array id")
