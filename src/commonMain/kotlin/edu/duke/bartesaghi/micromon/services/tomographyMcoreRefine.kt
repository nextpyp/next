package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.TomographyMcoreRefineNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ITomographyMcoreRefineService {

	@KVBindingRoute("node/${TomographyMcoreRefineNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inMovieRefinements: CommonJobData.DataId, args: TomographyMcoreRefineArgs): TomographyMcoreRefineData

	@KVBindingRoute("node/${TomographyMcoreRefineNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographyMcoreRefineArgs?): TomographyMcoreRefineData

	@KVBindingRoute("node/${TomographyMcoreRefineNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographyMcoreRefineData

	@KVBindingRoute("node/${TomographyMcoreRefineNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String
}


@Serializable
data class TomographyMcoreRefineArgs(
	val values: ArgValuesToml,
	val filter: String?,
	val filterCombo: String? = null
)


@Serializable
data class TomographyMcoreRefineData(
	override val common: CommonJobData,
	val args: JobArgs<TomographyMcoreRefineArgs>,
	val imageURL: String,
	val jobInfoString: String
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
