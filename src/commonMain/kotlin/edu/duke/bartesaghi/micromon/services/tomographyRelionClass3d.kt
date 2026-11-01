package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.TomographyRelionClass3dNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ITomographyRelionClass3dService {

	@KVBindingRoute("node/${TomographyRelionClass3dNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inMovieRefinement: CommonJobData.DataId, args: TomographyRelionClass3dArgs): TomographyRelionClass3dData

	@KVBindingRoute("node/${TomographyRelionClass3dNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographyRelionClass3dArgs?): TomographyRelionClass3dData

	@KVBindingRoute("node/${TomographyRelionClass3dNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographyRelionClass3dData

	@KVBindingRoute("node/${TomographyRelionClass3dNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String
}


@Serializable
data class TomographyRelionClass3dArgs(
	val values: ArgValuesToml,
	val filter: String?,
	val filterCombo: String? = null
)

@Serializable
data class TomographyRelionClass3dData(
	override val common: CommonJobData,
	val args: JobArgs<TomographyRelionClass3dArgs>,
	val imageURL: String,
	val jobInfoString: String
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
