package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.WorkflowData
import edu.duke.bartesaghi.micromon.nodes.WorkflowEditPreview
import edu.duke.bartesaghi.micromon.nodes.WorkflowExportPreview
import edu.duke.bartesaghi.micromon.nodes.WorkflowExportRequest
import edu.duke.bartesaghi.micromon.nodes.WorkflowUpdateMetaRequest
import edu.duke.bartesaghi.micromon.nodes.WorkflowUpdateRequest
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.withoutRelionContinue
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass


/**
 * Service for interacting with user projects
 */
@KVService
@ExportService("Projects")
interface IProjectsService {

	@ExportServiceFunction(AppPermission.ProjectList)
	@KVBindingRoute("projects/list")
	suspend fun list(userId: String): List<ProjectData>

	@KVBindingRoute("projects/create")
	suspend fun create(name: String, path: String? = null, slurmLogin: String? = null): ProjectData

	@KVBindingRoute("projects/slurmLogins")
	suspend fun slurmLogins(): List<SlurmLoginOption>

	@KVBindingRoute("projects/setSlurmLogin")
	suspend fun setSlurmLogin(userId: String, projectId: String, slurmLogin: String?): ProjectData

	@KVBindingRoute("projects/pickFolder")
	suspend fun pickFolder(): String

	@KVBindingRoute("projects/suggestFolderName")
	suspend fun suggestFolderName(name: String): String

	@KVBindingRoute("projects/delete")
	suspend fun delete(userId: String, projectId: String)

	@KVBindingRoute("projects/rename")
	suspend fun rename(userId: String, projectId: String, name: String): ProjectData

	@ExportServiceFunction(AppPermission.ProjectRead)
	@KVBindingRoute("projects/get")
	suspend fun get(userId: String, projectId: String): ProjectData

	@KVBindingRoute("projects/newArgValues")
	suspend fun newArgValues(userId: String, projectId: String, inData: CommonJobData.DataId, nodeId: String): ArgValuesToml

	@ExportServiceFunction(AppPermission.ProjectControl)
	@KVBindingRoute("projects/run")
	suspend fun run(userId: String, projectId: String, jobIds: List<String>)

	@ExportServiceFunction(AppPermission.ProjectControl)
	@KVBindingRoute("projects/cancelRun")
	suspend fun cancelRun(userId: String, projectId: String, runId: Int)

	/** Cancels one block in a run (and any blocks waiting downstream of it), leaving the rest of the run going */
	@ExportServiceFunction(AppPermission.ProjectControl)
	@KVBindingRoute("projects/cancelJob")
	suspend fun cancelJob(userId: String, projectId: String, runId: Int, jobId: String)

	@ExportServiceFunction(AppPermission.ProjectRead)
	@KVBindingRoute("projects/listRunning")
	suspend fun listRunning(userId: String): List<ProjectData>

	@ExportServiceFunction(AppPermission.ProjectRead)
	@KVBindingRoute("projects/latestClusterJob")
	suspend fun latestRunId(jobId: String): Int

	@KVBindingRoute("projects/getJobs")
	suspend fun getJobs(userId: String, projectId: String): List<String /* JobData but serialized */>

	@KVBindingRoute("projects/positionJobs")
	suspend fun positionJobs(positions: List<JobPosition>)

	@ExportServiceFunction(AppPermission.ProjectDelete)
	@KVBindingRoute("projects/deleteJobs")
	suspend fun deleteJobs(jobIds: List<String>)

	@KVBindingRoute("projects/renameJob")
	suspend fun renameJob(jobId: String, name: String): String /* JobData but serialized */

	@ExportServiceFunction(AppPermission.ProjectDelete)
	@KVBindingRoute("projects/wipeJob")
	suspend fun wipeJob(jobId: String, deleteFilesAndData: Boolean): WipeJobResult

	@KVBindingRoute("projects/wipeTrashExists")
	suspend fun wipeTrashExists(jobId: String, trashName: String): Boolean

	@KVBindingRoute("projects/setJobUpToDate")
	suspend fun setJobUpToDate(jobId: String): String /* JobData but serialized */

	@ExportServiceFunction(AppPermission.ProjectRead)
	@KVBindingRoute("projects/olderRuns")
	suspend fun olderRuns(userId: String, projectId: String): List<ProjectRunData>

	@KVBindingRoute("projects/countSizes")
	suspend fun countSizes(userId: String, projectId: String): ProjectSizes

