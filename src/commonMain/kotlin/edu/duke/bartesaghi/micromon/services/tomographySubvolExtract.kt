package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.TomographySubvolExtractNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ITomographySubvolExtractService {

	@KVBindingRoute("node/${TomographySubvolExtractNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inMovieRefinement: CommonJobData.DataId, args: TomographySubvolExtractArgs): TomographySubvolExtractData

	@KVBindingRoute("node/${TomographySubvolExtractNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographySubvolExtractArgs?): TomographySubvolExtractData

	@KVBindingRoute("node/${TomographySubvolExtractNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographySubvolExtractData

	@KVBindingRoute("node/${TomographySubvolExtractNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */

	@KVBindingRoute("node/${TomographySubvolExtractNodeConfig.ID}/artifactSize")
	suspend fun artifactSize(jobId: String): Long
}


@Serializable
data class TomographySubvolExtractArgs(
	val values: ArgValuesToml,
	/** Saved table filter from particle picking or preprocessing. Null processes every tilt series. */
	val filter: String? = null,
	val filterCombo: String? = null
)


@Serializable
data class TomographySubvolExtractData(
	override val common: CommonJobData,
	val args: JobArgs<TomographySubvolExtractArgs>,
	val imageURL: String,
	/** Null while the project-wide load skips the filesystem count. */
	val numParticles: Long? = null,
	/** Null while the project-wide load skips the filesystem count. */
	val numSeries: Long? = null,
	val galleryImageURLs: List<String>,
	/** Bytes in the extracted sub-volumes. Null during bulk project load. */
	val artifactBytes: Long? = null
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
