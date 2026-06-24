package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleParticlesTrainNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleParticlesTrainService {

	@KVBindingRoute("node/${SingleParticleParticlesTrainNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inData: CommonJobData.DataId, args: SingleParticleParticlesTrainArgs): SingleParticleParticlesTrainData

	@KVBindingRoute("node/${SingleParticleParticlesTrainNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleParticlesTrainArgs?): SingleParticleParticlesTrainData

	@KVBindingRoute("node/${SingleParticleParticlesTrainNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleParticlesTrainData

	@KVBindingRoute("node/${SingleParticleParticlesTrainNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */

	companion object {

		fun resultsPath(jobId: String): String =
			"/kv/node/${SingleParticleParticlesTrainNodeConfig.ID}/$jobId/results"
	}
}


@Serializable
data class SingleParticleParticlesTrainArgs(
	val values: ArgValuesToml,
	val particlesName: String?
)

@Serializable
data class SingleParticleParticlesTrainData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleParticlesTrainArgs>,
	val imageUrl: String
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