	@ExportServiceFunction(AppPermission.ProjectRead)
	@KVBindingRoute("projects/stats")
	suspend fun getProjectStats(userId: String, projectId: String): ProjectStats

	@ExportServiceFunction(AppPermission.ProjectRead)
	@KVBindingRoute("projects/jobInfo")
	suspend fun getJobInfo(jobId: String): BlockJobStats

	@KVBindingRoute("projects/jobModifiedTimes")
	suspend fun getJobModifiedTimes(userId: String, projectId: String): List<BlockJobModified>

	/** Job ids in this project whose notes file has text. */
	@KVBindingRoute("projects/jobsWithNotes")
	suspend fun jobsWithNotes(userId: String, projectId: String): List<String>

	@KVBindingRoute("projects/sharedUsers/get")
	suspend fun getSharedUsers(userId: String, projectId: String): List<UserData>

	@KVBindingRoute("projects/sharedUsers/set")
	suspend fun setSharedUser(userId: String, projectId: String, sharedUserId: String)

	@KVBindingRoute("projects/sharedUsers/unset")
	suspend fun unsetSharedUser(userId: String, projectId: String, sharedUserId: String)

	/** System + owned + shared-with-me workflow templates. */
	@KVBindingRoute("projects/workflows")
	suspend fun workflows(): List<WorkflowData>

	@KVBindingRoute("projects/workflow/args")
	suspend fun workflowArgs(workflowId: String): String /* Args but serialized */

	@KVBindingRoute("projects/workflow/previewExport")
	suspend fun previewExportWorkflow(userId: String, projectId: String, jobIds: List<String>): WorkflowExportPreview

	@KVBindingRoute("projects/workflow/export")
	suspend fun exportWorkflow(request: WorkflowExportRequest): WorkflowData

	@KVBindingRoute("projects/workflow/delete")
	suspend fun deleteWorkflow(ownerUserId: String, workflowId: String)

	@KVBindingRoute("projects/workflow/updateMeta")
	suspend fun updateWorkflowMeta(request: WorkflowUpdateMetaRequest): WorkflowData

	@KVBindingRoute("projects/workflow/editPreview")
	suspend fun editWorkflowPreview(ownerUserId: String, workflowId: String): WorkflowEditPreview

	@KVBindingRoute("projects/workflow/update")
	suspend fun updateWorkflow(request: WorkflowUpdateRequest): WorkflowData

	@KVBindingRoute("projects/workflow/sharedUsers/get")
	suspend fun getWorkflowSharedUsers(ownerUserId: String, workflowId: String): List<UserData>

	@KVBindingRoute("projects/workflow/sharedUsers/set")
	suspend fun setWorkflowSharedUser(ownerUserId: String, workflowId: String, sharedUserId: String)

	@KVBindingRoute("projects/workflow/sharedUsers/unset")
	suspend fun unsetWorkflowSharedUser(ownerUserId: String, workflowId: String, sharedUserId: String)

	@KVBindingRoute("projects/listMyJobs")
	suspend fun listMyJobs(): List<MyJobInfo>
}


/**
 * A flat, cross-project summary of one job (block), used by the
 * "My Jobs" tab in the user's account page.
 *
 * The frontend resolves any non-serializable attributes (icon class, URL fragment)
 * from `jobConfigId` via the local NodeConfigs / Nodes.clientInfo registries,
 * so we don't need to send those over the wire.
 */
@Serializable
data class MyJobInfo(
	/** the owning user id of the project this job belongs to */
	val projectOwnerId: String,
	val projectOwnerName: String?,
	val projectId: String,
	val projectNumber: Int?,
	val projectName: String,
	val jobId: String,
	val jobName: String,
	val jobNumber: Int?,
	/** the NodeConfig id, used by the client to look up icon/url-fragment/type-name */
	val jobConfigId: String,
	/** human-readable block type (NodeConfig.name) */
	val jobTypeName: String,
	val isChanged: Boolean,
	val isStale: Boolean,
	val lastRunTimestamp: Long?,
	val lastRunStatus: RunStatus?,
	val filesystemPath: String
) {

	@ExportServiceProperty(skip=true)
	val projectNumberedName: String get() =
		if (projectNumber != null) {
			"P${projectNumber}-$projectName"
		} else {
			projectName
		}

	@ExportServiceProperty(skip=true)
	val jobNumberedName: String get() =
		if (jobNumber != null) {
			"B${jobNumber}-$jobName"
		} else {
			jobName
		}
}


