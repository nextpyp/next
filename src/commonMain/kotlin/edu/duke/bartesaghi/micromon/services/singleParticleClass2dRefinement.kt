package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleClass2dRefinementNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleClass2dRefinementService {

	@KVBindingRoute("node/${SingleParticleClass2dRefinementNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inRefinement: CommonJobData.DataId, args: SingleParticleClass2dRefinementArgs): SingleParticleClass2dRefinementData

	@KVBindingRoute("node/${SingleParticleClass2dRefinementNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleClass2dRefinementArgs?): SingleParticleClass2dRefinementData

	@KVBindingRoute("node/${SingleParticleClass2dRefinementNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleClass2dRefinementData

	@KVBindingRoute("node/${SingleParticleClass2dRefinementNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */

	@KVBindingRoute("node/${SingleParticleClass2dRefinementNodeConfig.ID}/getTwoDClasses")
	suspend fun getTwoDClasses(jobId: String): List<TwoDClassesData>

	companion object {

		fun logfilePdfPath(jobId: String, splitIndex: Int? = null): String =
			if (splitIndex == null) {
				"/kv/node/${SingleParticleClass2dRefinementNodeConfig.ID}/$jobId/relion/logfile.pdf"
			} else {
				"/kv/node/${SingleParticleClass2dRefinementNodeConfig.ID}/$jobId/relion/Select/split$splitIndex/logfile.pdf"
			}
	}
}

@Serializable
data class SingleParticleClass2dRefinementArgs(
	val values: ArgValuesToml,
	/** Table (micrograph-based) filter name; use Table dropdown. */
	val filterTable: String? = null,
	/** PrismPyp (class-based) filter name; use prismpyp dropdown. */
	val filterPrismpyp: String? = null
)

@Serializable
data class SingleParticleClass2dRefinementData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleClass2dRefinementArgs>,
	val imageURL: String,
	val numClasses: Long,
	/** Null while the project-wide load has no stored count. */
	val numParticles: Long? = null
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
