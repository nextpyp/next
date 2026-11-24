package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


/**
 * Block-agnostic access to the blocks (jobs) in a project.
 *
 * Every block type has its own service with its own argument and data types.
 * This service covers all of them with one shape, so apps can discover, add,
 * and edit blocks without knowing each block type ahead of time.
 * Adding and editing go through each block's own service, so they follow
 * the same rules as the website.
 */
@KVService
@ExportService("ProjectJobs")
interface IProjectJobsService {

	/**
	 * Every block type that can be added to a project, with the data it consumes and produces.
	 */
	@ExportServiceFunction(AppPermission.ProjectRead)
	@KVBindingRoute("projectJobs/blockTypes")
	suspend fun blockTypes(): List<BlockTypeData>

	/**
	 * The parameters a block type accepts, as JSON: groups and args with their types, defaults, and descriptions.
	 */
	@ExportServiceFunction(AppPermission.ProjectRead)
	@KVBindingRoute("projectJobs/argsSchema")
	suspend fun argsSchema(blockId: String): String

	/**
	 * All the blocks in the project.
	 */
	@ExportServiceFunction(AppPermission.ProjectRead)
	@KVBindingRoute("projectJobs/list")
	suspend fun list(userId: String, projectId: String): List<JobSummary>

	@ExportServiceFunction(AppPermission.ProjectRead)
	@KVBindingRoute("projectJobs/get")
	suspend fun get(jobId: String): JobSummary

	/**
	 * Default parameter values for a new block of type `blockId`,
	 * including values inherited from the upstream blocks of `inData`.
	 */
	@ExportServiceFunction(AppPermission.ProjectRead)
	@KVBindingRoute("projectJobs/newArgValues")
	suspend fun newArgValues(userId: String, projectId: String, inData: DataRef, blockId: String): ArgValuesToml

	/**
	 * Add a new block to the project.
	 *
	 * `input` is the upstream output to connect, and is required for every block type except sources
	 * (eg raw data import), which take none.
	 * `values` are the block's parameters as TOML; start from `newArgValues` to inherit upstream values.
	 * `extraArgs` is a JSON object with any block-specific fields besides the parameters, eg
	 * `{"filter": "my-filter"}`; fields left out keep their defaults.
	 */
	@ExportServiceFunction(AppPermission.ProjectWrite)
	@KVBindingRoute("projectJobs/add")
	suspend fun add(
		userId: String,
		projectId: String,
		blockId: String,
		input: DataRef?,
		values: ArgValuesToml,
		extraArgs: String?
	): JobSummary

	/**
	 * Replace the block's pending parameters, which take effect the next time it runs.
	 *
	 * `values` replaces all the parameters, so read the newest values first and change only what you need.
	 * `extraArgs` is a JSON object with block-specific fields to change; fields left out are kept.
	 */
	@ExportServiceFunction(AppPermission.ProjectWrite)
	@KVBindingRoute("projectJobs/edit")
	suspend fun edit(jobId: String, values: ArgValuesToml, extraArgs: String?): JobSummary

	@ExportServiceFunction(AppPermission.ProjectWrite)
	@KVBindingRoute("projectJobs/rename")
	suspend fun rename(jobId: String, name: String): JobSummary

	/**
	 * All of the project's runs, oldest first, including recent and running ones,
	 * with each block's cluster jobs. (`Projects.olderRuns` leaves out the recent runs,
	 * which the website gets over its realtime connection.)
	 */
	@ExportServiceFunction(AppPermission.ProjectRead)
	@KVBindingRoute("projectJobs/runs")
	suspend fun runs(userId: String, projectId: String): List<ProjectRunData>
}


@Serializable
data class BlockTypeData(
	/** pass this to the other functions as `blockId` */
	val blockId: String,
	/** the pyp parameter block this type uses */
	val configId: String,
	val name: String,
	/** true for blocks that take no input, eg importing raw data */
	val isSource: Boolean,
	val inputs: List<BlockDataType>,
	val outputs: List<BlockDataType>
)


@Serializable
data class BlockDataType(
	/** the `dataId` in a `DataRef` */
	val dataId: String,
	/** blocks connect an output to an input of the same type */
	val type: String,
	val typeName: String
)


@Serializable
data class JobSummary(
	val jobId: String,
	val jobNumber: Int?,
	val name: String,
	val blockId: String,
	val path: String,
	/** true when running the block would change its outputs */
	val stale: Boolean,
	/** true when the block has pending parameters that haven't run yet */
	val changed: Boolean,
	val inputs: List<JobInput>,
	/** parameters of the last run, as TOML */
	val finishedValues: ArgValuesToml?,
	/** parameters for the next run if changed, otherwise the last run's, as TOML */
	val newestValues: ArgValuesToml?,
	/** block-specific fields besides the parameters, as a JSON object, eg filters */
	val extraArgs: String?
)


@Serializable
data class JobInput(
	val inputId: String,
	/** the upstream block and output connected here, if any */
	val source: DataRef?
)


/**
 * Points to one output of a block, eg to connect it to the input of a new block.
 */
@Serializable
data class DataRef(
	val jobId: String,
	/** the id of the output in that block, from `BlockTypeData.outputs` */
	val dataId: String
)
