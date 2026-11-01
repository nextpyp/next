package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.TomographyInitialRefineRelionNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ITomographyInitialRefineRelionService {

	@KVBindingRoute("node/${TomographyInitialRefineRelionNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inMovieRefinement: CommonJobData.DataId, args: TomographyInitialRefineRelionArgs): TomographyInitialRefineRelionData

	@KVBindingRoute("node/${TomographyInitialRefineRelionNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographyInitialRefineRelionArgs?): TomographyInitialRefineRelionData

	@KVBindingRoute("node/${TomographyInitialRefineRelionNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographyInitialRefineRelionData

	@KVBindingRoute("node/${TomographyInitialRefineRelionNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String
}


@Serializable
data class TomographyInitialRefineRelionArgs(
	val values: ArgValuesToml,
	val filter: String?,
	val filterCombo: String? = null
)


@Serializable
data class TomographyInitialRefineRelionData(
	override val common: CommonJobData,
	val args: JobArgs<TomographyInitialRefineRelionArgs>,
	val imageURL: String,
	val jobInfoString: String
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