/**
 * Result of wiping a job: updated job payload plus optional pending filesystem cleanup.
 * [wipeTrashName] is the sidelined `.wipe-<jobId>-<timestamp>` folder still being deleted.
 */
@Serializable
data class WipeJobResult(
	/** JobData, serialized */
	val job: String,
	val wipeTrashName: String? = null
)


@Serializable
data class ProjectData(
	val owner: UserData,
	val permissions: Set<ProjectPermission>,
	val projectId: String,
	val projectNumber: Int?,
	val projectName: String,
	val created: Long,
	/** urls of representative images for the project, small size */
	val images: List<String>,
	val path: String,
	/** True while a bundle is being imported into this project. */
	val importing: Boolean = false,
	/** Stored login id. Null means new jobs follow the server default. */
	val slurmLogin: String? = null,
	/** Display name of the login new jobs will use. */
	val slurmLoginName: String? = null
) {

	@ExportServiceProperty(skip=true)
	val numberedName: String get() =
		if (projectNumber != null) {
			"P${projectNumber}-$projectName"
		} else {
			projectName
		}
}

@Serializable
data class ProjectStats(
	val blockCount: Int,
	val lastRunTimestampMs: Long?
)

@Serializable
data class ProjectSizes(
	/**
	 * The number of bytes used by the project in files and folders in the filesystem
	 */
	val filesystemBytes: Long?
) {

	companion object {

		fun empty() =
			ProjectSizes(null)
	}
}

@Serializable
data class BlockJobStats(
	val createdMs: Long?,
	val sizeBytes: Long?
)

/** Filesystem last-modified time for a block (no disk-size scan). */
@Serializable
data class BlockJobModified(
	val jobId: String,
	val modifiedMs: Long?
)


@Serializable
enum class ProjectPermission {
	Read,
	Write
}


/**
 * Argument storage for jobs.
 *
 * Jobs can have two sets of arguments:
 * * The `finished` arguments: the arguments that were used when running the job the last time.
 * * And/or the `next` arguments: the arguments that will be used to run the job the next time.
 */
@Serializable
class JobArgs<T> {

	/**
	 * job arguments that have been processed by a run
	 * ie, describes the current state of the job's output files
	 */
	var finished: T? = null

	/**
	 * job arguments pending for the next run
	 * ie, describes how the job's output files could be in the one possible future
	 */
	var next: T? = null

	// NOTE: KVision's serializer fails to handle properties without backing fields properly
	// so don't use them here, just use functions instead
	// the current docs for kotlinx.serialization say this should be handled correctly,
	// but maybe KVision isn't using the a version of kotlinx.serlialization with that behavior

	fun hasNext() = next != null

	fun finishedOrThrow() =
		finished ?: throw NoSuchElementException("job has no finished args")

	fun nextOrThrow() =
		next ?: throw NoSuchElementException("job has no next args")

	inner class ArgsInfo(val args: T, val isNext: Boolean)

	private fun T.info(isNext: Boolean) =
		ArgsInfo(this, isNext)

	inline fun <R> map(func: (T) -> R): JobArgs<R> {
		val mapped = JobArgs<R>()
		mapped.finished = finished?.let { func(it) }
		mapped.next = next?.let { func(it) }
		return mapped
	}

	fun newest(): ArgsInfo? =
		next?.info(true)
			?: finished?.info(false)

	fun newestOrThrow(): ArgsInfo =
		newest() ?: throw IllegalStateException("job has no args")

	enum class Type {
		Finished,
		Next,
		Newest
	}

	fun get(type: Type): ArgsInfo? =
		when (type) {
			Type.Finished -> finished?.info(false)
			Type.Next -> next?.info(true)
			Type.Newest -> newest()
		}

	fun getOrThrow(type: Type): ArgsInfo =
		when (type) {
			Type.Finished -> finishedOrThrow().info(false)
			Type.Next -> nextOrThrow().info(true)
			Type.Newest -> newestOrThrow()
		}

	enum class Diff(val shouldSave: Boolean) {

		NoChange(false),
		CreateNext(true),
		ChangeNext(true),
		DeleteNext(true);

		fun <T> newNextArgs(newArgs: T): T? =
			when (this) {
				CreateNext, ChangeNext -> newArgs
				DeleteNext -> null
				else -> throw IllegalStateException("diff $this is not saveable")
			}
	}

