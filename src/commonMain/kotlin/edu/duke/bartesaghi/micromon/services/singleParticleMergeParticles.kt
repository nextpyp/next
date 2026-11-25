package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleMergeParticlesNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleMergeParticlesService {

	@KVBindingRoute("node/${SingleParticleMergeParticlesNodeConfig.ID}/import")
	suspend fun import(userId: String, projectId: String, args: SingleParticleMergeParticlesArgs): SingleParticleMergeParticlesData

	@KVBindingRoute("node/${SingleParticleMergeParticlesNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleMergeParticlesArgs?): SingleParticleMergeParticlesData

	@KVBindingRoute("node/${SingleParticleMergeParticlesNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleMergeParticlesData

	@KVBindingRoute("node/${SingleParticleMergeParticlesNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */

	/**
	 * state = "$userId,$projectId"
	 * filters: pass exactly one scope — `"sessions"`, or one of `"project"`, `"myProjects"`, `"sharedProjects"` for block search.
	 */
	@KVBindingRoute("node/${SingleParticleMergeParticlesNodeConfig.ID}/mergeSourceOptions")
	suspend fun mergeSourceOptions(search: String?, initial: String?, state: String?, filters: String?): List<MergeSourceOption>
}


@Serializable
enum class SingleParticleMergeParticlesSourceType {
	@SerialName("block")
	Block,
	@SerialName("session")
	Session
}


/** A particle-producing block, or a session (which picks particles during pre-processing). */
@Serializable
data class SingleParticleMergeParticlesSource(
	val id: String,
	val type: SingleParticleMergeParticlesSourceType = SingleParticleMergeParticlesSourceType.Block
) {

	fun encode(): String = "${type.name.lowercase()}:$id"

	companion object {

		fun decode(value: String): SingleParticleMergeParticlesSource {
			val parts = value.split(":", limit = 2)
			if (parts.size != 2) {
				throw IllegalArgumentException("invalid particles source value: $value")
			}
			val type = when (parts[0]) {
				"block" -> SingleParticleMergeParticlesSourceType.Block
				"session" -> SingleParticleMergeParticlesSourceType.Session
				else -> throw IllegalArgumentException("unknown particles source type: ${parts[0]}")
			}
			return SingleParticleMergeParticlesSource(parts[1], type)
		}
	}
}


@Serializable
class SingleParticleMergeParticlesData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleMergeParticlesArgs>,
	val imageUrl: String,
	val numMicrographs: Long,
	val numParticles: Long
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}


@Serializable
data class SingleParticleMergeParticlesArgs(
	val sources: List<SingleParticleMergeParticlesSource>,
	val values: ArgValuesToml
)


/** PYP args only; sources are chosen separately in the import/edit dialog. */
@Serializable
data class SingleParticleMergeParticlesFormArgs(
	val values: ArgValuesToml
)
