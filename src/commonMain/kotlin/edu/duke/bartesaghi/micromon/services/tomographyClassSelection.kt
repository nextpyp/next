package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.TomographyClassSelectionNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ITomographyClassSelectionService {

	@KVBindingRoute("node/${TomographyClassSelectionNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inMovieRefinement: CommonJobData.DataId, args: TomographyClassSelectionArgs): TomographyClassSelectionData

	@KVBindingRoute("node/${TomographyClassSelectionNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographyClassSelectionArgs?): TomographyClassSelectionData

	@KVBindingRoute("node/${TomographyClassSelectionNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographyClassSelectionData

	@KVBindingRoute("node/${TomographyClassSelectionNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */

	@KVBindingRoute("node/${TomographyClassSelectionNodeConfig.ID}/getClasses")
	suspend fun getClasses(jobId: String): TomographyClassSelectionClasses

	@KVBindingRoute("node/${TomographyClassSelectionNodeConfig.ID}/getClassMetadata")
	suspend fun getClassMetadata(jobId: String): TomographyClassSelectionClasses

	@KVBindingRoute("node/${TomographyClassSelectionNodeConfig.ID}/getSelection")
	suspend fun getSelection(jobId: String): ClassSelectionState

	@KVBindingRoute("node/${TomographyClassSelectionNodeConfig.ID}/setSelection")
	suspend fun setSelection(jobId: String, excludedClassNums: List<Int>): ClassSelectionState
}

@Serializable
data class TomographyClassSelectionArgs(
	val values: ArgValuesToml
)

@Serializable
data class TomographyClassSelectionData(
	override val common: CommonJobData,
	val args: JobArgs<TomographyClassSelectionArgs>,
	val imageURL: String,
	val excludedClassNums: List<Int> = emptyList(),
	val numParticles: Long = 0,
	val selectedClassNums: List<Int> = emptyList(),
	/** Up to four selected-class webp URLs for the diagram thumbnail gallery. */
	val galleryImageURLs: List<String> = emptyList()
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}

@Serializable
data class TomographyClassSelectionClasses(
	val upstreamJobId: String,
	val numClasses: Int,
	val numIterations: Int,
	val classes: List<TwoDClassData> = emptyList(),
	val metadataLabels: List<String> = emptyList(),
	/** When > 0, the gallery shows only this SVA iteration (split classify). */
	val displayIteration: Int = 0
) {
	fun galleryIterations(): List<Int> =
		if (displayIteration > 0) {
			listOf(displayIteration)
		} else if (numIterations > 0) {
			(1..numIterations).toList()
		} else {
			emptyList()
		}
}
