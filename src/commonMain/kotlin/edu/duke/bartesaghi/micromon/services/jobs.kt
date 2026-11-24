package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.pyp.*
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt


@KVService
@ExportService("Jobs")
interface IJobsService {

	@KVBindingRoute("jobs/micrograph")
	suspend fun getMicrograph(jobId: String, micrographId: String): MicrographMetadata

	@KVBindingRoute("jobs/tiltSeries")
	suspend fun getTiltSeries(jobId: String, tiltSeriesId: String): TiltSeriesData

	/**
	 * CTF fit (rotational average and estimates) for one micrograph or tilt-series in a block.
	 */
	@ExportServiceFunction(AppPermission.ProjectRead)
	@KVBindingRoute("jobs/avgrot")
	suspend fun getAvgRot(jobId: String, dataId: String): List<AvgRotData>

	/**
	 * Frame motion (drift) for one micrograph or tilt-series in a block.
	 */
	@ExportServiceFunction(AppPermission.ProjectRead)
	@KVBindingRoute("jobs/motion")
	suspend fun getMotion(jobId: String, dataId: String): List<MotionData>

	/**
	 * The processing log for one micrograph or tilt-series in a block.
	 */
	@ExportServiceFunction(AppPermission.ProjectRead)
	@KVBindingRoute("jobs/log")
	suspend fun getLog(jobId: String, dataId: String): String

	@KVBindingRoute("jobs/driftMetadata")
	suspend fun getDriftMetadata(jobId: String, tiltSeriesId: String): Option<DriftMetadata>

	@KVBindingRoute("jobs/getTiltExclusions")
	suspend fun getTiltExclusions(jobId: String, tiltSeriesId: String): TiltExclusions

	@KVBindingRoute("jobs/setTiltExclusion")
	suspend fun setTiltExclusion(jobId: String, tiltSeriesId: String, tiltIndex: Int, value: Boolean)

	@KVBindingRoute("jobs/setTiltExclusions")
	suspend fun setTiltExclusions(jobId: String, tiltSeriesId: String, tiltIndexes: List<Int>, value: Boolean)

	@KVBindingRoute("jobs/setTiltExclusionsForJob")
	suspend fun setTiltExclusionsForJob(jobId: String, tiltSeriesIds: List<String>, tiltIndexes: List<Int>, value: Boolean)

	@KVBindingRoute("jobs/setTiltExclusionsForJobByAngle")
	suspend fun setTiltExclusionsForJobByAngle(jobId: String, tiltSeriesIds: List<String>, angle: Double, match: TiltAngleMatch, value: Boolean)

	@KVBindingRoute("jobs/pypStats")
	suspend fun pypStats(jobId: String): PypStats

	@KVBindingRoute("jobs/micrographMrc")
	suspend fun micrographData(jobId: String, micrographId: String): Option<FileDownloadData>

	@KVBindingRoute("jobs/micrographMrcHalf1")
	suspend fun micrographDataHalf1(jobId: String, micrographId: String): Option<FileDownloadData>

	@KVBindingRoute("jobs/micrographMrcHalf2")
	suspend fun micrographDataHalf2(jobId: String, micrographId: String): Option<FileDownloadData>

	@KVBindingRoute("jobs/micrographMrcDenoised")
	suspend fun micrographDataDenoised(jobId: String, micrographId: String): Option<FileDownloadData>

	@KVBindingRoute("jobs/rec")
	suspend fun recData(jobId: String, tiltSeriesId: String): Option<FileDownloadData>

	@KVBindingRoute("jobs/recHalf1")
	suspend fun recDataHalf1(jobId: String, tiltSeriesId: String): Option<FileDownloadData>

	@KVBindingRoute("jobs/recHalf2")
	suspend fun recDataHalf2(jobId: String, tiltSeriesId: String): Option<FileDownloadData>

	@KVBindingRoute("jobs/den")
	suspend fun denData(jobId: String, tiltSeriesId: String): Option<FileDownloadData>

	@KVBindingRoute("jobs/seg")
	suspend fun segData(jobId: String, tiltSeriesId: String): Option<FileDownloadData>

	@KVBindingRoute("jobs/scr")
	suspend fun scrData(jobId: String, tiltSeriesId: String): Option<FileDownloadData>