	/**
	 * Compares new args with finished and next args to determine changes, if any.
	 */
	fun diff(newArgs: T): Diff =
		if (finished != null) {
			if (next != null) {
				if (newArgs == finished) {
					Diff.DeleteNext
				} else if (newArgs == next) {
					Diff.NoChange
				} else {
					Diff.ChangeNext
				}
			} else {
				if (newArgs == finished) {
					Diff.NoChange
				} else {
					Diff.CreateNext
				}
			}
		} else {
			Diff.CreateNext
		}

	/**
	 * moves the next args to finished
	 */
	fun run() {
		if (next != null) {
			finished = next
			next = null
		}
	}

	/**
	 * move the finished args to next
	 */
	fun unrun() {
		if (finished != null && next == null) {
			next = finished
			finished = null
		}
	}

	/**
	 * Drop Continue from here after it has been written into this launch's params.
	 * Pending args are cleared first so [run] does not store the path as finished.
	 */
	fun clearRelionContinue(values: (T) -> ArgValuesToml, copy: (T, ArgValuesToml) -> T) {
		fun strip(args: T): T {
			val current = values(args)
			val stripped = current.withoutRelionContinue()
			return if (stripped == current) args else copy(args, stripped)
		}
		val pending = next
		if (pending != null) {
			val updated = strip(pending)
			if (updated != pending) {
				next = updated
			}
			return
		}
		val done = finished ?: return
		val updated = strip(done)
		if (updated != done) {
			finished = updated
		}
	}

	companion object {

		fun <T> fromNext(args: T): JobArgs<T> =
			JobArgs<T>().apply {
				next = args
			}

		fun <A,B> Pair<JobArgs<A>,JobArgs<B>>.newest(): Pair<A,B>? {
			val (a, b) = this
			val an = a.newest()
			val bn = b.newest()
			return when {
				an == null && bn == null -> null
				an != null && bn != null -> {
					if (an.isNext == bn.isNext) {
						// got a match!
						an.args to bn.args
					} else {
						throw IllegalArgumentException("Pair of job args don't both match: AisNext=${an.isNext}, BisNext=${bn.isNext}")
					}
				}
				else -> throw IllegalArgumentException("Pair of job args don't both have arguments")
			}
		}
	}
}


@Serializable
data class CommonJobData(
	val name: String,
	val jobId: String,
	val jobNumber: Int?,
	val path: String,
	var x: Double,
	var y: Double,

	/** true iff the running the job now would change any of the outputs */
	var stale: Boolean,

	/** keyed by input data id */
	val inputs: MutableMap<String,DataId?> = HashMap(),

	/** Set while a transfer is copying this block's files. */
	val transferId: String? = null
) {

	/**
	 * A pointer to a job and one of its data.
	 */
	@Serializable
	data class DataId(
		val jobId: String,
		/** the id of the data in the given job, either input or output */
		val dataId: String
	)

	fun getInputOrThrow(data: NodeConfig.Data) =
		inputs[data.id] ?: throw NoSuchElementException("no input with id=${data.id} found for job $name")
}


interface JobData {

	val common: CommonJobData

	// forward some very common properties from the common
	val name: String get() = common.name
	val numberedName: String get() =
		common.jobNumber
			?.let { number -> "B$number-$name" }
			?: name
	val shortNumberedName: String get() =
		"B" + (common.jobNumber?.toString() ?: "??")
	val jobId: String get() = common.jobId


	/** does this node have changes that haven't been run on the server yet? */
	fun isChanged(): Boolean

	fun finishedArgValues(): ArgValuesToml?
	fun nextArgValues(): ArgValuesToml?

	fun newestArgValues(): ArgValuesToml? =
		nextArgValues() ?: finishedArgValues()

	// sadly, KVision doesn't expose serialization library config
	// so we have to add another seriaization layer to support polymorphism
	fun serialize(): String =
		json.encodeToString(this)

