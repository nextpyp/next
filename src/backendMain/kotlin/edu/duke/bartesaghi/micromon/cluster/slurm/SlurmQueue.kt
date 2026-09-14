package edu.duke.bartesaghi.micromon.cluster.slurm

import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.User
import edu.duke.bartesaghi.micromon.auth.lookupName
import edu.duke.bartesaghi.micromon.cleanupStackTrace
import edu.duke.bartesaghi.micromon.cluster.Cluster
import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.jobs.JobOwner
import com.mongodb.client.model.Projections
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.permissions as projectPermissions
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.services.ClusterJobData
import edu.duke.bartesaghi.micromon.services.ProjectPermission
import edu.duke.bartesaghi.micromon.services.SessionPermission
import edu.duke.bartesaghi.micromon.services.SlurmQueueRow
import edu.duke.bartesaghi.micromon.sessions.Session
import edu.duke.bartesaghi.micromon.sessions.SessionExport
import edu.duke.bartesaghi.micromon.sessions.permissions as sessionPermissions
import org.bson.Document


/**
 * Lists the nextPYP cluster jobs that Slurm currently has queued or running: candidates come from
 * the Mongo logs with no result yet, and `squeue` decides which of those are really still there.
 */
object SlurmQueue {

	/**
	 * [user] null means an admin listing of every queued nextPYP cluster job.
	 * Otherwise only jobs that user can already open (same as cluster job logs).
	 *
	 * A log stays unfinished until something records an ending, and nothing reconciles the logs
	 * against Slurm: a job whose end signal never arrived - a server restart mid-run, an scancel
	 * from outside nextPYP - keeps its non-terminal status for good. Listing only what `squeue`
	 * answers for keeps years of those records out of a table that reports what the cluster is
	 * doing right now. They remain in Mongo, and in the project and session views that show them.
	 */
	suspend fun list(user: User?): List<SlurmQueueRow> {
		return try {
			val unfinished = unfinishedJobs()
			val enriched = attachOwners(unfinished)
			val readable = if (user == null) {
				enriched
			} else {
				filterReadable(enriched) { user.canRead(it.owner) }
			}
			val live = liveJobs(readable.mapNotNull { it.pending.slurmId })
			pairWithListed(readable, { it.pending.slurmId }, live).mapNotNull { (item, listed) ->
				try {
					toRow(item, listed)
				} catch (t: Throwable) {
					Backend.log.warn(
						"Skipping cluster job {} in queue listing",
						item.pending.clusterJobId,
						t.cleanupStackTrace()
					)
					null
				}
			}
		} catch (t: Throwable) {
			Backend.log.error("Failed to list Slurm queue", t.cleanupStackTrace())
			emptyList()
		}
	}

	internal fun <T> filterReadable(items: List<T>, canRead: (T) -> Boolean): List<T> =
		items.filter(canRead)

	/** Pairs candidates with their `squeue` row, dropping the ones Slurm has no record of. */
	internal fun <T> pairWithListed(
		items: List<T>,
		slurmIdOf: (T) -> Long?,
		listed: Map<Long,SQueue.ListedJob>
	): List<Pair<T,SQueue.ListedJob>> =
		items.mapNotNull { item ->
			val slurmId = slurmIdOf(item)
				?: return@mapNotNull null
			val job = listed[slurmId]
				?: return@mapNotNull null
			item to job
		}

	private data class Pending(
		val clusterJobId: String,
		val slurmId: Long?,
		val webName: String?,
		val clusterName: String?,
		val osUsername: String?,
		val ownerId: String?,
		val arraySize: Int,
		val log: ClusterJob.Log
	)

	private data class Enriched(
		val pending: Pending,
		val owner: QueueOwner?
	)

	private sealed class QueueOwner {
		class Job(
			val jobId: String,
			val jobName: String,
			val userId: String,
			val projectId: String,
			val project: Project?
		) : QueueOwner()
		class Session(val session: edu.duke.bartesaghi.micromon.sessions.Session) : QueueOwner()
		class SessionExport(
			val export: edu.duke.bartesaghi.micromon.sessions.SessionExport,
			val session: edu.duke.bartesaghi.micromon.sessions.Session?
		) : QueueOwner()
	}

