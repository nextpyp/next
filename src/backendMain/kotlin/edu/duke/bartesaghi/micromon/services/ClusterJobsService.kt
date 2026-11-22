package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.cluster.Cluster
import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.cluster.ClusterJobPermission
import edu.duke.bartesaghi.micromon.cluster.arrayElementNames
import edu.duke.bartesaghi.micromon.cluster.authClusterJobOrThrow
import edu.duke.bartesaghi.micromon.cluster.authLocatedClusterJobOrThrow
import edu.duke.bartesaghi.micromon.cluster.containsLogError
import edu.duke.bartesaghi.micromon.cluster.readOutputAs
import edu.duke.bartesaghi.micromon.cluster.seriesLogFileName
import edu.duke.bartesaghi.micromon.cluster.seriesLogPath
import edu.duke.bartesaghi.micromon.cluster.seriesLogTailLines
import edu.duke.bartesaghi.micromon.cluster.slurm.SlurmQueue
import edu.duke.bartesaghi.micromon.cluster.takeTailLines
import edu.duke.bartesaghi.micromon.linux.userprocessor.readStringAs
import io.ktor.application.ApplicationCall
import io.ktor.features.BadRequestException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope


actual class ClusterJobsService : IClusterJobsService {

	@Inject
	lateinit var call: ApplicationCall


	override suspend fun log(clusterJobId: String): ClusterJobLog = sanitizeExceptions {

		// authenticate the user for this job
		val user = call.authOrThrow()
		val clusterJob = user.authClusterJobOrThrow(ClusterJobPermission.Read, clusterJobId)

		val data = try {
			clusterJob.toData()
		} catch (t: Throwable) {
			Backend.log.error("Could not build the log for $clusterJobId", t)
			return ClusterJobLog(
				representativeCommand = "",
				commandParams = null,
				submitFailure = t.message ?: "Could not read the log",
				template = null,
				launchScript = null,
				launchResult = null,
				resultType = null,
				exitCode = null,
				log = null,
				arraySize = null,
				failedArrayIds = emptyList()
			)
		}
		// The finished output is copied into the database when the job ends. Until then, SLURM
		// is still writing the file, which is what a running copy/import/export has to show.
		if (!data.log.isNullOrBlank() || clusterJob.commands.isArray) {
			return data
		}
		val fileOut = try {
			// a running job can already have written more than the website should load at once
			clusterJob.outPath().let { it.readOutputAs(clusterJob.osUsername).text(it) }
		} catch (_: Throwable) {
			null
		}
		if (fileOut.isNullOrBlank()) {
			return data
		}
		val liveLog = try {
			fileOut.collapseProgress()
		} catch (t: Throwable) {
			Backend.log.warn("Could not tidy the live log for $clusterJobId", t)
			fileOut
		}
		return ClusterJobLog(
			representativeCommand = data.representativeCommand,
			commandParams = data.commandParams,
			submitFailure = data.submitFailure,
			template = data.template,
			launchScript = data.launchScript,
			launchResult = data.launchResult,
			resultType = data.resultType,
			exitCode = data.exitCode,
			log = liveLog,
			arraySize = data.arraySize,
			failedArrayIds = data.failedArrayIds
		)
	}

	override suspend fun arrayLog(clusterJobId: String, arrayId: Int, seriesName: String?): ClusterJobArrayLog = sanitizeExceptions {

		// The command list is one line per file. A series log only needs the project directory.
		val user = call.authOrThrow()
		val clusterJob = user.authLocatedClusterJobOrThrow(ClusterJobPermission.Read, clusterJobId)

		// The series file is the small one. The Mongo document's combined output is every series in
		// the bundle, so it is read only when that file is missing, or when no series was asked for.
		val series = seriesName?.let { clusterJob.readSeriesLog(it) }
		if (series != null) {
			return ClusterJobArrayLog(null, null, series.collapseProgress())
		}
		val log = clusterJob.getLog(arrayId)
		val text = if (seriesName != null) {
			log?.result?.out?.takeTailLines(seriesLogTailLines)?.let { tail ->
				"(Per-series log was not found. Showing the last $seriesLogTailLines lines of this element's combined output.)\n$tail"
			}
		} else {
			log?.result?.out
		}

		return ClusterJobArrayLog(log?.result?.type, log?.result?.exitCode, text?.collapseProgress())
	}

	override suspend fun arrayElementNames(clusterJobId: String): ClusterJobArrayElementNames = sanitizeExceptions {

		// authenticate the user for this job
		val user = call.authOrThrow()
		val clusterJob = user.authClusterJobOrThrow(ClusterJobPermission.Read, clusterJobId)

		return ClusterJobArrayElementNames(clusterJob.commands.arrayElementNames())
	}

	override suspend fun seriesNames(clusterJobId: String, arrayId: Int, errorsOnly: Boolean): ClusterJobSeriesNames = sanitizeExceptions {

		val user = call.authOrThrow()
		val clusterJob = user.authLocatedClusterJobOrThrow(ClusterJobPermission.Read, clusterJobId)
		if (arrayId < 1) {
			throw BadRequestException("Invalid array element")
		}
		val names = ClusterJob.seriesFileNames(clusterJobId, arrayId)
		if (!errorsOnly) {
			return ClusterJobSeriesNames(names)
		}
		val withErrors = try {
			clusterJob.namesWithLogErrors(names)
		} catch (t: Throwable) {
			Backend.log.warn("Could not scan series logs for errors in $clusterJobId element $arrayId", t)
			names
		}
		return ClusterJobSeriesNames(withErrors)
	}

	/** Files in [names] whose own log contains an error record. */
	private suspend fun ClusterJob.namesWithLogErrors(names: List<String>): List<String> =
		coroutineScope {
			names.chunked(32).flatMap { chunk ->
				chunk.map { name ->
					async(Dispatchers.IO) {
						if (seriesLogHasError(name)) name else null
					}
				}.awaitAll().filterNotNull()
			}
		}

	private suspend fun ClusterJob.seriesLogHasError(name: String): Boolean {
		val fileName = seriesLogFileName(name) ?: return false
		val path = seriesLogPath(dir, fileName)
		try {
			if (java.nio.file.Files.isRegularFile(path)) {
				return path.containsLogError()
			}
		} catch (_: Throwable) {
			// the process cannot read the file itself; the user processor might
		}
		val text = try {
			path.readStringAs(osUsername)
		} catch (_: Throwable) {
			return false
		}
		return text.containsLogError()
	}

	/**
	 * pyp tees each tilt series to `log/{name}.log` under the project. A bundle runs several of those
	 * in one array element, so this is the file for one of them rather than the combined stdout.
	 *
	 * A name that is not a single path segment is rejected. A file that cannot be read returns null,
	 * and the caller falls back to a tail of the combined output.
	 */
	private suspend fun ClusterJob.readSeriesLog(seriesName: String): String? {
		val fileName = seriesLogFileName(seriesName)
			?: throw BadRequestException("Invalid series name")
		val path = seriesLogPath(dir, fileName)
		return try {
			path.readStringAs(osUsername)
		} catch (t: Throwable) {
			Backend.log.info("Per-series log for $seriesName was not readable at $path", t)
			null
		}
	}

	override suspend fun waitingReason(clusterJobId: String): String = sanitizeExceptions {

		// authenticate the user for this job
		val user = call.authOrThrow()
		val clusterJob = user.authClusterJobOrThrow(ClusterJobPermission.Read, clusterJobId)

		return try {
			Cluster.waitingReason(clusterJob)
		} catch (t: Throwable) {
			Backend.log.warn("Could not read the cluster status for $clusterJobId", t)
			"Could not ask the cluster about this job."
		}
	}

	override suspend fun queue(): List<SlurmQueueRow> = sanitizeExceptions {

		val user = call.authOrThrow()
		return SlurmQueue.list(user)
	}
}
