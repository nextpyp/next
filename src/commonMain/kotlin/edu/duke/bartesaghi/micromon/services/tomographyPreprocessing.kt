package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.TomographyPreprocessingNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.ImageDims
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ITomographyPreprocessingService {

	@KVBindingRoute("node/${TomographyPreprocessingNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inTiltSeries: CommonJobData.DataId, args: TomographyPreprocessingArgs): TomographyPreprocessingData

	@KVBindingRoute("node/${TomographyPreprocessingNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographyPreprocessingArgs?): TomographyPreprocessingData

	@KVBindingRoute("node/${TomographyPreprocessingNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographyPreprocessingData

	@KVBindingRoute("node/${TomographyPreprocessingNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */
}


@Serializable
data class TomographyPreprocessingArgs(
	val values: ArgValuesToml,
	val tomolist: String?
)

@Serializable
data class TomographyPreprocessingData(
	override val common: CommonJobData,
	val args: JobArgs<TomographyPreprocessingArgs>,
	val imageUrl: String,
	val numTiltSeries: Long,
	val numParticles: Long
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}


@Serializable
data class TiltSeriesData(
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
	/** used only by older combined preprocessing blocks */
	val numAutoVirions: Int,
	override val imageDims: ImageDims,
	/**
	 * PYP's `data.bin` (extra downsample applied on web export).
	 * Only used to scale the values shown by the scale bar and measure tool;
	 * never folded into [imageDims] itself.
	 */
	val dataBin: Long = 1,
	/** MissAlign (infer) only: per-iteration optimization loss; null for every other block. */
	val missAlignLoss: MissAlignLoss? = null
) : PreprocessingData {

	/** [imageDims] with [dataBin] applied — for scale bar / measure tool display only. */
	fun imageDimsForMeasure(): ImageDims =
		imageDims.withDataBinApplied(dataBin)

	/** Side view [imageDims] with [dataBin] applied — for scale bar / measure tool display only. */
	fun sideViewDimsForMeasure(): ImageDims =
		imageDimsForMeasure().sideViewDims()

	fun imageUrl(job: JobData, imageSize: ImageSize): String =
		"/kv/jobs/${job.jobId}/data/$id/image/${imageSize.id}"

	/**
	 * Query string for session image URLs. A daemon restart reprocesses tilt series under the same id,
	 * and browsers reuse an in-page image for an unchanged URL without revalidating it.
	 */
	val sessionUrlVersion: String get() = "?v=$timestamp"

	fun imageUrl(session: SessionData, imageSize: ImageSize): String =
		"/kv/sessions/${session.sessionId}/data/$id/image/${imageSize.id}$sessionUrlVersion"

	fun denoisedUrl(job: JobData, size: ImageSize): String =
		denoisedUrl(job.jobId, size)

	/** Denoised WebP thumbnails for tilt series `[id]` on a specific job workspace (often the upstream producer). */
	fun denoisedUrl(jobId: String, imageSize: ImageSize): String =
		"/kv/jobs/$jobId/data/$id/denoised/${imageSize.id}"

	fun segmentedUrl(job: JobData, size: ImageSize): String =
		"/kv/jobs/${job.jobId}/data/$id/segmented/${size.id}"

	fun ctffindUrl(job: JobData, size: ImageSize): String =
		"/kv/jobs/${job.jobId}/data/$id/ctffind/${size.id}"

	fun ctffindUrl(session: SessionData, size: ImageSize): String =
		"/kv/sessions/${session.sessionId}/data/$id/ctffind/${size.id}$sessionUrlVersion"
}


/**
 * MissAlign's optimization loss for one tilt series, as reported by pyp.
 *
 * Every iteration uses its own model checkpoint and binning, so absolute losses are
 * not comparable across iterations; [improvement] sums how much each iteration lowered
 * its own loss (positive = lower loss).
 */
@Serializable
data class MissAlignLoss(
	val improvement: Double,
	val finalLoss: Double,
	val steps: Int,
	val iterations: List<MissAlignLossIteration>
)

@Serializable
data class MissAlignLossIteration(
	val iteration: Int,
	val label: String,
	val initialLoss: Double,
	val finalLoss: Double,
	val steps: Int
)


@Serializable
data class DriftMetadata(
	val tilts: List<Double>,
	val drifts: List<List<DriftXY>>,
	val ctfValues: List<CtfTiltValues>,
	val ctfProfiles: List<AvgRotData>,
	val tiltAxisAngle: Double
)

@Serializable
data class DriftXY(
	val x: Double,
	val y: Double
)

@Serializable
data class CtfTiltValues(
	val index: Int,
	val defocus1: Double,
	val defocus2: Double,
	val astigmatism: Double,
	val cc: Double,
	val resolution: Double
)


@Serializable
enum class TiltSeriesProp(
	override val label: String
) : PreprocessingDataProperty {

	// TODO: how are these different from micrographs??
	Time("Time"),
	CCC("CTF Score"),
	CCCC("Est. Resolution"),
	Defocus1("Defocus 1"),
	Defocus2("Defocus 2"),
	AngleAstig("Angast"),
	AverageMotion("Average Motion (pixels)"),
	MaxMotion("Max Motion (pixels)"),
	NumParticles("Particles"),
	MissAlignImprovement("MissAlign Loss Decrease"),
	MissAlignFinalLoss("MissAlign Final Loss"),
	MissAlignSteps("MissAlign Steps");

	override val id = "tiltSeries/${name.lowercase()}"

	companion object {

		operator fun get(id: String) =
			values()
				.find { it.id == id }
				?: throw NoSuchElementException("no tilt series property with id $id")

		/** Columns for Table view: no Time, Defocus1/Defocus2 replaced by MeanDefocus. */
		val tableColumns: List<TiltSeriesProp> = listOf(
			CCC, Defocus1, Defocus2, AngleAstig, AverageMotion, MaxMotion, NumParticles
		)

		/** Only meaningful for MissAlign (infer); null on every other block's tilt series. */
		val missAlignColumns: List<TiltSeriesProp> = listOf(
			MissAlignImprovement, MissAlignFinalLoss, MissAlignSteps
		)

		/** Table/scatter columns for the MissAlign (infer) block. */
		val missAlignTableColumns: List<TiltSeriesProp> = tableColumns + missAlignColumns
	}
}
