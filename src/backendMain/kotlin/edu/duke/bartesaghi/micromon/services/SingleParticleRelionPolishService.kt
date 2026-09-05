package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.linux.userprocessor.WebCacheDir
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeBytesAs
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionPolishNodeConfig
import io.ktor.application.*
import io.ktor.features.BadRequestException
import io.ktor.routing.*
import io.ktor.util.*
import io.ktor.util.pipeline.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText


actual class SingleParticleRelionPolishService : ISingleParticleRelionPolishService, Service {

	companion object {

		fun init(routing: Routing) {

			routing.route("kv/node/${SingleParticleRelionPolishNodeConfig.ID}/{jobId}") {

				fun PipelineContext<Unit, ApplicationCall>.authJob(permission: ProjectPermission): AuthInfo<SingleParticleRelionPolishJob> {
					val jobId = call.parameters.getOrFail("jobId")
					return call.authJob(jobId, permission)
				}

				get("plot/{plotId}/{size}") {
					call.respondExceptions {

						val job = authJob(ProjectPermission.Read).job
						val plotId = call.parameters.getOrFail("plotId")
						val size = parseSize()
						val imagePath = ensurePolishPlotImage(job, plotId)
							?: return@respondExceptions ImageType.Webp.respondPlaceholder(call, size)
						val cacheKey = WebCacheDir.Keys.output.parameterized("polish-$plotId")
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

	override suspend fun addNode(userId: String, projectId: String, inRefinements: CommonJobData.DataId, args: SingleParticleRelionPolishArgs): SingleParticleRelionPolishData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val upstreamJob = Job.fromIdOrThrow(inRefinements.jobId)
		val outData = upstreamJob.baseConfig.findOutput(inRefinements.dataId)
			?: throw BadRequestException("unknown upstream output ${inRefinements.dataId}")
		if (SingleParticleRelionPolishNodeConfig.inputs.none { candidate ->
			NodeConfigs.isCompatibleConnection(
				upstreamJob.baseConfig, outData,
				SingleParticleRelionPolishNodeConfig, candidate
			)
		}) {
			throw BadRequestException(
				"Relion Bayesian polishing can only follow Relion refinement, Relion CTF refinement, or Relion Bayesian polishing"
			)
		}

		val job = SingleParticleRelionPolishJob(userId, projectId)
		job.args.next = args
		job.inRefinements = inRefinements
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<SingleParticleRelionPolishJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: SingleParticleRelionPolishArgs?): SingleParticleRelionPolishData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job

		job.args.next = args
		job.update()

		return job.data()
	}

	override suspend fun get(jobId: String): SingleParticleRelionPolishData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		return job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return SingleParticleRelionPolishJob.args().toJson()
	}
}

private val POLISH_PLOT_ID = Regex("^[A-Za-z0-9._-]+$")

fun polishJobDir(job: SingleParticleRelionPolishJob): Path =
	job.dir / "relion" / "Polish" / "job001"

fun listRelionPolishPlots(job: SingleParticleRelionPolishJob): List<RelionPolishPlot> {
	val dir = polishJobDir(job)
	if (!dir.exists()) {
		return emptyList()
	}
	val plots = ArrayList<RelionPolishPlot>()
	if (polishPlotSource(dir, "bfactors") != null) {
		plots.add(RelionPolishPlot("bfactors", "B-factors", "summary"))
	}
	if (polishPlotSource(dir, "scalefactors") != null) {
		plots.add(RelionPolishPlot("scalefactors", "Scale factors", "summary"))
	}
	val tracks = dir / "Micrographs"
	if (tracks.exists()) {
		tracks.toFile().listFiles()
			?.filter { it.isFile && it.name.endsWith("_tracks.eps") }
			?.sortedBy { it.name }
			?.forEach { file ->
				val name = file.name.removeSuffix("_tracks.eps")
				plots.add(RelionPolishPlot("track-$name", name, "track"))
			}
	}
	return plots
}

private fun polishPlotSource(dir: Path, plotId: String): Path? {
	if (!POLISH_PLOT_ID.matches(plotId)) {
		return null
	}
	val eps = when {
		plotId == "bfactors" || plotId == "scalefactors" -> dir / "$plotId.eps"
		plotId.startsWith("track-") -> dir / "Micrographs" / "${plotId.removePrefix("track-")}_tracks.eps"
		else -> return null
	}
	return eps.takeIf { it.isRegularFile() }
}

private suspend fun ensurePolishPlotImage(job: SingleParticleRelionPolishJob, plotId: String): Path? {
	val dir = polishJobDir(job)
	val eps = polishPlotSource(dir, plotId) ?: return null
	for (candidate in listOf(eps.resolveSibling(eps.name.removeSuffix(".eps") + ".webp"), eps.resolveSibling(eps.name.removeSuffix(".eps") + ".png"))) {
		if (candidate.isRegularFile()) {
			val epsMtime = eps.mtime()
			val candMtime = candidate.mtime()
			if (epsMtime == null || candMtime == null || candMtime >= epsMtime) {
				return candidate
			}
		}
	}
	job.wwwDir.createIfNeeded()
	val dest = job.wwwDir.path / "polish-$plotId.png"
	val destMtime = dest.mtime()
	val epsMtime = eps.mtime()
	if (dest.isRegularFile() && destMtime != null && epsMtime != null && destMtime >= epsMtime) {
		return dest
	}
	return if (rasterizeEps(eps, dest, job.wwwDir.osUsername)) dest else null
}

private fun sanitizeRelionEps(eps: Path, dest: Path): Path {
	val text = eps.readText()
	if (!text.contains("nan", ignoreCase = true)) {
		return eps
	}
	dest.writeText(text.replace(Regex("(?i)-nan|\\bnan\\b"), "0"))
	return dest
}

private suspend fun rasterizeEps(eps: Path, destPng: Path, osUsername: String?): Boolean {
	val tmpDir = Files.createTempDirectory("polish-eps")
	return try {
		val produced = tmpDir.resolve("plot.png")
		val source = sanitizeRelionEps(eps, tmpDir.resolve("plot.eps"))
		val commands = listOf(
			listOf(
				"gs", "-dSAFER", "-dBATCH", "-dNOPAUSE",
				"-sDEVICE=png16m", "-r120", "-dEPSCrop",
				"-sOutputFile=$produced", source.toString()
			),
			listOf("pdftocairo", "-png", "-singlefile", "-r", "120", source.toString(), tmpDir.resolve("plot").toString()),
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
