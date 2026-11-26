package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleMcoreRefineNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleMcoreRefineService {

	@KVBindingRoute("node/${SingleParticleMcoreRefineNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inRefinements: CommonJobData.DataId, args: SingleParticleMcoreRefineArgs): SingleParticleMcoreRefineData

	@KVBindingRoute("node/${SingleParticleMcoreRefineNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleMcoreRefineArgs?): SingleParticleMcoreRefineData

	@KVBindingRoute("node/${SingleParticleMcoreRefineNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleMcoreRefineData

	@KVBindingRoute("node/${SingleParticleMcoreRefineNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String
}


@Serializable
data class SingleParticleMcoreRefineArgs(
	val values: ArgValuesToml,
	val filter: String?,
	val filterCombo: String? = null
)


@Serializable
data class SingleParticleMcoreRefineData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleMcoreRefineArgs>,
	val imageURL: String,
	val jobInfoString: String
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
