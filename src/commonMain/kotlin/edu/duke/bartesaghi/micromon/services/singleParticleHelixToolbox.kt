package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleHelixToolboxNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleHelixToolboxService {

	@KVBindingRoute("node/${SingleParticleHelixToolboxNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inRefinements: CommonJobData.DataId, args: SingleParticleHelixToolboxArgs): SingleParticleHelixToolboxData

	@KVBindingRoute("node/${SingleParticleHelixToolboxNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleHelixToolboxArgs?): SingleParticleHelixToolboxData

	@KVBindingRoute("node/${SingleParticleHelixToolboxNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleHelixToolboxData

	@KVBindingRoute("node/${SingleParticleHelixToolboxNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */
}


@Serializable
data class SingleParticleHelixToolboxArgs(
	val values: ArgValuesToml
)

@Serializable
data class SingleParticleHelixToolboxData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleHelixToolboxArgs>,
	val imageURL: String,
	/** Output box, for example `Size 256 × 256 × 256`. Empty before the map exists. */
	val mapSize: String = "",
	/** Finite density range, for example `Density -0.021 to 1.43`. */
	val densityRange: String = "",
	/** Applied or refined helical parameters, for example `Rise 1.408 Å, twist 22.03°`. */
	val helicalSymmetry: String = ""
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
