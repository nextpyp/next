package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticlePrismPypNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticlePrismPypService {

	@KVBindingRoute("node/${SingleParticlePrismPypNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inData: CommonJobData.DataId, args: SingleParticlePrismPypArgs): SingleParticlePrismPypData

	@KVBindingRoute("node/${SingleParticlePrismPypNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticlePrismPypArgs?): SingleParticlePrismPypData

	@KVBindingRoute("node/${SingleParticlePrismPypNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticlePrismPypData

	@KVBindingRoute("node/${SingleParticlePrismPypNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */
}


@Serializable
data class SingleParticlePrismPypArgs(
	val values: ArgValuesToml,
	val filterTable: String? = null,
	val filterCombo: String? = null
)

@Serializable
data class SingleParticlePrismPypData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticlePrismPypArgs>,
	val imageUrl: String,
	val numMicrographs: Long
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
