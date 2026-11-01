package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.TomographySvaCenterNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographySvaClassifyNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographySvaMraNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographySvaRefineNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@Serializable
data class TomographySvaArgs(
	val values: ArgValuesToml,
	/** Saved table filter from particle picking or preprocessing. Null processes every tilt series. */
	val filter: String? = null,
	val filterCombo: String? = null
) {
	companion object
}

@Serializable
data class TomographySvaCenterData(
	override val common: CommonJobData,
	val args: JobArgs<TomographySvaArgs>,
	val imageUrl: String,
	val jobInfoString: String = ""
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}

@Serializable
data class TomographySvaClassifyData(
	override val common: CommonJobData,
	val args: JobArgs<TomographySvaArgs>,
	val imageUrl: String,
	val jobInfoString: String = "",
	val excludedClassNums: List<Int> = emptyList(),
	val referenceClassNum: Int? = null,
	val selectedClassNums: List<Int> = emptyList(),
	val numParticles: Long = 0
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}

@Serializable
data class TomographySvaRefineData(
	override val common: CommonJobData,
	val args: JobArgs<TomographySvaArgs>,
	val imageUrl: String,
	val jobInfoString: String = "",
	val selectedClassNums: List<Int> = emptyList(),
	val referenceClassNum: Int? = null,
	val excludedClassNums: List<Int> = emptyList()
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}

@Serializable
data class TomographySvaMraData(
	override val common: CommonJobData,
	val args: JobArgs<TomographySvaArgs>,
	val imageUrl: String,
	val jobInfoString: String = ""
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}

@Serializable
data class SvaClassSelectionState(
	val excludedClassNums: List<Int>,
	val referenceClassNum: Int?,
	val includedCount: Int,
	val totalCount: Int,
	val stale: Boolean = false,
	val hasFinishedOutput: Boolean = false
)

@KVService
interface ITomographySvaCenterService {

	@KVBindingRoute("node/${TomographySvaCenterNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inData: CommonJobData.DataId, args: TomographySvaArgs): TomographySvaCenterData

	@KVBindingRoute("node/${TomographySvaCenterNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographySvaArgs?): TomographySvaCenterData

	@KVBindingRoute("node/${TomographySvaCenterNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographySvaCenterData

	@KVBindingRoute("node/${TomographySvaCenterNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String
}

@KVService
interface ITomographySvaClassifyService {

	@KVBindingRoute("node/${TomographySvaClassifyNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inData: CommonJobData.DataId, args: TomographySvaArgs): TomographySvaClassifyData

	@KVBindingRoute("node/${TomographySvaClassifyNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographySvaArgs?): TomographySvaClassifyData

	@KVBindingRoute("node/${TomographySvaClassifyNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographySvaClassifyData

	@KVBindingRoute("node/${TomographySvaClassifyNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String

	@KVBindingRoute("node/${TomographySvaClassifyNodeConfig.ID}/getClasses")
	suspend fun getClasses(jobId: String): TomographyClassSelectionClasses

	@KVBindingRoute("node/${TomographySvaClassifyNodeConfig.ID}/getClassMetadata")
	suspend fun getClassMetadata(jobId: String): TomographyClassSelectionClasses

	@KVBindingRoute("node/${TomographySvaClassifyNodeConfig.ID}/getSelection")
	suspend fun getSelection(jobId: String): SvaClassSelectionState

	@KVBindingRoute("node/${TomographySvaClassifyNodeConfig.ID}/setSelection")
	suspend fun setSelection(jobId: String, excludedClassNums: List<Int>, referenceClassNum: Int?): SvaClassSelectionState
}

@KVService
interface ITomographySvaRefineService {

	@KVBindingRoute("node/${TomographySvaRefineNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inData: CommonJobData.DataId, args: TomographySvaArgs): TomographySvaRefineData

	@KVBindingRoute("node/${TomographySvaRefineNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographySvaArgs?): TomographySvaRefineData

	@KVBindingRoute("node/${TomographySvaRefineNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographySvaRefineData

	@KVBindingRoute("node/${TomographySvaRefineNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String

	@KVBindingRoute("node/${TomographySvaRefineNodeConfig.ID}/getClasses")
	suspend fun getClasses(jobId: String): TomographyClassSelectionClasses

	@KVBindingRoute("node/${TomographySvaRefineNodeConfig.ID}/getSelection")
	suspend fun getSelection(jobId: String): SvaClassSelectionState

	@KVBindingRoute("node/${TomographySvaRefineNodeConfig.ID}/setSelection")
	suspend fun setSelection(jobId: String, excludedClassNums: List<Int>): SvaClassSelectionState
}

@KVService
interface ITomographySvaMraService {

	@KVBindingRoute("node/${TomographySvaMraNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inData: CommonJobData.DataId, args: TomographySvaArgs): TomographySvaMraData

	@KVBindingRoute("node/${TomographySvaMraNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographySvaArgs?): TomographySvaMraData

	@KVBindingRoute("node/${TomographySvaMraNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographySvaMraData

	@KVBindingRoute("node/${TomographySvaMraNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String
}