	@KVBindingRoute("jobs/binAli")
	suspend fun binAliData(jobId: String, tiltSeriesId: String): Option<FileDownloadData>

	@KVBindingRoute("jobs/tiltSeriesMetadata")
	suspend fun findTiltSeriesMetadataData(jobId: String, tiltSeriesId: String): Option<FileDownloadData>

	@KVBindingRoute("jobs/prismpypTbzData")
	suspend fun getPrismpypTbzData(jobId: String): Option<FileDownloadData>

	@KVBindingRoute("jobs/allArgs")
	suspend fun getAllArgs(): Serialized<Args>

	@KVBindingRoute("jobs/gainCheck")
	suspend fun getGainCheck(jobId: String): Option<GainCheckData>

	@KVBindingRoute("jobs/notes")
	suspend fun getNotes(jobId: String): BlockNotesData

	@KVBindingRoute("jobs/notes/status")
	suspend fun notesStatus(jobId: String): BlockNotesData

	@KVBindingRoute("jobs/notes/save")
	suspend fun saveNotes(jobId: String, markdown: String): BlockNotesData

	@KVBindingRoute("jobs/notes/image")
	suspend fun uploadNoteImage(jobId: String, filename: String, mediaType: String, base64: String): String

	@KVBindingRoute("jobs/notes/pdf")
	suspend fun exportNotesPdf(jobId: String, html: String): String

	@KVBindingRoute("jobs/notes/copy")
	suspend fun copyNotes(fromJobId: String, toJobId: String)

	companion object {

		fun outputImage(jobId: String, size: ImageSize): String =
			"/kv/jobs/$jobId/image/${size.id}"

		fun noteImageUrl(jobId: String, name: String): String =
			"/kv/jobs/$jobId/notes-images/$name"

		fun notesPdfUrl(jobId: String): String =
			"/kv/jobs/$jobId/notes.pdf"
	}
}

/** Download name such as `P12-Apoferritin B4-Pre-processing notes.pdf`. */
fun notesDownloadFilename(projectName: String, blockName: String, extension: String): String {
	val raw = "$projectName $blockName notes.$extension"
	val cleaned = raw
		.replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), " ")
		.replace(Regex("""\s+"""), " ")
		.trim()
		.trim('.')
	return cleaned.ifBlank { "notes.$extension" }
}


/** Markdown notes for one block, plus enough status to show the saved indicator. */
@Serializable
data class BlockNotesData(
	val markdown: String,
	val updatedMs: Long? = null,
	val writable: Boolean = false,
	val hasNotes: Boolean = false,
)


/**
 * Names the movie and gain reference behind an import block's preview images.
 * pyp picks the previewed movie at random, and each data path can carry its own gain
 * reference, so without this the view can't say what it's actually showing.
 */
