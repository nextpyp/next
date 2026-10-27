package edu.duke.bartesaghi.micromon.cluster

import edu.duke.bartesaghi.micromon.AuthException
import edu.duke.bartesaghi.micromon.AuthExceptionWithInternal
import edu.duke.bartesaghi.micromon.User
import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.jobs.JobOwner
import edu.duke.bartesaghi.micromon.mongo.authJobOrThrow
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.mongo.permissions as projectPermissions
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.services.ProjectPermission
import edu.duke.bartesaghi.micromon.services.SessionPermission
import edu.duke.bartesaghi.micromon.sessions.Session
import edu.duke.bartesaghi.micromon.sessions.SessionExport
import edu.duke.bartesaghi.micromon.sessions.authSessionOrThrow
import edu.duke.bartesaghi.micromon.sessions.permissions as sessionPermissions
import io.kvision.remote.ServiceException


sealed class ClusterJobOwner(
	val id: String
) {
	class Job(val job: edu.duke.bartesaghi.micromon.jobs.Job) : ClusterJobOwner(job.idOrThrow) {

		override fun toString(): String =
			"Job[${job.baseConfig.id},${job.id}]"
	}

	class Session(val session: edu.duke.bartesaghi.micromon.sessions.Session) : ClusterJobOwner(session.idOrThrow) {

		override fun toString(): String =
			"Session[${session.type.id},${session.id}]"
	}

	class SessionExport(val export: edu.duke.bartesaghi.micromon.sessions.SessionExport) : ClusterJobOwner(export.idOrThrow) {

		override fun toString(): String =
			"SessionExport[session=${export.sessionId},export=${export.id}]"
	}

	class Transfer(val transfer: edu.duke.bartesaghi.micromon.transfers.ProjectTransfer) : ClusterJobOwner(transfer.id) {

		override fun toString(): String =
			"ProjectTransfer[${transfer.kind},${transfer.id}]"
	}
}


fun ClusterJob.findOwner(): ClusterJobOwner? {

	val ownerId = ownerId ?: return null

	// Copy, import, and export jobs use "xfer:<transferId>". That string is not an
	// object id, and the session lookup below decodes its argument as one.
	if (ownerId.startsWith(edu.duke.bartesaghi.micromon.transfers.ProjectTransfer.OWNER_PREFIX)) {
		val transferId = ownerId.removePrefix(edu.duke.bartesaghi.micromon.transfers.ProjectTransfer.OWNER_PREFIX)
		return edu.duke.bartesaghi.micromon.transfers.ProjectTransfer.get(transferId)
			?.let { ClusterJobOwner.Transfer(it) }
	}

	// try jobs
	JobOwner.fromString(ownerId)?.let { jobOwner ->
		val job = Job.fromId(jobOwner.jobId)
			?: return null
		return ClusterJobOwner.Job(job)
	}

	// try sessions. A non-id owner used to throw out of toObjectId and the log
	// request became "Internal server error".
	runCatching { Session.fromId(ownerId) }.getOrNull()?.let { session ->
		return ClusterJobOwner.Session(session)
	}

	// try session exports
	runCatching { SessionExport.get(ownerId) }.getOrNull()?.let { export ->
		return ClusterJobOwner.SessionExport(export)
	}

	// owner was unrecognized
	return null
}


fun ClusterJob.findOwnerOrThrow(): ClusterJobOwner {

	if (ownerId == null) {
		throw NoSuchElementException("cluster job has no owner")
	}

	return findOwner()
		?: throw NoSuchElementException("cluster job owner was not recognized: $ownerId")
}


enum class ClusterJobPermission {

	Read,
	Write;


	fun toProject(): ProjectPermission =
		when (this) {
			Read -> ProjectPermission.Read
			Write -> ProjectPermission.Write
		}

	fun toSession(): SessionPermission =
		when (this) {
			Read -> SessionPermission.Read
			Write -> SessionPermission.Write
		}
}


fun User.authClusterJobOrThrow(permission: ClusterJobPermission, clusterJobId: String): ClusterJob =
	authClusterJobOrThrow(permission, clusterJobId) { ClusterJob.get(it) }

/**
 * Authorizes a job loaded without its command list.
 *
 * For reading one series log. The full launch document carries every swarm line, which this does not need.
 */
fun User.authLocatedClusterJobOrThrow(permission: ClusterJobPermission, clusterJobId: String): ClusterJob =
	authClusterJobOrThrow(permission, clusterJobId) { ClusterJob.locate(it) }

private fun User.authClusterJobOrThrow(
	permission: ClusterJobPermission,
	clusterJobId: String,
	load: (String) -> ClusterJob?,
): ClusterJob {

	val clusterJob = load(clusterJobId)
		?: throw ServiceException("cluster job not found")

	when (val owner = clusterJob.findOwner()) {

		null -> {
			throw AuthException("access to cluster job denied")
				.withInternal("$permission requested by user $id to cluster job $clusterJobId, but owner ${clusterJob.ownerId} was not found")
		}

		is ClusterJobOwner.Job -> authJobOrThrow(permission.toProject(), owner.job.idOrThrow)
		is ClusterJobOwner.Session -> authSessionOrThrow(owner.session.idOrThrow, permission.toSession())
		is ClusterJobOwner.SessionExport -> authSessionOrThrow(owner.export.sessionId, permission.toSession())
		is ClusterJobOwner.Transfer -> authProjectOrThrow(
			permission.toProject(),
			owner.transfer.userId,
			owner.transfer.projectId
		)
	}

	return clusterJob
}

fun User.canReadClusterJob(clusterJob: ClusterJob): Boolean {
	return try {
		when (val owner = clusterJob.findOwner()) {
			null -> false
			is ClusterJobOwner.Job -> {
				val project = Project[owner.job.userId, owner.job.projectId]
					?: return false
				ProjectPermission.Read in projectPermissions(project)
			}
			is ClusterJobOwner.Session ->
				SessionPermission.Read in sessionPermissions(owner.session)
			is ClusterJobOwner.SessionExport -> {
				val session = Session.fromId(owner.export.sessionId)
					?: return false
				SessionPermission.Read in sessionPermissions(session)
			}
			is ClusterJobOwner.Transfer -> {
				val project = Project[owner.transfer.userId, owner.transfer.projectId]
					?: return false
				ProjectPermission.Read in projectPermissions(project)
			}
		}
	} catch (_: AuthException) {
		false
	} catch (_: AuthExceptionWithInternal) {
		false
	} catch (_: ServiceException) {
		false
	} catch (_: NoSuchElementException) {
		false
	} catch (_: Throwable) {
		false
	}
}
