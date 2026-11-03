package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.TomographyStackExtractNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ITomographyStackExtractService {

	@KVBindingRoute("node/${TomographyStackExtractNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inMovieRefinement: CommonJobData.DataId, args: TomographyStackExtractArgs): TomographyStackExtractData

	@KVBindingRoute("node/${TomographyStackExtractNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographyStackExtractArgs?): TomographyStackExtractData

	@KVBindingRoute("node/${TomographyStackExtractNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographyStackExtractData

	@KVBindingRoute("node/${TomographyStackExtractNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */

	@KVBindingRoute("node/${TomographyStackExtractNodeConfig.ID}/artifactSize")
	suspend fun artifactSize(jobId: String): Long
}


@Serializable
data class TomographyStackExtractArgs(
	val values: ArgValuesToml,
	/** Saved table filter from particle picking or preprocessing. Null processes every tilt series. */
	val filter: String? = null,
	val filterCombo: String? = null
)


@Serializable
data class TomographyStackExtractData(
	override val common: CommonJobData,
	val args: JobArgs<TomographyStackExtractArgs>,
	val imageURL: String,
	/** Null while the project-wide load skips the filesystem count. */
	val numParticles: Long? = null,
	/** Null while the project-wide load skips the filesystem count. */
	val numSeries: Long? = null,
	val galleryImageURLs: List<String>,
	/** Particles averaged into each [galleryImageURLs] tile, same order. Empty during bulk project load. */
	val galleryParticleCounts: List<Long> = emptyList(),
	/** Bytes in the extracted projection stacks. Null during bulk project load. */
	val artifactBytes: Long? = null
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
