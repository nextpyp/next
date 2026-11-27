
package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.auth
import edu.duke.bartesaghi.micromon.cluster.capResourcesFor
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.linux.userprocessor.WebCacheDir
import edu.duke.bartesaghi.micromon.linux.userprocessor.readStringAs
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.permissions
import edu.duke.bartesaghi.micromon.pyp.*
import io.ktor.application.*
import io.ktor.features.*
import io.ktor.http.*
import io.ktor.response.*
import io.ktor.routing.*
import io.ktor.util.*
import io.ktor.util.pipeline.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.io.path.div


actual class JobsService : IJobsService, Service {

	companion object {

		fun dataImageUrl(jobId: String, dataId: String, imageSize: ImageSize): String =
			"/kv/jobs/$jobId/data/$dataId/image/${imageSize.id}"

		fun gainCorrectedImageUrl(jobId: String, imageSize: ImageSize): String =
			"/kv/jobs/$jobId/gainCorrectedImage/${imageSize.id}"

		/** Tolerant of extra keys, so pyp can add fields to the sidecar without breaking older websites. */
		private val gainCheckJson = Json { ignoreUnknownKeys = true }

		fun frameAverageImageUrl(jobId: String, imageSize: ImageSize): String =
			"/kv/jobs/$jobId/frameAverageImage/${imageSize.id}"

		fun gainReferenceImageUrl(jobId: String, imageSize: ImageSize): String =
			"/kv/jobs/$jobId/gainReferenceImage/${imageSize.id}"


		private fun Job.hasMicrographsOrThrow() = apply {
			if (baseConfig.jobInfo.dataType !== JobInfo.DataType.Micrograph) {
				throw BadRequestException("job ${baseConfig.id} has no micrographs")
			}
		}

		private fun Job.hasTiltSeriesOrThrow() = apply {
			if (baseConfig.jobInfo.dataType !== JobInfo.DataType.TiltSeries) {
				throw BadRequestException("job ${baseConfig.id} has no tilt-series")
			}
		}

		private fun getMicrographOrThrow(job: Job, micrographId: String): Micrograph =
			Micrograph.get(job.idOrThrow, micrographId)
				?: throw NoSuchElementException("no micrograph with id $micrographId found in job ${job.idOrThrow}")

		private fun getTiltSeriesOrThrow(job: Job, tiltSeries: String): TiltSeries =
			TiltSeries.get(job.idOrThrow, tiltSeries)
				?: throw NoSuchElementException("no tilt series with id $tiltSeries found in job ${job.idOrThrow}")


		fun init(routing: Routing) {

			routing.route("kv/jobs/{jobId}") {

				fun PipelineContext<Unit, ApplicationCall>.authJob(permission: ProjectPermission): AuthInfo<Job> {
					val jobId = call.parameters.getOrFail("jobId")
					return call.authJob(jobId, permission)
				}

				get("notes-images/{name}") {
					call.respondExceptions {
						val job = authJob(ProjectPermission.Read).job
						val name = call.parameters.getOrFail("name")
						val type = BlockNotes.imageContentType(name)
							?: throw BadRequestException("Unsupported image")
						val bytes = BlockNotes.readImage(job, name)
						call.response.header(HttpHeaders.CacheControl, "private, max-age=86400")
						call.respondBytes(bytes, ContentType.parse(type))
					}
				}

				get("notes.pdf") {
					call.respondExceptions {
						val job = authJob(ProjectPermission.Read).job
						val bytes = BlockNotes.readPdf(job)
							?: throw NotFoundException()
						call.response.header(HttpHeaders.CacheControl, "no-store")
						call.response.header(
							HttpHeaders.ContentDisposition,
							notesAttachmentDisposition(job.notesPdfFilename())
						)
						call.respondBytes(bytes, ContentType.Application.Pdf)
					}
				}
				
				get("micrographs") {
					call.respondExceptions {
						
						val job = authJob(ProjectPermission.Read).job.hasMicrographsOrThrow()

						// NOTE: this needs to handle 10s of thousands of micrographs efficiently
						// this needs to stay simple and optimized!!
						call.respondTextWriter(ContentType.Application.Json) {
							streamJsonArray {
								Micrograph.getAll(job.idOrThrow) { cursor ->
									for (micrograph in cursor) {
										item(Json.encodeToString(micrograph.getMetadata()))
									}
								}
							}
						}
					}
				}

				get("tiltSerieses") {
					call.respondExceptions {

						val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
						val pypValues = job.pypParameters()
						val jobCache = HashMap<String, Job?>()

						// NOTE: this needs to handle 10s of thousands of tilts efficiently
						// this needs to stay simple and optimized!!
						call.respondTextWriter(ContentType.Application.Json) {
							streamJsonArray {
								TiltSeries.getAll(job.idOrThrow) { cursor ->
									for (tiltSeries in cursor) {
										val fallback = tiltSeriesMotionXfFallbackIfMissing(job, tiltSeries, jobCache)
										item(Json.encodeToString(tiltSeries.getMetadata(pypValues, fallback)))
									}
								}
							}
						}
					}
				}

				get("gainCorrectedImage/{size}") {
					call.respondExceptions {

						// parse args
						val job = authJob(ProjectPermission.Read).job
						val size = parseSize()

						// serve the image
						val imagePath = GainCorrectedImage.path(job)
						val cacheKey = WebCacheDir.Keys.gainCorrected
						ImageType.Webp.respondSized(call, imagePath, size.info(job.wwwDir, cacheKey))
							?.respondPlaceholder(call, size)
					}
				}

				// the two images below are only written when a gain reference is configured,
				// so jobs without one fall through to the placeholder
				get("frameAverageImage/{size}") {
					call.respondExceptions {

						// parse args
						val job = authJob(ProjectPermission.Read).job
						val size = parseSize()

						// serve the image
						val imagePath = GainCorrectedImage.frameAveragePath(job)
						val cacheKey = WebCacheDir.Keys.frameAverage
						ImageType.Webp.respondSized(call, imagePath, size.info(job.wwwDir, cacheKey))
							?.respondPlaceholder(call, size)
					}
				}

				get("gainReferenceImage/{size}") {
					call.respondExceptions {

						// parse args
						val job = authJob(ProjectPermission.Read).job
						val size = parseSize()

						// serve the image
						val imagePath = GainCorrectedImage.gainReferencePath(job)
						val cacheKey = WebCacheDir.Keys.gainReference
						ImageType.Webp.respondSized(call, imagePath, size.info(job.wwwDir, cacheKey))
							?.respondPlaceholder(call, size)
					}
				}

				route("data/{dataId}") {

					fun PipelineContext<Unit,ApplicationCall>.parseDataId(): String =
						call.parameters.getOrFail("dataId")

					get("image/{size}") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()
							val size = parseSize()

							// serve the image
							val imagePath = when (job.baseConfig.jobInfo.dataType) {
								JobInfo.DataType.Micrograph -> Micrograph.outputImagePath(job.dir, dataId)
								JobInfo.DataType.TiltSeries -> TiltSeries.outputImagePath(job.dir, dataId)
								else -> throw NoSuchElementException("job ${job.baseConfig.id} has no data type")
							}
							val cacheKey = WebCacheDir.Keys.datum.parameterized(dataId)
							ImageType.Webp.respondSized(call, imagePath, size.info(job.wwwDir, cacheKey))
								?.respondPlaceholder(call, size)
						}
					}

					get("imageHalf1/{size}") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()
							val size = parseSize()

							if (job.baseConfig.jobInfo.dataType != JobInfo.DataType.Micrograph) {
								throw BadRequestException("half micrograph image is only available for micrograph data")
							}
							val imagePath = Micrograph.outputImagePathHalf1(job.dir, dataId)
							val cacheKey = WebCacheDir.Keys.datum.parameterized("${dataId}_half1")
							ImageType.Webp.respondSized(call, imagePath, size.info(job.wwwDir, cacheKey))
								?.respondPlaceholder(call, size)
						}
					}

					get("imageHalf2/{size}") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()
							val size = parseSize()

							if (job.baseConfig.jobInfo.dataType != JobInfo.DataType.Micrograph) {
								throw BadRequestException("half micrograph image is only available for micrograph data")
							}
							val imagePath = Micrograph.outputImagePathHalf2(job.dir, dataId)
							val cacheKey = WebCacheDir.Keys.datum.parameterized("${dataId}_half2")
							ImageType.Webp.respondSized(call, imagePath, size.info(job.wwwDir, cacheKey))
								?.respondPlaceholder(call, size)
						}
					}

					get("denoised/{size}") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()
							val size = parseSize()

							// serve the image
							val (imagePath, cacheKey) = when (job.baseConfig.jobInfo.dataType) {
								JobInfo.DataType.Micrograph ->
									Micrograph.denoisedImagePath(job.dir, dataId) to WebCacheDir.Keys.datum.parameterized("${dataId}_denoised")
								JobInfo.DataType.TiltSeries ->
									TiltSeries.denoisedImagePath(job.dir, dataId) to WebCacheDir.Keys.datum.parameterized(dataId)
								else -> throw NoSuchElementException("job ${job.baseConfig.id} has no data type")
							}
							ImageType.Webp.respondSized(call, imagePath, size.info(job.wwwDir, cacheKey))
								?.respondPlaceholder(call, size)
						}
					}

					get("segmented/{size}") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()
							val size = parseSize()

							// serve the image
							val imagePath = when (job.baseConfig.jobInfo.dataType) {
								JobInfo.DataType.Micrograph -> Micrograph.segmentedImagePath(job.dir, dataId)
								JobInfo.DataType.TiltSeries -> TiltSeries.segmentedImagePath(job.dir, dataId)
								else -> throw NoSuchElementException("job ${job.baseConfig.id} has no data type")
							}
							val cacheKey = WebCacheDir.Keys.datum.parameterized(dataId)
							ImageType.Webp.respondSized(call, imagePath, size.info(job.wwwDir, cacheKey))
								?.respondPlaceholder(call, size)
						}
					}

					get("ctffind/{size}") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()
							val size = parseSize()

							// serve the image
							val (imagePath, transformer) = when (job.baseConfig.jobInfo.dataType) {
								JobInfo.DataType.Micrograph ->
									Micrograph.ctffitImagePath(job.dir, dataId) to null
								JobInfo.DataType.TiltSeries ->
									TiltSeries.twodCtfTiltMontagePath(job.dir, dataId) to TiltSeries.montageCenterTiler(job.idOrThrow, dataId)
								else -> throw NoSuchElementException("job ${job.baseConfig.id} has no data type")
							}
							val cacheKey = WebCacheDir.Keys.ctffit.parameterized(dataId)
							ImageType.Webp.respondSized(call, imagePath, size.info(job.wwwDir, cacheKey, transformer))
								?.respondPlaceholder(call, size)
						}
					}

					get("amyloid/{size}") {
						call.respondExceptions {

							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()
							val size = parseSize()

							if (job.baseConfig.jobInfo.dataType != JobInfo.DataType.Micrograph) {
								throw BadRequestException("amyloid image is only available for micrograph data")
							}
							val imagePath = Micrograph.amyloidImagePath(job.dir, dataId)
							val cacheKey = WebCacheDir.Keys.datum.parameterized("${dataId}_amyloid")
							ImageType.Webp.respondSized(call, imagePath, size.info(job.wwwDir, cacheKey))
								?.respondPlaceholder(call, size)
						}
					}

					get("alignedTiltSeriesMontage") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							// serve the image
							val imagePath = TiltSeries.alignedMontagePath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("denoisedTomogramMontage") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							// serve the image
							val imagePath = TiltSeries.denoisedTomogramMontagePath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("denoisedTomogramMontageMid") {
						call.respondExceptions {

							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							val imagePath = TiltSeries.denoisedTomogramMontageMidPath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("segmentedTomogramMontage") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							// serve the image
							val imagePath = TiltSeries.segmentedTomogramMontagePath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("segmentedTomogramMontageMid") {
						call.respondExceptions {

							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							val imagePath = TiltSeries.segmentedTomogramMontageMidPath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("milopypTomogramMontage") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							// serve the image
							val imagePath = TiltSeries.milopypTomogramMontagePath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("reconstructionTiltSeriesMontage") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							// serve the image
							val imagePath = TiltSeries.reconstructionTiltSeriesMontagePath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("reconstructionTiltSeriesMontageMid") {
						call.respondExceptions {

							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							val imagePath = TiltSeries.reconstructionTiltSeriesMontageMidPath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("reconstructionTiltSeriesMontageHalf1") {
						call.respondExceptions {

							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							val imagePath = TiltSeries.reconstructionTiltSeriesMontagePathHalf1(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("reconstructionTiltSeriesMontageHalf1Mid") {
						call.respondExceptions {

							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							val imagePath = TiltSeries.reconstructionTiltSeriesMontageMidPathHalf1(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("reconstructionTiltSeriesMontageHalf2") {
						call.respondExceptions {

							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							val imagePath = TiltSeries.reconstructionTiltSeriesMontagePathHalf2(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("reconstructionTiltSeriesMontageHalf2Mid") {
						call.respondExceptions {

							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							val imagePath = TiltSeries.reconstructionTiltSeriesMontageMidPathHalf2(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("reconstructionScoreMontage") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							// serve the image
							val imagePath = TiltSeries.reconstructionScoreMontagePath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("predOutTiltSeriesMontage") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							// serve the image
							val imagePath = TiltSeries.predOutTiltSeriesMontagePath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("isonetDenoisedTiltSeriesMontage") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							// serve the image
							val imagePath = TiltSeries.isonetDenoisedTiltSeriesMontagePath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("isonetMaskedTiltSeriesMontage") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							// serve the image
							val imagePath = TiltSeries.isonetMaskedTiltSeriesMontagePath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("2dCtfTiltMontage") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							// serve the image
							val imagePath = TiltSeries.twodCtfTiltMontagePath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("rawTiltSeriesMontage") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							// serve the image
							val imagePath = TiltSeries.rawTiltSeriesMontagePath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondNotFound(call)
						}
					}

					get("sidesTiltSeriesDenoiseImage") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							// serve the image
							val imagePath = TiltSeries.sidesDenoiseImagePath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondPlaceholder(call, ImageSize.Medium)
						}
					}

					get("sidesTiltSeriesSegmentImage") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							// serve the image
							val imagePath = TiltSeries.sidesSegmentImagePath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondPlaceholder(call, ImageSize.Medium)
						}
					}

					get("sidesTiltSeriesImage") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							// serve the image
							val imagePath = TiltSeries.sidesImagePath(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondPlaceholder(call, ImageSize.Medium)
						}
					}

					get("sidesTiltSeriesImageHalf1") {
						call.respondExceptions {

							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							val imagePath = TiltSeries.sidesImagePathHalf1(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondPlaceholder(call, ImageSize.Medium)
						}
					}

					get("sidesTiltSeriesImageHalf2") {
						call.respondExceptions {

							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							val imagePath = TiltSeries.sidesImagePathHalf2(job.dir, dataId)
							ImageType.Webp.respond(call, imagePath)
								?.respondPlaceholder(call, ImageSize.Medium)
						}
					}

					get("pytomTiltSeriesExtractionGraph") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							// serve the image
							val imagePath = TiltSeries.pytomTiltSeriesExtractionGraphPath(job.dir, dataId)
							ImageType.Svg.respond(call, imagePath)
								?.respondPlaceholder(call)
						}
					}

					get("pytomTiltSeriesRoc") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
							val dataId = parseDataId()

							// serve the image
							val imagePath = TiltSeries.pytomTiltSeriesRocPath(job.dir, dataId)
							ImageType.Svg.respond(call, imagePath)
								?.respondPlaceholder(call)
						}
					}

					get("virionThresholds/{virionId}") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()
							val virionId = call.parameters.getOrFail("virionId").toIntOrNull()
								?: throw BadRequestException("virion id must be a number")

							val imagePath = TiltSeries.virionThresholdsImagePath(job.dir, dataId, virionId)
							ImageType.Webp.respond(call, imagePath)
								?.respondPlaceholder(call, ImageSize.Medium)
						}
					}

					get("mrc") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()

							val path = Micrograph.mrcPath(job.dir, dataId)
							call.respondFile(path, ContentType.Application.OctetStream)
						}
					}

					get("mrcHalf1") {
						call.respondExceptions {

							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()

							val path = Micrograph.mrcPathHalf1(job.dir, dataId)
							call.respondFile(path, ContentType.Application.OctetStream)
						}
					}

					get("mrcHalf2") {
						call.respondExceptions {

							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()

							val path = Micrograph.mrcPathHalf2(job.dir, dataId)
							call.respondFile(path, ContentType.Application.OctetStream)
						}
					}

					get("mrcDenoised") {
						call.respondExceptions {

							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()

							val path = Micrograph.mrcPathDenoised(job.dir, dataId)
							call.respondFile(path, ContentType.Application.OctetStream)
						}
					}

					get("rec") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()

							val path = TiltSeries.recPath(job.dir, dataId)
							call.respondFile(path, ContentType.Application.OctetStream)
						}
					}

					get("recHalf1") {
						call.respondExceptions {

							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()

							val path = TiltSeries.recPathHalf1(job.dir, dataId)
							call.respondFile(path, ContentType.Application.OctetStream)
						}
					}

					get("recHalf2") {
						call.respondExceptions {

							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()

							val path = TiltSeries.recPathHalf2(job.dir, dataId)
							call.respondFile(path, ContentType.Application.OctetStream)
						}
					}

					get("den") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()

							val path = TiltSeries.denPath(job.dir, dataId)
							call.respondFile(path, ContentType.Application.OctetStream)
						}
					}

					get("seg") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()

							val path = TiltSeries.segPath(job.dir, dataId)
							call.respondFile(path, ContentType.Application.OctetStream)
						}
					}

					get("scr") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()

							val path = TiltSeries.scrPath(job.dir, dataId)
							call.respondFile(path, ContentType.Application.OctetStream)
						}
					}

					get("binAli") {
						call.respondExceptions {

							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()

							val path = TiltSeries.binAliPath(job.dir, dataId)
							call.respondFile(path, ContentType.Application.OctetStream)
						}
					}

					get("tiltSeriesMetadata") {
						call.respondExceptions {

							// parse args
							val job = authJob(ProjectPermission.Read).job
							val dataId = parseDataId()

							val path = TiltSeries.metadataPath(job.dir, dataId)
							call.respondFile(path, ContentType.Application.OctetStream)
						}
					}
				}

				route("extractGallery/{name}") {
					get("image/{size}") {
						call.respondExceptions {
							val job = authJob(ProjectPermission.Read).job
							val name = call.parameters.getOrFail("name")
							if (!ExtractGallery.isSafeName(name)) {
								throw BadRequestException("invalid extract gallery name")
							}
							val size = parseSize()
							val kind = ExtractGallery.kindFor(job)
							val imagePath = ExtractGallery.imagePath(job.dir, name, kind)
							val cacheKey = WebCacheDir.Keys.extractGallery.parameterized(name)
							ImageType.Webp.respondSized(call, imagePath, size.info(job.wwwDir, cacheKey))
								?.respondPlaceholder(call, size)
						}
					}
				}

				route("extractGalleryMontage") {
					get("image/{size}") {
						call.respondExceptions {
							val job = authJob(ProjectPermission.Read).job
							val size = parseSize()
							val kind = ExtractGallery.kindFor(job)
							val imagePath = ExtractGallery.sourceMontage(job.dir, job.wwwDir, kind)
								?: return@respondExceptions ImageType.Webp.respondPlaceholder(call, size)
							val cacheKey = WebCacheDir.Keys.extractGalleryMontage
							ImageType.Webp.respondSized(call, imagePath, size.info(job.wwwDir, cacheKey))
								?.respondPlaceholder(call, size)
						}
					}
				}

				get("image/{size}") {
					call.respondExceptions {

						// parse args
						val job = authJob(ProjectPermission.Read).job
						val size = parseSize()

						// serve the image
						val imagePath = job.dir / "webp" / "out.webp"
						val cacheKey = WebCacheDir.Keys.output
						ImageType.Webp.respondSized(call, imagePath, size.info(job.wwwDir, cacheKey))
							?.respondPlaceholder(call, size)
					}
				}

				// PrismPyp tbz download and parquet upload (real / fourier space)
				route("prismpyp") {
					get("data") {
						call.respondExceptions {
							val job = authJob(ProjectPermission.Read).job
							val path = job.dir / "train" / "prismpyp_interactive.tbz"
							if (path.exists()) {
								call.respondFile(path, ContentType.Application.OctetStream)
							} else {
								call.respond(HttpStatusCode.NotFound)
							}
						}
					}
					route("real/upload_micrographs", FileUpload.routeHandler { permission ->
						val job = authJob(permission).job
						val project = job.projectOrThrow()
						FileUpload(job.dir / "train" / "real" / "micrographs.parquet", project.osUsername)
					})
					route("fourier/upload_micrographs", FileUpload.routeHandler { permission ->
						val job = authJob(permission).job
						val project = job.projectOrThrow()
						FileUpload(job.dir / "train" / "fft" / "micrographs.parquet", project.osUsername)
					})
				}

				// PrismPyp panels: total_loss, collapse_level, umap use .svgz; others use .webp
				get("prismpyp/{space}/{panelSlug}/{size}") {
					call.respondExceptions {

						val job = authJob(ProjectPermission.Read).job
						val space = call.parameters.getOrFail("space")
						val panelSlug = call.parameters.getOrFail("panelSlug")
						val size = parseSize()

						val svgzPanels = setOf("total_loss", "collapse_level", "scatter_plot_UMAP", "thumbnail_plot_umap", "nearest_neighbors_matrix")
						if (panelSlug in svgzPanels) {
							val imagePath = job.dir / "train" / space / "$panelSlug.svgz"
							ImageType.Svgz.respond(call, imagePath)
								?: ImageType.Svgz.respondPlaceholder(call)
						} else {
							val imagePath = job.dir / "train" / space / "$panelSlug.webp"
							val cacheKey = WebCacheDir.Keys.prismpyp.parameterized("$space-$panelSlug")
							ImageType.Webp.respondSized(call, imagePath, size.info(job.wwwDir, cacheKey))
								?.respondPlaceholder(call, size)
						}
					}
				}
			}
		}
	}

	@Inject
	override lateinit var call: ApplicationCall

	private fun String.authJob(permission: ProjectPermission): AuthInfo<Job> =
		authJob(this, permission)

	override suspend fun getMicrograph(jobId: String, micrographId: String): MicrographMetadata = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job.hasMicrographsOrThrow()
		return getMicrographOrThrow(job, micrographId).getMetadata()
	}

	override suspend fun getTiltSeries(jobId: String, tiltSeriesId: String): TiltSeriesData = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
		val ts = getTiltSeriesOrThrow(job, tiltSeriesId)
		val fallback = tiltSeriesMotionXfFallbackIfMissing(job, ts)
		return ts.getMetadata(job.pypParameters(), fallback)
	}

	override suspend fun getAvgRot(jobId: String, dataId: String): List<AvgRotData> = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job
		val pypValues = job.pypParameters()
			?: return emptyList()

		return when (job.baseConfig.jobInfo.dataType) {
			JobInfo.DataType.Micrograph -> getMicrographOrThrow(job, dataId).getAvgRot()
			JobInfo.DataType.TiltSeries -> getTiltSeriesOrThrow(job, dataId).getAvgRot()
			else -> throw NoSuchElementException("job ${job.baseConfig.id} has no data type")
		}
			.let { listOf(it.data(pypValues)) }
	}

	override suspend fun getMotion(jobId: String, dataId: String): List<MotionData> = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		return when (job.baseConfig.jobInfo.dataType) {
			JobInfo.DataType.Micrograph -> getMicrographOrThrow(job, dataId).xf
			JobInfo.DataType.TiltSeries -> getTiltSeriesOrThrow(job, dataId).xf
			else -> throw NoSuchElementException("job ${job.baseConfig.id} has no data type")
		}
			.let { xf ->
				listOf(MotionData(
					x = xf.samples.map { it.x },
					y = xf.samples.map { it.y }
				))
			}
	}

	override suspend fun getLog(jobId: String, dataId: String): String = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		return when (job.baseConfig.jobInfo.dataType) {
			JobInfo.DataType.Micrograph -> getMicrographOrThrow(job, dataId).getLogs(job)
			JobInfo.DataType.TiltSeries -> getTiltSeriesOrThrow(job, dataId).getLogs(job)
			else -> throw NoSuchElementException("job ${job.baseConfig.id} has no data type")
		}
			.filter { it.timestamp != null && it.type == null }
			.maxByOrNull { it.timestamp!! }
			?.read()
			?: "(no log for ${job.baseConfig.jobInfo.dataType} $dataId)"
	}

	override suspend fun getDriftMetadata(jobId: String, tiltSeriesId: String): Option<DriftMetadata> {
		val job = jobId.authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
		return job.pypParameters()
			?.let { getTiltSeriesOrThrow(job, tiltSeriesId).getDriftMetadata(it) }
			.toOption()
	}

	override suspend fun getTiltExclusions(jobId: String, tiltSeriesId: String): TiltExclusions = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job
		return TiltExclusions(Database.instance.tiltExclusions.getForTiltSeries(jobId, tiltSeriesId) ?: emptyMap())
	}

	override suspend fun setTiltExclusion(jobId: String, tiltSeriesId: String, tiltIndex: Int, value: Boolean) = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Write).job
		Database.instance.tiltExclusions.setForTilt(jobId, tiltSeriesId, tiltIndex, value)
	}

	override suspend fun setTiltExclusions(jobId: String, tiltSeriesId: String, tiltIndexes: List<Int>, value: Boolean) = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Write).job
		Database.instance.tiltExclusions.setForTilts(jobId, tiltSeriesId, tiltIndexes, value)
	}

	override suspend fun setTiltExclusionsForJob(jobId: String, tiltSeriesIds: List<String>, tiltIndexes: List<Int>, value: Boolean) = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Write).job
		Database.instance.tiltExclusions.setForTiltsOnSerieses(jobId, tiltSeriesIds, tiltIndexes, value)
	}

	override suspend fun setTiltExclusionsForJobByAngle(jobId: String, tiltSeriesIds: List<String>, angle: Double, match: TiltAngleMatch, value: Boolean) = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Write).job
		if (tiltSeriesIds.isNotEmpty()) {
			val tiltsById = Database.instance.tiltSeriesDriftMetadata.getTiltsByDataId(jobId)
			val indexesBySeries = tiltSeriesIds.associateWith { id ->
				val tilts = tiltsById[id] ?: emptyList()
				tilts.indices.filter { match.matches(tilts[it], angle) }
			}
			Database.instance.tiltExclusions.setForTiltsBySeries(jobId, indexesBySeries, value)
		}
	}

	override suspend fun pypStats(jobId: String): PypStats = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job
		val argsValues = Database.instance.parameters.getParams(jobId)
		PypStats.fromArgValues(argsValues)
	}

	override suspend fun micrographData(jobId: String, micrographId: String): Option<FileDownloadData> = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job.hasMicrographsOrThrow()
		Micrograph.mrcPath(job.dir, micrographId)
			.toFileDownloadData()
			.toOption()
	}

	override suspend fun micrographDataHalf1(jobId: String, micrographId: String): Option<FileDownloadData> = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job.hasMicrographsOrThrow()
		Micrograph.mrcPathHalf1(job.dir, micrographId)
			.toFileDownloadData()
			.toOption()
	}

	override suspend fun micrographDataHalf2(jobId: String, micrographId: String): Option<FileDownloadData> = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job.hasMicrographsOrThrow()
		Micrograph.mrcPathHalf2(job.dir, micrographId)
			.toFileDownloadData()
			.toOption()
	}

	override suspend fun micrographDataDenoised(jobId: String, micrographId: String): Option<FileDownloadData> = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job.hasMicrographsOrThrow()
		Micrograph.mrcPathDenoised(job.dir, micrographId)
			.toFileDownloadData()
			.toOption()
	}

	override suspend fun recData(jobId: String, tiltSeriesId: String): Option<FileDownloadData> = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
		TiltSeries.recPath(job.dir, tiltSeriesId)
			.toFileDownloadData()
			.toOption()
	}

	override suspend fun recDataHalf1(jobId: String, tiltSeriesId: String): Option<FileDownloadData> = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
		TiltSeries.recPathHalf1(job.dir, tiltSeriesId)
			.toFileDownloadData()
			.toOption()
	}

	override suspend fun recDataHalf2(jobId: String, tiltSeriesId: String): Option<FileDownloadData> = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
		TiltSeries.recPathHalf2(job.dir, tiltSeriesId)
			.toFileDownloadData()
			.toOption()
	}

	override suspend fun denData(jobId: String, tiltSeriesId: String): Option<FileDownloadData> = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
		TiltSeries.denPath(job.dir, tiltSeriesId)
			.toFileDownloadData()
			.toOption()
	}

	override suspend fun segData(jobId: String, tiltSeriesId: String): Option<FileDownloadData> = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
		TiltSeries.segPath(job.dir, tiltSeriesId)
			.toFileDownloadData()
			.toOption()
	}

	override suspend fun scrData(jobId: String, tiltSeriesId: String): Option<FileDownloadData> = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
		TiltSeries.scrPath(job.dir, tiltSeriesId)
			.toFileDownloadData()
			.toOption()
	}

	override suspend fun binAliData(jobId: String, tiltSeriesId: String): Option<FileDownloadData> = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job.hasTiltSeriesOrThrow()
		TiltSeries.binAliPath(job.dir, tiltSeriesId)
			.toFileDownloadData()
			.toOption()
	}

	override suspend fun findTiltSeriesMetadataData(jobId: String, tiltSeriesId: String): Option<FileDownloadData> = sanitizeExceptions {

		// NOTE: this is a user search function, so don't throw errors
		//       return null (as an option) instead

		val job = jobId.authJob(ProjectPermission.Read).job
			.takeIf { it.baseConfig.jobInfo.dataType == JobInfo.DataType.TiltSeries }
			?: return null.toOption()

		// NOTE: The tilt series won't exist in the refinement job (it's in the preprocessing job),
		//       so don't try to look for it here. Just look for the metadata file among this job's files

		return TiltSeries.metadataPath(job.dir, tiltSeriesId)
			.toFileDownloadData()
			.toOption()
	}

	override suspend fun getPrismpypTbzData(jobId: String): Option<FileDownloadData> = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job
		val path = job.dir / "train" / "prismpyp_interactive.tbz"
		return path.toFileDownloadData().toOption()
	}

	override suspend fun getAllArgs(): Serialized<Args> = sanitizeExceptions {
		Backend.instance.pypArgsWithMicromon
			.capResourcesFor(call.auth())
			.toJson()
	}

	override suspend fun getNotes(jobId: String): BlockNotesData = sanitizeExceptions {
		val auth = jobId.authJob(ProjectPermission.Read)
		BlockNotes.read(auth.job).copy(writable = auth.job.notesWritable(auth.user))
	}

	override suspend fun notesStatus(jobId: String): BlockNotesData = sanitizeExceptions {
		val auth = jobId.authJob(ProjectPermission.Read)
		BlockNotes.status(auth.job).copy(writable = auth.job.notesWritable(auth.user))
	}

	override suspend fun saveNotes(jobId: String, markdown: String): BlockNotesData = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Write).job
		BlockNotes.write(job, markdown)
	}

	override suspend fun uploadNoteImage(jobId: String, filename: String, mediaType: String, base64: String): String = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Write).job
		BlockNotes.saveImage(job, filename, mediaType, base64)
	}

	override suspend fun exportNotesPdf(jobId: String, html: String): String = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Write).job
		BlockNotes.writePdf(job, html)
		IJobsService.notesPdfUrl(jobId)
	}

	override suspend fun copyNotes(fromJobId: String, toJobId: String) = sanitizeExceptions {
		val from = fromJobId.authJob(ProjectPermission.Read).job
		val to = toJobId.authJob(ProjectPermission.Write).job
		BlockNotes.copy(from, to)
	}

	override suspend fun getGainCheck(jobId: String): Option<GainCheckData> = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job
		val path = GainCorrectedImage.gainCheckPath(job)

		// written by pyp only when a gain reference was configured, and absent entirely
		// for jobs that ran before the previews existed
		if (!path.exists()) {
			return null.toOption()
		}

		return try {
			gainCheckJson.decodeFromString<GainCheckData>(path.readStringAs(job.projectOrThrow().osUsername))
				.toOption()
		} catch (t: Throwable) {
			// a malformed sidecar shouldn't take down the whole block view
			Backend.log.warn("failed to read $path", t)
			null.toOption()
		}
	}
}


