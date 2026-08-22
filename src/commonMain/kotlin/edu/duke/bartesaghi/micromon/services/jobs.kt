package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.pyp.*
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt


@KVService
interface IJobsService {

	@KVBindingRoute("jobs/micrograph")
	suspend fun getMicrograph(jobId: String, micrographId: String): MicrographMetadata

	@KVBindingRoute("jobs/tiltSeries")
	suspend fun getTiltSeries(jobId: String, tiltSeriesId: String): TiltSeriesData

	@KVBindingRoute("jobs/avgrot")
	suspend fun getAvgRot(jobId: String, dataId: String): List<AvgRotData>

	@KVBindingRoute("jobs/motion")
	suspend fun getMotion(jobId: String, dataId: String): List<MotionData>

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

	companion object {

		fun outputImage(jobId: String, size: ImageSize): String =
			"/kv/jobs/$jobId/image/${size.id}"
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
