package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionExtractNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleRelionExtractService {

	@KVBindingRoute("node/${SingleParticleRelionExtractNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inRefinement: CommonJobData.DataId, args: SingleParticleRelionExtractArgs): SingleParticleRelionExtractData

	@KVBindingRoute("node/${SingleParticleRelionExtractNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleRelionExtractArgs?): SingleParticleRelionExtractData

	@KVBindingRoute("node/${SingleParticleRelionExtractNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleRelionExtractData

	@KVBindingRoute("node/${SingleParticleRelionExtractNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */

	@KVBindingRoute("node/${SingleParticleRelionExtractNodeConfig.ID}/artifactSize")
	suspend fun artifactSize(jobId: String): Long
}


@Serializable
data class SingleParticleRelionExtractArgs(
	val values: ArgValuesToml,
	/** Saved table filter from the upstream particle-picking block. Null processes every micrograph. */
	val filterTable: String? = null,
	val filterCombo: String? = null
)


@Serializable
data class SingleParticleRelionExtractData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleRelionExtractArgs>,
	val imageURL: String,
	/** Null while the project-wide load has no stored count. */
	val numParticles: Long? = null,
	val galleryImageURLs: List<String> = emptyList(),
	/** Particles averaged into each [galleryImageURLs] tile, same order. Empty during bulk project load. */
	val galleryParticleCounts: List<Long> = emptyList(),
	/** Bytes in the extracted particle stacks. Null during bulk project load. */
	val artifactBytes: Long? = null
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