private fun Job.notesWritable(user: edu.duke.bartesaghi.micromon.User): Boolean =
	ProjectPermission.Write in user.permissions(projectOrThrow())

private fun Job.notesPdfFilename(): String {
	val projectLabel = try {
		val project = projectOrThrow()
		project.projectNumber?.let { "P$it-${project.name}" } ?: project.name
	} catch (_: Throwable) {
		"project"
	}
	val blockLabel = jobNumber?.let { "B$it-$name" } ?: name
	return notesDownloadFilename(projectLabel, blockLabel, "pdf")
}

private fun notesAttachmentDisposition(filename: String): String {
	val ascii = filename.map { ch ->
		if (ch.code in 32..126 && ch != '"' && ch != '\\') ch else '_'
	}.joinToString("")
	val encoded = java.net.URLEncoder.encode(filename, Charsets.UTF_8.name()).replace("+", "%20")
	return "attachment; filename=\"$ascii\"; filename*=UTF-8''$encoded"
}


private const val JSON_ARRAY_FLUSH_EVERY = 100

private class JsonArrayWriter(private val writer: java.io.Writer) {
	private var first = true
	private var sinceFlush = 0

	fun item(json: String) {
		if (!first) {
			writer.write(",")
		}
		first = false
		writer.write(json)
		if (++sinceFlush >= JSON_ARRAY_FLUSH_EVERY) {
			writer.flush()
			sinceFlush = 0
		}
	}
}

private inline fun java.io.Writer.streamJsonArray(writeItems: JsonArrayWriter.() -> Unit) {
	write("[")
	JsonArrayWriter(this).writeItems()
	write("]")
}
