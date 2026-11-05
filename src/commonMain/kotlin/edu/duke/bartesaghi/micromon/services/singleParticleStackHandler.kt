package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleStackHandlerNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleStackHandlerService {

	@KVBindingRoute("node/${SingleParticleStackHandlerNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inRefinements: CommonJobData.DataId, args: SingleParticleStackHandlerArgs): SingleParticleStackHandlerData

	@KVBindingRoute("node/${SingleParticleStackHandlerNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleStackHandlerArgs?): SingleParticleStackHandlerData

	@KVBindingRoute("node/${SingleParticleStackHandlerNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleStackHandlerData

	@KVBindingRoute("node/${SingleParticleStackHandlerNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */
}


@Serializable
data class SingleParticleStackHandlerArgs(
	val values: ArgValuesToml
)

@Serializable
data class SingleParticleStackHandlerData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleStackHandlerArgs>,
	val imageURL: String,
	/** Output box, for example `7 images, 256 × 256`. Empty before the stack exists. */
	val mapSize: String = "",
	/** Finite density range, for example `Density -0.021 to 1.43`. */
	val densityRange: String = ""
) : JobData {
	fun isImageStack(): Boolean = mapSize.contains("images")

	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
