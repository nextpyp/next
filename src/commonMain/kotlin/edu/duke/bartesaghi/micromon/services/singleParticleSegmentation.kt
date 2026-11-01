package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleSegmentationNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleSegmentationService {

	@KVBindingRoute("node/${SingleParticleSegmentationNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inData: CommonJobData.DataId, args: SingleParticleSegmentationArgs): SingleParticleSegmentationData

	@KVBindingRoute("node/${SingleParticleSegmentationNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleSegmentationArgs?): SingleParticleSegmentationData

	@KVBindingRoute("node/${SingleParticleSegmentationNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleSegmentationData

	@KVBindingRoute("node/${SingleParticleSegmentationNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */
}


@Serializable
data class SingleParticleSegmentationArgs(
	val values: ArgValuesToml,
	val filterTable: String? = null,
	val filterPrismpyp: String? = null,
	val filterCombo: String? = null
)

@Serializable
data class SingleParticleSegmentationData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleSegmentationArgs>,
	val imageUrl: String,
	val numMicrographs: Long
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
