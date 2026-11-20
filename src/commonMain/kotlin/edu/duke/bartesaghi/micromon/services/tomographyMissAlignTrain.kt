package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.TomographyMissAlignTrainNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ITomographyMissAlignTrainService {

	@KVBindingRoute("node/${TomographyMissAlignTrainNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inTomograms: CommonJobData.DataId, args: TomographyMissAlignTrainArgs): TomographyMissAlignTrainData

	@KVBindingRoute("node/${TomographyMissAlignTrainNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographyMissAlignTrainArgs?): TomographyMissAlignTrainData

	@KVBindingRoute("node/${TomographyMissAlignTrainNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographyMissAlignTrainData

	@KVBindingRoute("node/${TomographyMissAlignTrainNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */


	companion object {

		fun trainResultsPath(jobId: String): String =
			"/kv/node/${TomographyMissAlignTrainNodeConfig.ID}/$jobId/train_results"
	}
}


@Serializable
data class TomographyMissAlignTrainArgs(
	val values: ArgValuesToml,
	val filter: String?,
	val filterCombo: String? = null
)

@Serializable
data class TomographyMissAlignTrainData(
	override val common: CommonJobData,
	val args: JobArgs<TomographyMissAlignTrainArgs>,
	val imageUrl: String
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}