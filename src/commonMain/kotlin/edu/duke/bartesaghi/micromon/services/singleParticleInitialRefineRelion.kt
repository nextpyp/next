package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleInitialRefineRelionNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleInitialRefineRelionService {

	@KVBindingRoute("node/${SingleParticleInitialRefineRelionNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inRefinement: CommonJobData.DataId, args: SingleParticleInitialRefineRelionArgs): SingleParticleInitialRefineRelionData

	@KVBindingRoute("node/${SingleParticleInitialRefineRelionNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleInitialRefineRelionArgs?): SingleParticleInitialRefineRelionData

	@KVBindingRoute("node/${SingleParticleInitialRefineRelionNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleInitialRefineRelionData

	@KVBindingRoute("node/${SingleParticleInitialRefineRelionNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String
}


@Serializable
data class SingleParticleInitialRefineRelionArgs(
	val values: ArgValuesToml
)


@Serializable
data class SingleParticleInitialRefineRelionData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleInitialRefineRelionArgs>,
	val imageURL: String,
	val jobInfoString: String
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