	companion object {

		private val json = Json {
			serializersModule = SerializersModule {
				// NOTE: could new support for sealed interfaces let us get rid of this?
				//       apparently not, doesn't work last time I tried on 2023-08-29
				polymorphic(JobData::class) {
					subclass(SingleParticleRawDataData::class)
					subclass(SingleParticleRelionDataData::class)
					subclass(SingleParticleImportDataData::class)
					subclass(SingleParticleMergeDataData::class)
					subclass(SingleParticleMergeParticlesData::class)
					subclass(SingleParticleSessionDataData::class)
					subclass(SingleParticlePreprocessingData::class)
					subclass(SingleParticlePurePreprocessingData::class)
					subclass(SingleParticleDenoisingData::class)
					subclass(SingleParticleDenoisingTrainingData::class)
					subclass(SingleParticleDenoisingEvalData::class)
					subclass(SingleParticleSegmentationData::class)
					subclass(SingleParticlePrismPypData::class)
					subclass(SingleParticlePickingData::class)
					subclass(SingleParticleParticlesTrainData::class)
					subclass(SingleParticleParticlesEvalData::class)
					subclass(SingleParticleDrgnData::class)
					subclass(SingleParticleCoarseRefinementData::class)
					subclass(SingleParticleClass2dRefinementData::class)
					subclass(SingleParticleRelionExtractData::class)
					subclass(SingleParticleClassSelectionData::class)
					subclass(SingleParticleClass3dSelectionData::class)
					subclass(SingleParticleHelixInimodel2dData::class)
					subclass(SingleParticleInitialRefineRelionData::class)
					subclass(SingleParticleRelionClass3dData::class)
					subclass(SingleParticleRelionRefinementData::class)
					subclass(SingleParticleRelionCtfRefineData::class)
					subclass(SingleParticleRelionPolishData::class)
					subclass(SingleParticleFineRefinementData::class)
					subclass(SingleParticleFlexibleRefinementData::class)
					subclass(SingleParticlePostprocessingData::class)
					subclass(SingleParticleMaskingData::class)
					subclass(SingleParticleImageHandlerData::class)
					subclass(SingleParticleHelixToolboxData::class)
					subclass(SingleParticleStackHandlerData::class)
					subclass(Tomography3DAVGData::class)
					subclass(TomographySvaCenterData::class)
					subclass(TomographySvaClassifyData::class)
					subclass(TomographySvaRefineData::class)
					subclass(TomographySvaMraData::class)
					subclass(TomographyClassSelectionData::class)
					subclass(TomographyClass3dSelectionData::class)
					subclass(TomographyRawDataData::class)
					subclass(TomographyRelionDataData::class)
					subclass(TomographyImportDataData::class)
					subclass(TomographyImportDataPureData::class)
					subclass(TomographyMergeDataData::class)
					subclass(TomographyMergeParticlesData::class)
					subclass(TomographySessionDataData::class)
					subclass(TomographyPreprocessingData::class)
					subclass(TomographyPurePreprocessingData::class)
					subclass(TomographyWarpPreprocessingData::class)
					subclass(TomographyRelionRefinementData::class)
					subclass(TomographyRelionClass3dData::class)
					subclass(TomographyInitialRefineRelionData::class)
					subclass(TomographyMcoreRefineData::class)
					subclass(SingleParticleMcoreRefineData::class)
					subclass(TomographyDenoisingTrainingData::class)
					subclass(TomographyDenoisingEvalData::class)
					subclass(TomographyMissAlignTrainData::class)
					subclass(TomographyMissAlignInferData::class)
					subclass(TomographyPickingData::class)
					subclass(TomographyPickingOpenData::class)
					subclass(TomographyPickingClosedData::class)
					subclass(TomographyStackExtractData::class)
					subclass(TomographySubvolExtractData::class)
					subclass(TomographySegmentationOpenData::class)
					subclass(TomographySegmentationClosedData::class)
					subclass(TomographyMiloTrainData::class)
					subclass(TomographyMiloEvalData::class)
					subclass(TomographyParticlesTrainData::class)
					subclass(TomographyParticlesEvalData::class)
					subclass(TomographyFulltiltEvalData::class)
					subclass(TomographyEasymodeEvalData::class)
					subclass(TomographyDrgnTrainData::class)
					subclass(TomographyDrgnEvalData::class)
					subclass(TomographyDrgnEvalVolsData::class)
					subclass(TomographyDrgnFilteringData::class)
					subclass(TomographyInitialRefinementData::class)
					subclass(TomographyReferenceFreeRefinementData::class)
					subclass(TomographyReferenceBasedRefinementData::class)
					subclass(TomographyNewCoarseRefinementData::class)
					subclass(TomographyNewCoarseClassificationData::class)
					subclass(TomographyCoarseRefinementData::class)
					subclass(TomographyFineRefinementData::class)
					subclass(TomographyMovieCleaningData::class)
					subclass(TomographyFlexibleRefinementData::class)
					subclass(TomographyAfterFlexibleRefinementData::class)
				}
			}
		}

		fun deserialize(serialized: String): JobData =
			json.decodeFromString(serialized)
	}
}

