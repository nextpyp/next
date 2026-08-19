package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleHelixInimodel2dNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleHelixInimodel2dService {

	@KVBindingRoute("node/${SingleParticleHelixInimodel2dNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inRefinements: CommonJobData.DataId, args: SingleParticleHelixInimodel2dArgs): SingleParticleHelixInimodel2dData

	@KVBindingRoute("node/${SingleParticleHelixInimodel2dNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleHelixInimodel2dArgs?): SingleParticleHelixInimodel2dData

	@KVBindingRoute("node/${SingleParticleHelixInimodel2dNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleHelixInimodel2dData

	@KVBindingRoute("node/${SingleParticleHelixInimodel2dNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String
}


@Serializable
data class SingleParticleHelixInimodel2dArgs(
	val values: ArgValuesToml
)


@Serializable
data class SingleParticleHelixInimodel2dData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleHelixInimodel2dArgs>,
	val imageURL: String,
	val jobInfoString: String
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
