package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleDenoisingTrainingNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleDenoisingTrainingService {

	@KVBindingRoute("node/${SingleParticleDenoisingTrainingNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inData: CommonJobData.DataId, args: SingleParticleDenoisingTrainingArgs): SingleParticleDenoisingTrainingData

	@KVBindingRoute("node/${SingleParticleDenoisingTrainingNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleDenoisingTrainingArgs?): SingleParticleDenoisingTrainingData

	@KVBindingRoute("node/${SingleParticleDenoisingTrainingNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleDenoisingTrainingData

	@KVBindingRoute("node/${SingleParticleDenoisingTrainingNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */


	companion object {

		fun trainResultsPath(jobId: String): String =
			"/kv/node/${SingleParticleDenoisingTrainingNodeConfig.ID}/$jobId/train_results"

	}
}


@Serializable
data class SingleParticleDenoisingTrainingArgs(
	val values: ArgValuesToml,
	val filterTable: String? = null,
	val filterPrismpyp: String? = null,
	val filterCombo: String? = null
)

@Serializable
data class SingleParticleDenoisingTrainingData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleDenoisingTrainingArgs>,
	val imageUrl: String
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
