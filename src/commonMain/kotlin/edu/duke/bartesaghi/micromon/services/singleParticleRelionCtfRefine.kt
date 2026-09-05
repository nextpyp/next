package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionCtfRefineNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleRelionCtfRefineService {

	@KVBindingRoute("node/${SingleParticleRelionCtfRefineNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inRefinements: CommonJobData.DataId, args: SingleParticleRelionCtfRefineArgs): SingleParticleRelionCtfRefineData

	@KVBindingRoute("node/${SingleParticleRelionCtfRefineNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleRelionCtfRefineArgs?): SingleParticleRelionCtfRefineData

	@KVBindingRoute("node/${SingleParticleRelionCtfRefineNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleRelionCtfRefineData

	@KVBindingRoute("node/${SingleParticleRelionCtfRefineNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String

	companion object {

		fun logfilePdfPath(jobId: String): String =
			"/kv/node/${SingleParticleRelionCtfRefineNodeConfig.ID}/$jobId/relion/CtfRefine/job001/logfile.pdf"

		fun logfileThumbPath(jobId: String, size: ImageSize = ImageSize.Small): String =
			"/kv/node/${SingleParticleRelionCtfRefineNodeConfig.ID}/$jobId/relion/CtfRefine/job001/logfile/${size.id}"
	}
}


@Serializable
data class SingleParticleRelionCtfRefineArgs(
	val values: ArgValuesToml
)


@Serializable
data class SingleParticleRelionCtfRefineData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleRelionCtfRefineArgs>,
	val imageURL: String,
	val jobInfoString: String
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
