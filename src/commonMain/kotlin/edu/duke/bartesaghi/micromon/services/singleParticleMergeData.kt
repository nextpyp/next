package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleMergeDataNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleMergeDataService {

	@KVBindingRoute("node/${SingleParticleMergeDataNodeConfig.ID}/import")
	suspend fun import(userId: String, projectId: String, args: SingleParticleMergeDataArgs): SingleParticleMergeDataData

	@KVBindingRoute("node/${SingleParticleMergeDataNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleMergeDataArgs?): SingleParticleMergeDataData

	@KVBindingRoute("node/${SingleParticleMergeDataNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleMergeDataData

	@KVBindingRoute("node/${SingleParticleMergeDataNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */

	/**
	 * state = "$userId,$projectId"
	 * filters: pass exactly one scope — `"sessions"`, or one of `"project"`, `"myProjects"`, `"sharedProjects"` for pre-processing search.
	 */
	@KVBindingRoute("node/${SingleParticleMergeDataNodeConfig.ID}/mergeSourceOptions")
	suspend fun mergeSourceOptions(search: String?, initial: String?, state: String?, filters: String?): List<MergeSourceOption>
}


@Serializable
data class MergeSourceOption(
	val value: String,
	val text: String,
	val numMicrographs: Long? = null,
	val numParticles: Long? = null,
	val numTiltSeries: Long? = null
)


@Serializable
enum class SingleParticleMergeSourceType {
	@SerialName("session")
	Session,
	@SerialName("preprocessing")
	Preprocessing
}


@Serializable
data class SingleParticleMergeDataSource(
	val type: SingleParticleMergeSourceType,
	val id: String,
	val gainReference: String? = null
) {

	fun encode(): String = "${type.name.lowercase()}:$id"

	companion object {

		fun decode(value: String): SingleParticleMergeDataSource {
			val parts = value.split(":", limit = 2)
			if (parts.size != 2) {
				throw IllegalArgumentException("invalid merge source value: $value")
			}
			val type = when (parts[0]) {
				"session" -> SingleParticleMergeSourceType.Session
				"preprocessing" -> SingleParticleMergeSourceType.Preprocessing
				else -> throw IllegalArgumentException("unknown merge source type: ${parts[0]}")
			}
			return SingleParticleMergeDataSource(type, parts[1])
		}
	}
}


@Serializable
class SingleParticleMergeDataData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleMergeDataArgs>,
	val imageUrl: String,
	val numMicrographs: Long,
	val numParticles: Long
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}


@Serializable
data class SingleParticleMergeDataArgs(
	val sources: List<SingleParticleMergeDataSource>,
	val values: ArgValuesToml
)


/** PYP args only; sources are chosen separately in the import/edit dialog. */
@Serializable
data class SingleParticleMergeDataFormArgs(
	val values: ArgValuesToml
)