@Serializable
data class GainCheckData(
	val movie: String? = null,
	val movieDimensions: List<Int>? = null,
	val frames: Int? = null,
	val gain: String? = null,
	val gainDimensions: List<Int>? = null,
	/**
	 * The low and high gain values the preview image was stretched between, as `[low, high]`.
	 *
	 * A gain reference is a multiplier clustered tightly around 1, so its preview has to be
	 * stretched to show anything at all. Recording the range it was stretched over is what lets
	 * a client turn the preview's grey levels back into multipliers and predict the correction.
	 */
	val gainDisplayRange: List<Double>? = null
) {

	private fun List<Int>?.format(): String? =
		this?.takeIf { it.size == 2 }
			?.let { (w, h) -> "$w x $h" }

	fun movieDimensionsFormatted(): String? =
		movieDimensions.format()

	fun gainDimensionsFormatted(): String? =
		gainDimensions.format()

	/**
	 * The gain reference's dimensions as the given rotation leaves them, since an odd number of
	 * quarter turns exchanges its width and height.
	 */
	fun gainDimensionsFormatted(quarterTurns: Int): String? {
		val (width, height) = dimensions(gainDimensions)
			?: return null
		return if (quarterTurns % 2 != 0) {
			"$height x $width"
		} else {
			"$width x $height"
		}
	}

	val gainDisplayLow: Double? get() =
		gainDisplayRange?.takeIf { it.size == 2 }?.get(0)

	val gainDisplayHigh: Double? get() =
		gainDisplayRange?.takeIf { it.size == 2 }?.get(1)

	private fun dimensions(dims: List<Int>?): Pair<Int,Int>? =
		dims?.takeIf { it.size == 2 && it[0] > 0 && it[1] > 0 }
			?.let { it[0] to it[1] }

	/**
	 * Whether the gain reference needs an odd number of quarter turns to match the movie.
	 * A mismatch here is the signal the orientation check exists to surface.
	 */
	fun aspectsDisagree(): Boolean {
		val movie = dimensions(movieDimensions) ?: return false
		val gain = dimensions(gainDimensions) ?: return false
		return (movie.first >= movie.second) != (gain.first >= gain.second)
	}

	/**
	 * Whether the gain reference covers the movie after [quarterTurns] quarter turns.
	 *
	 * The two don't have to be the same size. A super-resolution movie is a whole multiple of
	 * the detector's physical size, and the gain reference is written at the physical size, so
	 * counting that as a mismatch would reject a perfectly ordinary EER setup. What has to hold
	 * is that the same whole factor relates both axes.
	 */
	fun geometryMatches(quarterTurns: Int): Boolean =
		scaleFactor(quarterTurns) != null

	/** The whole factor between the movie and the turned gain reference, or null if there isn't one. */
	private fun scaleFactor(quarterTurns: Int): Int? {

		val (movieWidth, movieHeight) = dimensions(movieDimensions) ?: return null
		val gain = dimensions(gainDimensions) ?: return null

		// an odd number of quarter turns exchanges the gain reference's width and height
		val (gainWidth, gainHeight) =
			if (quarterTurns % 2 != 0) {
				gain.second to gain.first
			} else {
				gain
			}

		val horizontal = wholeFactor(movieWidth, gainWidth) ?: return null
		val vertical = wholeFactor(movieHeight, gainHeight) ?: return null
		return horizontal.takeIf { it == vertical }
	}

	/**
	 * How many times [gain] fits into [movie], as a signed whole number so that a factor of 2 and
	 * a factor of 1/2 don't compare equal.
	 */
	private fun wholeFactor(movie: Int, gain: Int): Int? =
		when {
			movie % gain == 0 -> movie/gain
			gain % movie == 0 -> -(gain/movie)
			else -> null
		}

	/**
	 * Says why the gain reference can't be applied to the data after [quarterTurns] quarter
	 * turns, or null when it can.
	 */
	fun geometryProblem(quarterTurns: Int): String? {

		if (geometryMatches(quarterTurns)) {
			return null
		}

		val movie = movieDimensionsFormatted()
			?: return null
		// the turned size is the one being compared, so it's the one worth quoting
		val gain = gainDimensionsFormatted(quarterTurns)
			?: return null

		// a quarter turn either way is the usual fix, so say so rather than leaving it to be found
		return if (geometryMatches(quarterTurns + 1)) {
			"The gain reference is $gain and the data is $movie, so these don't line up." +
				" One more quarter turn would match them."
		} else {
			"The gain reference is $gain and the data is $movie." +
				" No rotation matches them, since the sizes aren't related by a whole factor."
		}
	}
}


@Serializable
data class TiltExclusions(
	val exclusionsByTiltIndex: Map<Int,Boolean>
)

@Serializable
enum class TiltAngleMatch {
	Equal,
	Lower,
	Higher;

	fun matches(tilt: Double, target: Double): Boolean {
		val tiltTenths = (tilt * 10.0).roundToInt()
		val targetTenths = (target * 10.0).roundToInt()
		return when (this) {
			Equal -> tiltTenths == targetTenths
			Lower -> tiltTenths < targetTenths
			Higher -> tiltTenths > targetTenths
		}
	}
}

@Serializable
data class PypStats(
	val scopeVoltage: Double?,
	val scopePixel: ValueA?,
	val scopeDoseRate: Double?
) {

	companion object {

		fun fromArgValues(values: ArgValues?) =
			PypStats(
				values?.scopeVoltage,
				values?.scopePixel,
				values?.scopeDoseRateOrDefault
			)
	}
}


@Serializable
enum class FileUploadOperation(val id: String) {
	Set("set"),
	Get("set"),
	Delete("delete"),
	Data("data")
}


@Serializable
data class FileUploadData(
	val bytes: Long
)
