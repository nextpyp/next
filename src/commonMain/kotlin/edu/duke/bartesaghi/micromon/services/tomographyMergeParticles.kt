package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.TomographyMergeParticlesNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable


@KVService
interface ITomographyMergeParticlesService {

	@KVBindingRoute("node/${TomographyMergeParticlesNodeConfig.ID}/import")
	suspend fun import(userId: String, projectId: String, args: TomographyMergeParticlesArgs): TomographyMergeParticlesData

	@KVBindingRoute("node/${TomographyMergeParticlesNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographyMergeParticlesArgs?): TomographyMergeParticlesData

	@KVBindingRoute("node/${TomographyMergeParticlesNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographyMergeParticlesData

	@KVBindingRoute("node/${TomographyMergeParticlesNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */

	/**
	 * state = "$userId,$projectId"
	 * filters: pass exactly one scope — `"sessions"`, or one of `"project"`, `"myProjects"`, `"sharedProjects"` for block search.
	 */
	@KVBindingRoute("node/${TomographyMergeParticlesNodeConfig.ID}/mergeSourceOptions")
	suspend fun mergeSourceOptions(search: String?, initial: String?, state: String?, filters: String?): List<MergeSourceOption>
}


@Serializable
enum class TomographyMergeParticlesSourceType {
	@SerialName("block")
	Block,
	@SerialName("session")
	Session
}


/** A particle-producing block, or a session (which picks particles during pre-processing). */
@Serializable
data class TomographyMergeParticlesSource(
	val id: String,
	val type: TomographyMergeParticlesSourceType = TomographyMergeParticlesSourceType.Block
) {

	fun encode(): String = "${type.name.lowercase()}:$id"

	companion object {

		fun decode(value: String): TomographyMergeParticlesSource {
			val parts = value.split(":", limit = 2)
			if (parts.size != 2) {
				throw IllegalArgumentException("invalid particles source value: $value")
			}
			val type = when (parts[0]) {
				"block" -> TomographyMergeParticlesSourceType.Block
				"session" -> TomographyMergeParticlesSourceType.Session
				else -> throw IllegalArgumentException("unknown particles source type: ${parts[0]}")
			}
			return TomographyMergeParticlesSource(parts[1], type)
		}
	}
}


@Serializable
class TomographyMergeParticlesData(
	override val common: CommonJobData,
	val args: JobArgs<TomographyMergeParticlesArgs>,
	val imageUrl: String,
	val numTiltSeries: Long,
	val numParticles: Long
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}


@Serializable
data class TomographyMergeParticlesArgs(
	val sources: List<TomographyMergeParticlesSource>,
	val values: ArgValuesToml
)


/** PYP args only; sources are chosen separately in the import/edit dialog. */
@Serializable
data class TomographyMergeParticlesFormArgs(
	val values: ArgValuesToml
)
