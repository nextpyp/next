package edu.duke.bartesaghi.micromon.sessions

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.cluster.slurm.toSbatchArgs
import edu.duke.bartesaghi.micromon.linux.userprocessor.WebCacheDir
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeStringAs
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.remote.ServiceException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.nio.file.Path
import kotlin.io.path.div


/**
 * A lightweight, one-off gain reference check for a session, runnable before the session is started.
 *
 * Runs the same `gyp` (pypgain) job that project raw-data blocks use, in its own folder under the
 * session, since pypgain deletes every other file in its working directory.
 * Status comes straight from the cluster job log, so no owner listener is needed.
 */
object SessionGainCheck {

	/** Cluster name for the job; anything that isn't a session daemon shows up in the session jobs panel. */
	const val CLUSTER_NAME = "pyp_gainref"

	private val json = Json { ignoreUnknownKeys = true }

	fun dir(session: Session): Path =
		session.dir / "gain_check"

	/** Outside [dir], so pypgain's cleanup doesn't delete it. Also records the orientation the previews used. */
	fun paramsPath(session: Session): Path =
		session.dir / "pyp_params.gaincheck.toml"

	fun gainCorrectedPath(session: Session): Path = dir(session) / "gain_corrected.webp"
	fun frameAveragePath(session: Session): Path = dir(session) / "frame_average.webp"
	fun gainReferencePath(session: Session): Path = dir(session) / "gain_reference.webp"
	fun gainCheckPath(session: Session): Path = dir(session) / "gain_check.json"

	/** Resized image cache; pypgain's cleanup only removes top-level files, so this survives runs. */
	fun wwwDir(session: Session): WebCacheDir =
		WebCacheDir(dir(session) / "www", null)

	private fun latestJob(session: Session): Pair<ClusterJob, ClusterJob.Log?>? =
		ClusterJob.find(session.idOrThrow, clusterName = CLUSTER_NAME)
			.map { it to it.getLog() }
			.maxByOrNull { (_, log) -> log?.submittedTimestamp() ?: 0L }

	suspend fun launch(session: Session, valuesToml: ArgValuesToml) {

		// one at a time
		val latest = latestJob(session)
		if (latest != null && latest.second?.isTerminal() != true) {
			throw ServiceException("A gain check is already running for this session")
		}

		val pypArgs = session.launchArgValues(valuesToml)
		if (pypArgs.dataPath.isNullOrBlank()) {
			throw ServiceException("Set the raw data location (Raw data tab) before checking the gain reference")
		}
		pypArgs.dataMode = when (session) {
			is SingleParticleSession -> "spr"
			is TomographySession -> "tomo"
			else -> throw ServiceException("unsupported session type: ${session::class.simpleName}")
		}

		// start from a clean folder, so a failed run doesn't show the previous run's images
		val dir = dir(session)
		dir.deleteDirRecursively()
		dir.createDirsIfNeeded()

		// write the parameters file (as the service account, like the session daemons)
		val paramsPath = paramsPath(session)
		paramsPath.writeStringAs(null, pypArgs.toToml())

		Pyp.gyp.launch(
			userId = null,
			osUsername = null, // NOTE: use the service acct for session things
			webName = "Check gain reference",
			clusterName = CLUSTER_NAME,
			owner = session.idOrThrow,
			ownerListener = null,
			dir = dir,
			args = listOf("-params_file=$paramsPath"),
			launchArgs = pypArgs.toSbatchArgs(),
			template = pypArgs.slurmTemplateFor(SlurmResourceSection.Launch),
			loginId = session.slurmLogin
		)
	}

	fun status(session: Session): SessionGainCheckStatus {

		val (job, log) = latestJob(session)
			?: return SessionGainCheckStatus(runStatus = null)

		val runStatus = log?.runStatus() ?: RunStatus.Waiting

		// the orientation the previews were made with
		val usedValues = paramsPath(session)
			.takeIf { it.exists() }
			?.let { path ->
				try {
					path.readString().toArgValues(Backend.instance.pypArgsWithMicromon)
				} catch (t: Throwable) {
					Backend.log.warn("failed to read $path", t)
					null
				}
			}

		val gainCheck = gainCheckPath(session)
			.takeIf { it.exists() }
			?.let { path ->
				try {
					json.decodeFromString<GainCheckData>(path.readString())
				} catch (t: Throwable) {
					Backend.log.warn("failed to read $path", t)
					null
				}
			}

		return SessionGainCheckStatus(
			runStatus = runStatus,
			clusterJobId = job.idOrThrow,
			submittedTimestamp = log?.submittedTimestamp(),
			finishedTimestamp = log?.finishedTimestamp(),
			hasImages = gainCorrectedPath(session).exists(),
			gainCheck = gainCheck,
			gainFliph = usedValues?.gainFliph ?: false,
			gainFlipv = usedValues?.gainFlipv ?: false,
			gainRotation = usedValues?.gainRotation ?: 0,
			hadGainReference = usedValues?.hasGainReference ?: false,
		)
	}
}
