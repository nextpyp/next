package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionCtfRefineNodeConfig
import io.ktor.application.*
import io.ktor.features.BadRequestException
import io.ktor.http.*
import io.ktor.response.*
import io.ktor.routing.*
import io.ktor.util.*
import edu.duke.bartesaghi.micromon.linux.userprocessor.WebCacheDir
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeBytesAs
import io.ktor.util.pipeline.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.readBytes


actual class SingleParticleRelionCtfRefineService : ISingleParticleRelionCtfRefineService, Service {

	companion object {

		fun init(routing: Routing) {

			routing.route("kv/node/${SingleParticleRelionCtfRefineNodeConfig.ID}/{jobId}") {

				fun PipelineContext<Unit, ApplicationCall>.authJob(permission: ProjectPermission): AuthInfo<SingleParticleRelionCtfRefineJob> {
					val jobId = call.parameters.getOrFail("jobId")
					return call.authJob(jobId, permission)
				}

				get("relion/CtfRefine/job001/logfile.pdf") {
					call.respondExceptions {

						val job = authJob(ProjectPermission.Read).job
						val path = job.dir / "relion" / "CtfRefine" / "job001" / "logfile.pdf"
						if (path.exists()) {
							call.respondFile(path, ContentType.Application.Pdf)
						} else {
							call.respond(HttpStatusCode.NotFound)
						}
					}
				}

				get("relion/CtfRefine/job001/logfile/{size}") {
					call.respondExceptions {

						val job = authJob(ProjectPermission.Read).job
						val size = parseSize()
						val imagePath = ensureLogfileThumbnail(job)
							?: return@respondExceptions ImageType.Webp.respondPlaceholder(call, size)
						val cacheKey = WebCacheDir.Keys.output.parameterized("ctfrefine-logfile")
						when {
							imagePath.fileName.toString().endsWith(".webp", ignoreCase = true) ->
								ImageType.Webp.respondSized(call, imagePath, size.info(job.wwwDir, cacheKey))
									?.respondPlaceholder(call, size)
							else ->
								ImageType.Png.respondSized(call, imagePath, size.info(job.wwwDir, cacheKey))
									?.respondPlaceholder(call, size)
						}
					}
				}
			}
		}
	}

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inRefinements: CommonJobData.DataId, args: SingleParticleRelionCtfRefineArgs): SingleParticleRelionCtfRefineData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val upstreamJob = Job.fromIdOrThrow(inRefinements.jobId)
		val outData = upstreamJob.baseConfig.findOutput(inRefinements.dataId)
			?: throw BadRequestException("unknown upstream output ${inRefinements.dataId}")
		if (SingleParticleRelionCtfRefineNodeConfig.inputs.none { candidate ->
			NodeConfigs.isCompatibleConnection(
				upstreamJob.baseConfig, outData,
				SingleParticleRelionCtfRefineNodeConfig, candidate
			)
		}) {
			throw BadRequestException(
				"Relion CTF refinement can only follow Relion refinement, Relion CTF refinement, or Relion Bayesian polishing"
			)
		}

		val job = SingleParticleRelionCtfRefineJob(userId, projectId)
		job.args.next = args
		job.inRefinements = inRefinements
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<SingleParticleRelionCtfRefineJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: SingleParticleRelionCtfRefineArgs?): SingleParticleRelionCtfRefineData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job

		job.args.next = args
		job.update()

		return job.data()
	}

	override suspend fun get(jobId: String): SingleParticleRelionCtfRefineData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		return job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return SingleParticleRelionCtfRefineJob.args().toJson()
	}
}

private suspend fun ensureLogfileThumbnail(job: SingleParticleRelionCtfRefineJob): Path? {
	val pdf = job.dir / "relion" / "CtfRefine" / "job001" / "logfile.pdf"
	val webp = job.dir / "relion" / "CtfRefine" / "job001" / "logfile.webp"
	val pdfMtime = pdf.mtime()
	val webpMtime = webp.mtime()
	if (webp.exists() && (pdfMtime == null || webpMtime != null && webpMtime >= pdfMtime)) {
		return webp
	}
	if (!pdf.exists()) {
		return null
	}
	job.wwwDir.createIfNeeded()
	val dest = job.wwwDir.path / "ctfrefine-logfile-page1.png"
	val destMtime = dest.mtime()
	if (destMtime != null && pdfMtime != null && destMtime >= pdfMtime) {
		return dest
	}
	return if (rasterizePdfFirstPage(pdf, dest, job.wwwDir.osUsername)) dest else null
}

private suspend fun rasterizePdfFirstPage(pdf: Path, destPng: Path, osUsername: String?): Boolean {
	val tmpDir = Files.createTempDirectory("ctfrefine-pdf")
	return try {
		val prefix = tmpDir.resolve("page")
		val produced = tmpDir.resolve("page.png")
		// ImageMagick convert/magick refuse PDFs (policy.xml IsCoderAuthorized).
		// Ghostscript and pdftoppm can rasterize page 1 without that policy.
		val commands = listOf(
			listOf(
				"gs", "-dSAFER", "-dBATCH", "-dNOPAUSE",
				"-dFirstPage=1", "-dLastPage=1",
				"-sDEVICE=png16m", "-r72",
				"-sOutputFile=${produced}", pdf.toString()
			),
			listOf("pdftoppm", "-png", "-f", "1", "-l", "1", "-singlefile", "-r", "72", pdf.toString(), prefix.toString()),
		)
		for (cmd in commands) {
			try {
				val process = ProcessBuilder(cmd)
					.redirectErrorStream(true)
					.start()
				process.inputStream.bufferedReader().readText()
				if (process.waitFor() == 0 && produced.exists()) {
					destPng.writeBytesAs(osUsername, produced.readBytes())
					return true
				}
			} catch (_: Exception) {
				// try the next converter
			}
		}
		false
	} finally {
		tmpDir.toFile().deleteRecursively()
	}
}
