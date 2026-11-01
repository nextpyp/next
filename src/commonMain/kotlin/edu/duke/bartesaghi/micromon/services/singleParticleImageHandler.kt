package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleImageHandlerNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleImageHandlerService {

	@KVBindingRoute("node/${SingleParticleImageHandlerNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inRefinements: CommonJobData.DataId, args: SingleParticleImageHandlerArgs): SingleParticleImageHandlerData

	@KVBindingRoute("node/${SingleParticleImageHandlerNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleImageHandlerArgs?): SingleParticleImageHandlerData

	@KVBindingRoute("node/${SingleParticleImageHandlerNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleImageHandlerData

	@KVBindingRoute("node/${SingleParticleImageHandlerNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */
}


@Serializable
data class SingleParticleImageHandlerArgs(
	val values: ArgValuesToml
)

@Serializable
data class SingleParticleImageHandlerData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleImageHandlerArgs>,
	val imageURL: String,
	/** Output box, for example `Size 256 × 256 × 256`, or `7 images, 256 × 256` for a stack. Empty before the map exists. */
	val mapSize: String = "",
	/** Finite density range, for example `Density -0.021 to 1.43`. */
	val densityRange: String = ""
) : JobData {
	fun isImageStack(): Boolean = mapSize.contains("images")

	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
