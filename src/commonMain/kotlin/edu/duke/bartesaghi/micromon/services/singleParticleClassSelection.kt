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

	@KVBindingRoute("node/${SingleParticleClassSelectionNodeConfig.ID}/setSelectionForSplit")
	suspend fun setSelectionForSplit(jobId: String, splitIndex: Int, excludedClassNums: List<Int>): ClassSelectionState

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
	/** Null while the project-wide load has no stored count. */
	val numParticles: Long? = null,
	val selectedClassNums: List<Int> = emptyList(),
	val excludedBySplit: Map<Int, List<Int>> = emptyMap(),
	val splitIndexes: List<Int> = emptyList()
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
	val numParticles: Long = 0,
	val excludedBySplit: Map<Int, List<Int>> = emptyMap(),
	val splitIndexes: List<Int> = emptyList()
)

object ClassSelectionSplits {
	fun excludedForSplit(
		excludedBySplit: Map<Int, List<Int>>,
		excludedClassNums: List<Int>,
		splitIndex: Int
	): List<Int> {
		if (excludedBySplit.isNotEmpty()) {
			return excludedBySplit[splitIndex] ?: emptyList()
		}
		return if (splitIndex <= 1) excludedClassNums else emptyList()
	}

	fun withSplit(
		excludedBySplit: Map<Int, List<Int>>,
		excludedClassNums: List<Int>,
		splitIndex: Int,
		excluded: List<Int>
	): Pair<Map<Int, List<Int>>, List<Int>> {
		val next = excludedBySplit.toMutableMap()
		next[splitIndex] = excluded.distinct().sorted()
		val flat = if (next.keys == setOf(1) || next.size <= 1 && splitIndex <= 1) {
			next[splitIndex] ?: excluded
		} else {
			excludedClassNums
		}
		return next.toMap() to flat.distinct().sorted()
	}
}
