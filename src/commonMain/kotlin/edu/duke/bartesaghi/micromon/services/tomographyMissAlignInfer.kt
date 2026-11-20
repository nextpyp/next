package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.TomographyMissAlignInferNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ITomographyMissAlignInferService {

	@KVBindingRoute("node/${TomographyMissAlignInferNodeConfig.ID}/addNode")
	suspend fun addNode(
		userId: String,
		projectId: String,
		inTomograms: CommonJobData.DataId,
		inModel: CommonJobData.DataId?,
		args: TomographyMissAlignInferArgs
	): TomographyMissAlignInferData

	@KVBindingRoute("node/${TomographyMissAlignInferNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographyMissAlignInferArgs?): TomographyMissAlignInferData

	@KVBindingRoute("node/${TomographyMissAlignInferNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographyMissAlignInferData

	@KVBindingRoute("node/${TomographyMissAlignInferNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */
}


@Serializable
data class TomographyMissAlignInferArgs(
	val values: ArgValuesToml,
	val filter: String?,
	val filterCombo: String? = null
)

@Serializable
data class TomographyMissAlignInferData(
	override val common: CommonJobData,
	val args: JobArgs<TomographyMissAlignInferArgs>,
	val imageUrl: String,
	val numTiltSeries: Long
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}