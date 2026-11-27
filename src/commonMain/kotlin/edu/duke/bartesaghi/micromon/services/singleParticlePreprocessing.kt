package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticlePreprocessingNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.ImageDims
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticlePreprocessingService {

	@KVBindingRoute("node/${SingleParticlePreprocessingNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inMovies: CommonJobData.DataId, args: SingleParticlePreprocessingArgs): SingleParticlePreprocessingData

	@KVBindingRoute("node/${SingleParticlePreprocessingNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticlePreprocessingArgs?): SingleParticlePreprocessingData

	@KVBindingRoute("node/${SingleParticlePreprocessingNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticlePreprocessingData

	@KVBindingRoute("node/${SingleParticlePreprocessingNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */

	companion object {

		fun prismpypDataPath(jobId: String): String =
			"/kv/jobs/$jobId/prismpyp/data"

		fun prismpypUploadPath(jobId: String, space: String): String =
			"/kv/jobs/$jobId/prismpyp/$space/upload_micrographs"
	}
}


@Serializable
data class SingleParticlePreprocessingArgs(
	val values: ArgValuesToml,
	val particlesName: String?
)

@Serializable
data class SingleParticlePreprocessingData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticlePreprocessingArgs>,
	val imageUrl: String,
	val numMicrographs: Long,
	val numParticles: Long
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}

@Serializable
data class MicrographMetadata(
	override val id: String,
	override val timestamp: Long,
	override val ccc: Double,
	override val cccc: Double,
	override val defocus1: Double,
	override val defocus2: Double,
	override val angleAstig: Double,
	override val averageMotion: Double,
	override val maxMotion: Double,
	override val numAutoParticles: Int,
	override val imageDims: ImageDims
) : PreprocessingData {

	fun imageUrl(job: JobData, size: ImageSize): String =
		imageUrl(job.jobId, size)

	/** Micrograph image (e.g. an upstream producer job) for this datum on a specific job workspace. */
	fun imageUrl(jobId: String, size: ImageSize): String =
		"/kv/jobs/$jobId/data/$id/image/${size.id}"

	// NOTE: session URLs carry ?v=timestamp: a daemon restart reprocesses micrographs under the same id,
	//       and browsers reuse an in-page image for an unchanged URL without revalidating it
	fun imageUrl(session: SessionData, size: ImageSize): String =
		"/kv/sessions/${session.sessionId}/data/$id/image/${size.id}?v=$timestamp"

	/** First half micrograph (`_half1.webp`), generated when `movie_generate_halves` is enabled. */
	fun imageUrlHalf1(job: JobData, size: ImageSize): String =
		"/kv/jobs/${job.jobId}/data/$id/imageHalf1/${size.id}"

	/** Second half micrograph (`_half2.webp`), generated when `movie_generate_halves` is enabled. */
	fun imageUrlHalf2(job: JobData, size: ImageSize): String =
		"/kv/jobs/${job.jobId}/data/$id/imageHalf2/${size.id}"

	fun denoisedUrl(job: JobData, size: ImageSize): String =
		denoisedUrl(job.jobId, size)

	/** Denoised micrograph (`_den.webp`) for this datum on a specific job workspace. */
	fun denoisedUrl(jobId: String, size: ImageSize): String =
		"/kv/jobs/$jobId/data/$id/denoised/${size.id}"

	fun ctffindUrl(job: JobData, size: ImageSize): String =
		"/kv/jobs/${job.jobId}/data/$id/ctffind/${size.id}"

	fun ctffindUrl(session: SessionData, size: ImageSize): String =
		"/kv/sessions/${session.sessionId}/data/$id/ctffind/${size.id}?v=$timestamp"

	fun segmentedImageUrl(job: JobData, size: ImageSize): String =
		"/kv/jobs/${job.jobId}/data/$id/segmented/${size.id}"

	fun amyloidImageUrl(job: JobData, size: ImageSize): String =
		"/kv/jobs/${job.jobId}/data/$id/amyloid/${size.id}"

	fun amyloidImageUrl(session: SessionData, size: ImageSize): String =
		"/kv/sessions/${session.sessionId}/data/$id/amyloid/${size.id}?v=$timestamp"
}

@Serializable
data class AvgRotData(
	val spatialFreq: List<Double>,
	val avgRot: List<Double>,
	val ctfFit: List<Double>,
	val crossCorrelation: List<Double>,
	val minRes: Double
)

@Serializable
data class MotionData(
	val x: List<Double>,
	val y: List<Double>
)


@Serializable
enum class MicrographProp(
	override val label: String
) : PreprocessingDataProperty {

	Time("Time"),
	CCC("CTF Fit"),
	CCCC("Est. Resolution"),
	Defocus1("Defocus 1"),
	Defocus2("Defocus 2"),
	AngleAstig("Angast"),
	AverageMotion("Average Motion"),
	MaxMotion("Max Motion"),
	NumParticles("Particles");

	override val id = "micrograph/${name.lowercase()}"

	companion object {

		operator fun get(id: String) =
			values()
				.find { it.id == id }
				?: throw NoSuchElementException("no micrograph property with id $id")

			/** Properties available in the Table filter dropdown (Time omitted). */
			val filterProps: List<MicrographProp> = values().filter { it != Time }

			/** Columns for Table view: no Time, Defocus1/Defocus2 replaced by MeanDefocus. */
			val tableColumns: List<MicrographProp> = listOf(
				CCC, CCCC, Defocus1, Defocus2, AngleAstig, AverageMotion, MaxMotion, NumParticles
			)
	}
}


@Serializable
data class TwoDClassData(
	val classNum: Int,
	val numParticles: Int,
	val metadata: Map<String, Double> = emptyMap(),
	val classScore: Double? = null
) {
	companion object {
		const val DEFAULT_METADATA_LABEL = "rlnEstimatedResolution"
	}
}

@Serializable
data class TwoDClassesData(
	val ownerId: String,
	val twoDClassesId: String,
	val created: Long,
	val classes: List<TwoDClassData> = emptyList(),
	val metadataLabels: List<String> = emptyList(),
	val splitIndex: Int? = null
) {

	fun resolvedSplitIndex(): Int? =
		splitIndex ?: Class2dSplitIds.parseSplitIndex(twoDClassesId)

	fun imageUrlSession(imageSize: ImageSize): String =
		"/kv/sessions/$ownerId/2dClasses/$twoDClassesId/image/${imageSize.id}"

	fun classImageUrlSession(classNum: Int, imageSize: ImageSize): String =
		"/kv/sessions/$ownerId/2dClasses/$twoDClassesId/class/$classNum/image/${imageSize.id}"

	fun imageUrlJob(imageSize: ImageSize): String =
		"/kv/jobs/$ownerId/2dClasses/$twoDClassesId/image/${imageSize.id}"

	fun classImageUrlJob(classNum: Int, imageSize: ImageSize): String =
		"/kv/jobs/$ownerId/2dClasses/$twoDClassesId/class/$classNum/image/${imageSize.id}?v=3"
}

object Class2dSplitIds {
	private val prefix = Regex("""^split(\d+)_""")
	private val splitDir = Regex("""(?:^|/)split(\d+)(?:/|$)""")
	private val iteration = Regex("""run_it(\d+)""")

	fun parseSplitIndex(twoDClassesId: String): Int? =
		prefix.find(twoDClassesId)?.groupValues?.get(1)?.toIntOrNull()

	fun fileStem(twoDClassesId: String): String =
		twoDClassesId.replace(prefix, "")

	/**
	 * Strip a trailing `_classes` so live-publish ids (`run_it012_classes`) match
	 * disk webp stems (`run_it012`).
	 */
	fun normalizeStem(classesId: String): String {
		val split = parseSplitIndex(classesId)
		val stem = fileStem(classesId).removeSuffix("_classes")
		return if (split != null) "split${split}_$stem" else stem
	}

	/** Relion iteration in `run_itNNN`, ignoring file mtime. Null when the id is not an iteration. */
	fun iterationNumber(twoDClassesId: String): Int? =
		iteration.find(fileStem(twoDClassesId))?.groupValues?.get(1)?.toIntOrNull()

	/** Split folder in a Class2D image path, e.g. `.../Class2D/split2/run_it200_classes.webp`. */
	fun splitIndexFromPath(path: String?): Int? {
		if (path.isNullOrBlank()) {
			return null
		}
		return splitDir.find(path.replace('\\', '/'))?.groupValues?.get(1)?.toIntOrNull()
	}

	/**
	 * VDAM split jobs publish every subset as `run_itNNN`. Keep each subset under
	 * its own id so the 2D classification tabs can tell them apart.
	 */
	fun storageId(classesId: String, imageFile: String?): String {
		val normalized = normalizeStem(classesId)
		if (parseSplitIndex(normalized) != null) {
			return normalized
		}
		val split = splitIndexFromPath(imageFile) ?: return normalized
		return "split${split}_$normalized"
	}
}
