package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleDenoisingEvalNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleDenoisingEvalService {

	@KVBindingRoute("node/${SingleParticleDenoisingEvalNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inData: CommonJobData.DataId, args: SingleParticleDenoisingEvalArgs): SingleParticleDenoisingEvalData

	@KVBindingRoute("node/${SingleParticleDenoisingEvalNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleDenoisingEvalArgs?): SingleParticleDenoisingEvalData

	@KVBindingRoute("node/${SingleParticleDenoisingEvalNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleDenoisingEvalData

	@KVBindingRoute("node/${SingleParticleDenoisingEvalNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */
}


@Serializable
data class SingleParticleDenoisingEvalArgs(
	val values: ArgValuesToml,
	val filterTable: String? = null,
	val filterPrismpyp: String? = null,
	val filterCombo: String? = null
)

@Serializable
data class SingleParticleDenoisingEvalData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleDenoisingEvalArgs>,
	val imageUrl: String,
	val numMicrographs: Long
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
