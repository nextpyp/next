package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleClassSelectionNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleClassSelectionService {

	@KVBindingRoute("node/${SingleParticleClassSelectionNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inRefinements: CommonJobData.DataId, args: SingleParticleClassSelectionArgs): SingleParticleClassSelectionData

	@KVBindingRoute("node/${SingleParticleClassSelectionNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleClassSelectionArgs?): SingleParticleClassSelectionData

	@KVBindingRoute("node/${SingleParticleClassSelectionNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleClassSelectionData

	@KVBindingRoute("node/${SingleParticleClassSelectionNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */

	@KVBindingRoute("node/${SingleParticleClassSelectionNodeConfig.ID}/getTwoDClasses")
	suspend fun getTwoDClasses(jobId: String): List<TwoDClassesData>

	@KVBindingRoute("node/${SingleParticleClassSelectionNodeConfig.ID}/getSelection")
	suspend fun getSelection(jobId: String): ClassSelectionState

	@KVBindingRoute("node/${SingleParticleClassSelectionNodeConfig.ID}/setSelection")
	suspend fun setSelection(jobId: String, excludedClassNums: List<Int>): ClassSelectionState

	@KVBindingRoute("node/${SingleParticleClassSelectionNodeConfig.ID}/restoreSelection")
	suspend fun restoreSelection(jobId: String): ClassSelectionState
}

@Serializable
data class SingleParticleClassSelectionArgs(
	val values: ArgValuesToml
)

@Serializable
data class SingleParticleClassSelectionData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleClassSelectionArgs>,
	val imageURL: String,
	val excludedClassNums: List<Int> = emptyList(),
	val selectionSource: String = ClassSelectionSource.DEFAULT,
	val numParticles: Long = 0,
	val selectedClassNums: List<Int> = emptyList()
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}

object ClassSelectionSource {
	const val DEFAULT = "default"
	const val RANKER = "ranker"
	const val METADATA = "metadata"
	const val FILAMENTS = "filaments"
	const val MANUAL = "manual"
}

@Serializable
data class ClassSelectionState(
	val excludedClassNums: List<Int>,
	val selectionSource: String,
	val includedCount: Int,
	val totalCount: Int,
	val statusMessage: String? = null,
	val stale: Boolean = false,
	val hasFinishedOutput: Boolean = false,
	val numParticles: Long = 0
)