/** [JobArgs] for any concrete [JobData], for parameter diff and auto-save. */
fun JobData.jobArgs(): JobArgs<*>? = when (this) {
	is SingleParticleRawDataData -> args
	is SingleParticleRelionDataData -> args
	is SingleParticleImportDataData -> args
	is SingleParticleMergeDataData -> args
	is SingleParticleMergeParticlesData -> args
	is SingleParticleSessionDataData -> args
	is SingleParticlePreprocessingData -> args
	is SingleParticlePurePreprocessingData -> args
	is SingleParticleDenoisingData -> args
	is SingleParticleDenoisingTrainingData -> args
	is SingleParticleDenoisingEvalData -> args
	is SingleParticleSegmentationData -> args
	is SingleParticlePrismPypData -> args
	is SingleParticlePickingData -> args
	is SingleParticleParticlesTrainData -> args
	is SingleParticleParticlesEvalData -> args
	is SingleParticleDrgnData -> args
	is SingleParticleCoarseRefinementData -> args
	is SingleParticleClass2dRefinementData -> args
	is SingleParticleRelionExtractData -> args
	is SingleParticleClassSelectionData -> args
	is SingleParticleClass3dSelectionData -> args
	is SingleParticleHelixInimodel2dData -> args
	is SingleParticleInitialRefineRelionData -> args
	is SingleParticleRelionClass3dData -> args
	is SingleParticleRelionRefinementData -> args
	is SingleParticleRelionCtfRefineData -> args
	is SingleParticleRelionPolishData -> args
	is SingleParticleFineRefinementData -> args
	is SingleParticleFlexibleRefinementData -> args
	is SingleParticlePostprocessingData -> args
	is SingleParticleMaskingData -> args
	is SingleParticleImageHandlerData -> args
	is SingleParticleHelixToolboxData -> args
	is SingleParticleStackHandlerData -> args
	is Tomography3DAVGData -> args
	is TomographySvaCenterData -> args
	is TomographySvaClassifyData -> args
	is TomographySvaRefineData -> args
	is TomographySvaMraData -> args
	is TomographyClassSelectionData -> args
	is TomographyClass3dSelectionData -> args
	is TomographyRawDataData -> args
	is TomographyRelionDataData -> args
	is TomographyImportDataData -> args
	is TomographyImportDataPureData -> args
	is TomographyMergeDataData -> args
	is TomographyMergeParticlesData -> args
	is TomographySessionDataData -> args
	is TomographyPreprocessingData -> args
	is TomographyPurePreprocessingData -> args
	is TomographyWarpPreprocessingData -> args
	is TomographyRelionRefinementData -> args
	is TomographyRelionClass3dData -> args
	is TomographyInitialRefineRelionData -> args
	is TomographyMcoreRefineData -> args
	is SingleParticleMcoreRefineData -> args
	is TomographyDenoisingTrainingData -> args
	is TomographyDenoisingEvalData -> args
	is TomographyMissAlignTrainData -> args
	is TomographyMissAlignInferData -> args
	is TomographyPickingData -> args
	is TomographyPickingOpenData -> args
	is TomographyPickingClosedData -> args
	is TomographyStackExtractData -> args
	is TomographySubvolExtractData -> args
	is TomographySegmentationOpenData -> args
	is TomographySegmentationClosedData -> args
	is TomographyMiloTrainData -> args
	is TomographyMiloEvalData -> args
	is TomographyParticlesTrainData -> args
	is TomographyParticlesEvalData -> args
	is TomographyFulltiltEvalData -> args
	is TomographyEasymodeEvalData -> args
	is TomographyDrgnTrainData -> args
	is TomographyDrgnEvalData -> args
	is TomographyDrgnEvalVolsData -> args
	is TomographyDrgnFilteringData -> args
	is TomographyInitialRefinementData -> args
	is TomographyReferenceFreeRefinementData -> args
	is TomographyReferenceBasedRefinementData -> args
	is TomographyNewCoarseRefinementData -> args
	is TomographyNewCoarseClassificationData -> args
	is TomographyCoarseRefinementData -> args
	is TomographyFineRefinementData -> args
	is TomographyMovieCleaningData -> args
	is TomographyFlexibleRefinementData -> args
	is TomographyAfterFlexibleRefinementData -> args
	else -> null
}

@Serializable
data class JobPosition(
	val jobId: String,
	val x: Double,
	val y: Double
)


@Serializable
data class UserData(
	val id: String,
	val name: String?
)


interface JobCopyArgs {
	val copyFromJobId: String
}