	private fun unfinishedJobs(): List<Pending> {
		val logDocs = try {
			Database.instance.cluster.log.findParentsWithoutResult()
		} catch (t: Throwable) {
			Backend.log.error("Failed to query unfinished cluster logs", t.cleanupStackTrace())
			return emptyList()
		}
		val logs = ArrayList<Pair<String, ClusterJob.Log>>(logDocs.size)
		for (doc in logDocs) {
			val clusterJobId = logId(doc) ?: continue
			try {
				val log = ClusterJob.Log.fromDoc(doc)
				if (!log.isTerminal()) {
					logs.add(clusterJobId to log)
				}
			} catch (t: Throwable) {
				Backend.log.warn(
					"Skipping unfinished cluster log {} in queue listing",
					clusterJobId,
					t.cleanupStackTrace()
				)
			}
		}
		if (logs.isEmpty()) {
			return emptyList()
		}
		val launches = try {
			Database.instance.cluster.launches.getMany(
				logs.map { it.first },
				Projections.include("_id", "name", "clusterName", "osUsername", "owner", "commands.arraySize")
			)
		} catch (t: Throwable) {
			Backend.log.error("Failed to load cluster launches for queue listing", t.cleanupStackTrace())
			emptyMap()
		}
		return logs.mapNotNull { (clusterJobId, log) ->
			val launch = launches[clusterJobId] ?: return@mapNotNull null
			try {
				Pending(
					clusterJobId = clusterJobId,
					slurmId = log.launchResult?.jobId,
					webName = launch.getString("name"),
					clusterName = launch.getString("clusterName"),
					osUsername = launch.getString("osUsername"),
					ownerId = launch.getString("owner"),
					arraySize = arraySizeOf(launch["commands"]),
					log = log
				)
			} catch (t: Throwable) {
				Backend.log.warn(
					"Skipping cluster job {} in queue listing",
					clusterJobId,
					t.cleanupStackTrace()
				)
				null
			}
		}
	}

	private fun arraySizeOf(commands: Any?): Int {
		val doc = commands as? Document ?: return 1
		return doc.getInteger("arraySize") ?: 1
	}

	private fun logId(doc: Document): String? =
		when (val id = doc["_id"]) {
			is String -> id
			null -> null
			else -> id.toString()
		}

	private fun attachOwners(unfinished: List<Pending>): List<Enriched> {
		val jobIds = LinkedHashSet<String>()
		for (pending in unfinished) {
			val ownerId = pending.ownerId ?: continue
			JobOwner.fromString(ownerId)?.let { jobIds.add(it.jobId) }
		}
		val jobs = try {
			Database.instance.jobs.getMany(jobIds)
		} catch (t: Throwable) {
			Backend.log.warn("Failed to load jobs for queue listing", t.cleanupStackTrace())
			emptyMap()
		}
		val sessions = HashMap<String, Session?>()
		val exports = HashMap<String, SessionExport?>()
		fun sessionOf(id: String): Session? =
			sessions.getOrPut(id) {
				try {
					Session.fromId(id)
				} catch (_: Throwable) {
					null
				}
			}
		fun exportOf(id: String): SessionExport? =
			exports.getOrPut(id) {
				try {
					SessionExport.get(id)
				} catch (_: Throwable) {
					null
				}
			}
		val projects = HashMap<Pair<String, String>, Project?>()
		fun projectOf(userId: String, projectId: String): Project? =
			projects.getOrPut(userId to projectId) {
				try {
					Project[userId, projectId]
				} catch (_: Throwable) {
					null
				}
			}
		return unfinished.map { pending ->
			val owner = try {
				resolveOwner(pending.ownerId, jobs, ::sessionOf, ::exportOf, ::projectOf)
			} catch (t: Throwable) {
				Backend.log.warn(
					"Skipping owner for cluster job {} in queue listing",
					pending.clusterJobId,
					t.cleanupStackTrace()
				)
				null
			}
			Enriched(pending, owner)
		}
	}

