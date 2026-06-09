package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.TomographyMergeDataNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable


@KVService
interface ITomographyMergeDataService {

	@KVBindingRoute("node/${TomographyMergeDataNodeConfig.ID}/import")
	suspend fun import(userId: String, projectId: String, args: TomographyMergeDataArgs): TomographyMergeDataData

	@KVBindingRoute("node/${TomographyMergeDataNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographyMergeDataArgs?): TomographyMergeDataData

	@KVBindingRoute("node/${TomographyMergeDataNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographyMergeDataData

	@KVBindingRoute("node/${TomographyMergeDataNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */

	/**
	 * state = "$userId,$projectId"
	 * filters: pass exactly one scope — `"sessions"`, or one of `"project"`, `"myProjects"`, `"sharedProjects"` for pre-processing search.
	 */
	@KVBindingRoute("node/${TomographyMergeDataNodeConfig.ID}/mergeSourceOptions")
	suspend fun mergeSourceOptions(search: String?, initial: String?, state: String?, filters: String?): List<MergeSourceOption>
}


@Serializable
enum class TomographyMergeSourceType {
	@SerialName("session")
	Session,
	@SerialName("preprocessing")
	Preprocessing
}


@Serializable
data class TomographyMergeDataSource(
	val type: TomographyMergeSourceType,
	val id: String,
	val gainReference: String? = null
) {

	fun encode(): String = "${type.name.lowercase()}:$id"

	companion object {

		fun decode(value: String): TomographyMergeDataSource {
			val parts = value.split(":", limit = 2)
			if (parts.size != 2) {
				throw IllegalArgumentException("invalid merge source value: $value")
			}
			val type = when (parts[0]) {
				"session" -> TomographyMergeSourceType.Session
				"preprocessing" -> TomographyMergeSourceType.Preprocessing
				else -> throw IllegalArgumentException("unknown merge source type: ${parts[0]}")
			}
			return TomographyMergeDataSource(type, parts[1])
		}
	}
}


@Serializable
class TomographyMergeDataData(
	override val common: CommonJobData,
	val args: JobArgs<TomographyMergeDataArgs>,
	val imageUrl: String,
	val numTiltSeries: Long,
	val numParticles: Long
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}


@Serializable
data class TomographyMergeDataArgs(
	val sources: List<TomographyMergeDataSource>,
	val values: ArgValuesToml
)


/** PYP args only; sources are chosen separately in the import/edit dialog. */
@Serializable
data class TomographyMergeDataFormArgs(
	val values: ArgValuesToml
)
