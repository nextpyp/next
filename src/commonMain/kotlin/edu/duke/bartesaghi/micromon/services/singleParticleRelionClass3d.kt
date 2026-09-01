package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionClass3dNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleRelionClass3dService {

	@KVBindingRoute("node/${SingleParticleRelionClass3dNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inRefinement: CommonJobData.DataId, args: SingleParticleRelionClass3dArgs): SingleParticleRelionClass3dData

	@KVBindingRoute("node/${SingleParticleRelionClass3dNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleRelionClass3dArgs?): SingleParticleRelionClass3dData

	@KVBindingRoute("node/${SingleParticleRelionClass3dNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleRelionClass3dData

	@KVBindingRoute("node/${SingleParticleRelionClass3dNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String
}


@Serializable
data class SingleParticleRelionClass3dArgs(
	val values: ArgValuesToml
)


@Serializable
data class SingleParticleRelionClass3dData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleRelionClass3dArgs>,
	val imageURL: String,
	val jobInfoString: String
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
