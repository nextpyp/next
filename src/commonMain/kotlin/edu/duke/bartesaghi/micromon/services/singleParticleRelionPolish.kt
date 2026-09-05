package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionPolishNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleRelionPolishService {

	@KVBindingRoute("node/${SingleParticleRelionPolishNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inRefinements: CommonJobData.DataId, args: SingleParticleRelionPolishArgs): SingleParticleRelionPolishData

	@KVBindingRoute("node/${SingleParticleRelionPolishNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleRelionPolishArgs?): SingleParticleRelionPolishData

	@KVBindingRoute("node/${SingleParticleRelionPolishNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleRelionPolishData

	@KVBindingRoute("node/${SingleParticleRelionPolishNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String
}


@Serializable
data class SingleParticleRelionPolishArgs(
	val values: ArgValuesToml
)


@Serializable
data class SingleParticleRelionPolishData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleRelionPolishArgs>,
	val imageURL: String,
	val jobInfoString: String
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
