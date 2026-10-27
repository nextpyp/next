package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.User
import edu.duke.bartesaghi.micromon.auth.allowedPathOrThrow
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.sanitizeExceptions
import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.transfers.ProjectTransfer
import io.ktor.application.ApplicationCall
import io.kvision.remote.ServiceException


actual class ProjectTransfersService : IProjectTransfersService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	private fun ApplicationCall.user(): User = authOrThrow().also { it.notDemoOrThrow() }

	override suspend fun previewExport(userId: String, projectId: String, jobIds: List<String>): ProjectExportPreview = sanitizeExceptions {
		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Read, userId, projectId)
		ProjectTransfer.previewExport(userId, projectId, jobIds)
	}

	override suspend fun startExport(request: ProjectExportRequest): ProjectTransferData = sanitizeExceptions {
		val user = call.user()
		user.authProjectOrThrow(ProjectPermission.Write, request.userId, request.projectId)
		request.destDir.allowedPathOrThrow(user)
		if (request.name.isBlank()) {
			throw ServiceException("Choose a name for the bundle.")
		}
		try {
			ProjectTransfer.startExport(request).toData()
		} catch (t: ServiceException) {
			throw t
		} catch (t: Throwable) {
			throw ServiceException(t.message?.takeIf { it.isNotBlank() } ?: "Export failed")
		}
	}

	override suspend fun previewImport(path: String): ProjectImportPreview = sanitizeExceptions {
		val user = call.authOrThrow()
		val resolved = path.allowedPathOrThrow(user)
		ProjectTransfer.previewImport(resolved.toString(), user.osUsername)
	}

	override suspend fun startImport(request: ProjectImportRequest): ProjectImportResult = sanitizeExceptions {
		val user = call.user()
		request.sourcePath.allowedPathOrThrow(user)
		if (!request.targetProjectId.isNullOrBlank()) {
			user.authProjectOrThrow(ProjectPermission.Write, request.targetUserId ?: user.id, request.targetProjectId)
		}
		try {
			ProjectTransfer.startImport(user, request)
		} catch (t: ServiceException) {
			throw t
		} catch (t: Throwable) {
			throw ServiceException(t.message?.takeIf { it.isNotBlank() } ?: "Import failed")
		}
	}

	override suspend fun startClone(request: ProjectCloneRequest): ProjectCloneResult = sanitizeExceptions {
		val user = call.user()
		user.authProjectOrThrow(ProjectPermission.Write, request.userId, request.projectId)
		if (request.jobIds.isEmpty()) {
			throw ServiceException("Select at least one block.")
		}
		ProjectTransfer.startClone(request)
	}

	override suspend fun list(userId: String, projectId: String): List<ProjectTransferData> = sanitizeExceptions {
		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Read, userId, projectId)
		ProjectTransfer.listForProject(userId, projectId).map { it.toData() }
	}

	override suspend fun clusterJobId(transferId: String): String = sanitizeExceptions {
		val user = call.authOrThrow()
		val transfer = ProjectTransfer.get(transferId) ?: throw ServiceException("Transfer not found")
		user.authProjectOrThrow(ProjectPermission.Read, transfer.userId, transfer.projectId)
		transfer.clusterJobId
			?: ClusterJob.getByOwner(transfer.ownerId).firstOrNull()?.id
			?: ""
	}

	override suspend fun cancel(transferId: String): ProjectTransferData = sanitizeExceptions {
		val user = call.user()
		val transfer = ProjectTransfer.get(transferId) ?: throw ServiceException("Transfer not found")
		user.authProjectOrThrow(ProjectPermission.Write, transfer.userId, transfer.projectId)
		ProjectTransfer.cancel(transferId)
	}
}
