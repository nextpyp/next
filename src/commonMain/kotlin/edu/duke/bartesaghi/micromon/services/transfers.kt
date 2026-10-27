package edu.duke.bartesaghi.micromon.services

import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


/**
 * Move a project, or a selection of its blocks, between nextPYP instances,
 * and clone blocks inside one instance.
 *
 * File copies run as a cluster job. These calls return as soon as the transfer
 * is recorded; progress arrives on the project websocket.
 */
@KVService
interface IProjectTransfersService {

	@KVBindingRoute("transfers/previewExport")
	suspend fun previewExport(userId: String, projectId: String, jobIds: List<String>): ProjectExportPreview

	@KVBindingRoute("transfers/export")
	suspend fun startExport(request: ProjectExportRequest): ProjectTransferData

	@KVBindingRoute("transfers/previewImport")
	suspend fun previewImport(path: String): ProjectImportPreview

	@KVBindingRoute("transfers/import")
	suspend fun startImport(request: ProjectImportRequest): ProjectImportResult

	@KVBindingRoute("transfers/clone")
	suspend fun startClone(request: ProjectCloneRequest): ProjectCloneResult

	@KVBindingRoute("transfers/list")
	suspend fun list(userId: String, projectId: String): List<ProjectTransferData>

	/** Stop the transfer, or report the status it already reached. A finished export is kept. */
	@KVBindingRoute("transfers/cancel")
	suspend fun cancel(transferId: String): ProjectTransferData

	/** Database id of the SLURM job copying files for this transfer, or blank if it has not been submitted. */
	@KVBindingRoute("transfers/clusterJob")
	suspend fun clusterJobId(transferId: String): String
}


@Serializable
enum class ProjectTransferKind {
	Export,
	Import,
	Clone
}


@Serializable
enum class ProjectTransferStatus {
	Preparing,
	Running,
	Finished,
	Failed,
	Canceled
}


@Serializable
enum class ProjectTransferMode {
	Full,
	Light
}


@Serializable
data class ProjectTransferProgress(
	val phase: String = "preparing",
	val bytesDone: Long = 0,
	val bytesTotal: Long = 0,
	val filesDone: Long = 0,
	val filesTotal: Long = 0,
	val docsDone: Long = 0,
	val docsTotal: Long = 0,
	val message: String? = null
) {
	fun percent(): Int {
		fun ratio(done: Long, total: Long): Int? =
			if (total > 0) ((100.0 * done.toDouble()) / total.toDouble()).toInt() else null
		return (ratio(bytesDone, bytesTotal) ?: ratio(filesDone, filesTotal) ?: ratio(docsDone, docsTotal) ?: 0)
			.coerceIn(0, 100)
	}
}


@Serializable
data class ProjectTransferData(
	val transferId: String,
	val kind: ProjectTransferKind,
	val userId: String,
	val projectId: String,
	val status: ProjectTransferStatus,
	val created: Long,
	val progress: ProjectTransferProgress,
	val jobIds: List<String>,
	val label: String,
	val clusterJobId: String? = null,
	val bundlePath: String? = null,
	val error: String? = null
) {
	fun isActive(): Boolean =
		status == ProjectTransferStatus.Preparing || status == ProjectTransferStatus.Running
}


@Serializable
data class TransferBlockPreview(
	val jobId: String,
	val configId: String,
	val name: String,
	val jobNumber: Int?,
	val dirName: String
)


@Serializable
data class ProjectExportPreview(
	val blocks: List<TransferBlockPreview>,
	val upstream: List<TransferBlockPreview>,
	val externalRefs: List<String>,
	val warnings: List<String>
)


@Serializable
data class ProjectExportRequest(
	val userId: String,
	val projectId: String,
	/** Empty exports the whole project. */
	val jobIds: List<String>,
	val mode: ProjectTransferMode,
	val destDir: String,
	val name: String,
	val packTar: Boolean,
	val includeLogs: Boolean,
	val slurmValues: String = ""
)


@Serializable
data class ProjectImportPreview(
	val bundleName: String,
	val sourceProjectName: String,
	val mode: String,
	val blocks: List<TransferBlockPreview>,
	val unknownBlockTypes: List<String>,
	val externalRefs: List<String>,
	val warnings: List<String>
)


@Serializable
data class ProjectImportRequest(
	/** Bundle directory, pbzip2 `.tbz`, or an older uncompressed `.tar`. */
	val sourcePath: String,
	/** Set both to import into an existing project. Leave both null to create one. */
	val targetUserId: String? = null,
	val targetProjectId: String? = null,
	val newProjectName: String? = null,
	/** Folder for a new project. Null uses the default projects directory. */
	val projectPath: String? = null,
	/** Wire unlinked roots to this output when importing into an existing project. */
	val attachJobId: String? = null,
	val attachDataId: String? = null,
	val slurmValues: String = ""
)


@Serializable
data class ProjectImportResult(
	val transfer: ProjectTransferData,
	val project: ProjectData,
	/** Serialized [JobData] for the placeholder blocks. */
	val jobs: List<String>
)


@Serializable
data class ProjectCloneRequest(
	val userId: String,
	val projectId: String,
	val jobIds: List<String>,
	val copyFiles: Boolean,
	val copyParticlesToManual: Boolean = false,
	val slurmValues: String = ""
)


@Serializable
data class ClonedJob(
	val sourceJobId: String,
	val job: String
)


@Serializable
data class ProjectCloneResult(
	/** Null when files were not copied and there is nothing to track. */
	val transfer: ProjectTransferData?,
	val jobs: List<ClonedJob>
)
