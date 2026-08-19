package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionRefinementNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleRelionRefinementService {

	@KVBindingRoute("node/${SingleParticleRelionRefinementNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inRefinement: CommonJobData.DataId, args: SingleParticleRelionRefinementArgs): SingleParticleRelionRefinementData

	@KVBindingRoute("node/${SingleParticleRelionRefinementNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleRelionRefinementArgs?): SingleParticleRelionRefinementData

	@KVBindingRoute("node/${SingleParticleRelionRefinementNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleRelionRefinementData

	@KVBindingRoute("node/${SingleParticleRelionRefinementNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String
}


@Serializable
data class SingleParticleRelionRefinementArgs(
	val values: ArgValuesToml
)


@Serializable
data class SingleParticleRelionRefinementData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleRelionRefinementArgs>,
	val imageURL: String,
	val jobInfoString: String
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