	private fun resolveOwner(
		ownerId: String?,
		jobs: Map<String, Document>,
		sessionOf: (String) -> Session?,
		exportOf: (String) -> SessionExport?,
		projectOf: (String, String) -> Project?
	): QueueOwner? {
		if (ownerId == null) {
			return null
		}
		JobOwner.fromString(ownerId)?.let { jobOwner ->
			val doc = jobs[jobOwner.jobId] ?: return null
			val userId = doc.getString("userId") ?: return null
			val projectId = doc.getString("projectId") ?: return null
			return QueueOwner.Job(
				jobId = jobOwner.jobId,
				jobName = doc.getString("name") ?: "",
				userId = userId,
				projectId = projectId,
				project = projectOf(userId, projectId)
			)
		}
		sessionOf(ownerId)?.let { return QueueOwner.Session(it) }
		val export = exportOf(ownerId) ?: return null
		return QueueOwner.SessionExport(export, sessionOf(export.sessionId))
	}

	private fun User.canRead(owner: QueueOwner?): Boolean {
		return try {
			when (owner) {
				null -> false
				is QueueOwner.Job -> {
					val project = owner.project ?: return false
					ProjectPermission.Read in projectPermissions(project)
				}
				is QueueOwner.Session ->
					SessionPermission.Read in sessionPermissions(owner.session)
				is QueueOwner.SessionExport -> {
					val session = owner.session ?: return false
					SessionPermission.Read in sessionPermissions(session)
				}
			}
		} catch (_: Throwable) {
			false
		}
	}

	private suspend fun liveJobs(slurmIds: List<Long>): Map<Long, SQueue.ListedJob> {
		if (slurmIds.isEmpty()) {
			return emptyMap()
		}
		val sbatch = Cluster.instance as? SBatch
			?: return emptyMap()
		return try {
			sbatch.listQueue(slurmIds)
		} catch (t: Throwable) {
			Backend.log.warn("Failed to list Slurm queue", t.cleanupStackTrace())
			emptyMap()
		}
	}

	private fun toRow(item: Enriched, live: SQueue.ListedJob): SlurmQueueRow {
		val pending = item.pending
		val log = pending.log
		val arrayInfo = log.arrayProgress?.let { progress ->
			ClusterJobData.ArrayInfo(
				size = pending.arraySize,
				started = progress.numStarted,
				ended = progress.numEnded,
				canceled = progress.numCanceled,
				failed = progress.numFailed
			)
		}
		var projectOwnerId: String? = null
		var projectOwnerName: String? = null
		var projectId: String? = null
		var projectName: String? = null
		var jobId: String? = null
		var jobName: String? = null
		var sessionId: String? = null
		var sessionName: String? = null
		var sessionTypeId: String? = null

		when (val owner = item.owner) {
			is QueueOwner.Job -> {
				projectOwnerId = owner.userId
				projectOwnerName = User.lookupName(owner.userId)
				projectId = owner.projectId
				projectName = owner.project?.name
				jobId = owner.jobId
				jobName = owner.jobName
			}
			is QueueOwner.Session -> {
				sessionId = owner.session.idOrThrow
				sessionName = owner.session.newestArgs().name
				sessionTypeId = owner.session.type.id
				projectOwnerId = owner.session.userId
				projectOwnerName = User.lookupName(owner.session.userId)
			}
			is QueueOwner.SessionExport -> {
				val session = owner.session
				sessionId = owner.export.sessionId
				sessionName = session?.newestArgs()?.name?.let { "$it export" } ?: "Session export"
				sessionTypeId = session?.type?.id
				projectOwnerId = session?.userId
				projectOwnerName = session?.userId?.let { User.lookupName(it) }
			}
			null -> Unit
		}

		val reason = live.reason
		return SlurmQueueRow(
			clusterJobId = pending.clusterJobId,
			slurmId = pending.slurmId ?: live.slurmId,
			webName = pending.webName,
			clusterName = pending.clusterName,
			osUsername = pending.osUsername,
			slurmUser = live.user,
			state = live.state,
			partition = live.partition,
			reason = reason,
			reasonDescription = SQueue.reasonDescription(reason),
			nodes = live.nodes,
			timeUsed = live.timeUsed,
			timeLimit = live.timeLimit,
			runStatus = log.runStatus(),
			arrayInfo = arrayInfo,
			projectOwnerId = projectOwnerId,
			projectOwnerName = projectOwnerName,
			projectId = projectId,
			projectName = projectName,
			jobId = jobId,
			jobName = jobName,
			sessionId = sessionId,
			sessionName = sessionName,
			sessionTypeId = sessionTypeId
		)
	}
}
