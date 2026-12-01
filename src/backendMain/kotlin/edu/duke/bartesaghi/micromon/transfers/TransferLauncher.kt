package edu.duke.bartesaghi.micromon.transfers

import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.Resources
import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.cluster.CommandsScript
import edu.duke.bartesaghi.micromon.linux.Posix
import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.readStringAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeStringAs
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.pyp.MicromonArgs
import edu.duke.bartesaghi.micromon.pyp.SlurmResourceSection
import edu.duke.bartesaghi.micromon.pyp.slurmTemplateFor
import edu.duke.bartesaghi.micromon.pyp.toArgValues
import edu.duke.bartesaghi.micromon.services.ClusterJobResultType
import edu.duke.bartesaghi.micromon.services.ProjectTransferProgress
import edu.duke.bartesaghi.micromon.cluster.slurm.toSbatchArgs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.nio.file.Paths
import kotlin.io.path.div


/**
 * Runs `nextpyp_bundle.py` as the project's OS user via a cluster job, and
 * copies `progress.json` onto the transfer record until the job ends.
 */
object TransferLauncher {

	private val json = Json { ignoreUnknownKeys = true }

	/**
	 * Sets PY to the first Python that starts and is new enough for the tool.
	 *
	 * The job runs with the user's own PATH, where `python3` can be a conda
	 * install that no longer starts. So the system Python is tried first, and
	 * each candidate has to run before it is chosen.
	 */
	private const val PYTHON_PROBE =
		"PY=; " +
		"for c in /usr/bin/python3 python3 python; do " +
			"if \"\$c\" -I -c 'import sys; sys.exit(sys.version_info < (3, 7))' >/dev/null 2>&1; then PY=\$c; break; fi; " +
		"done; " +
		"if [ -z \"\$PY\" ]; then echo 'No working Python 3.7 or newer was found on this node.' >&2; exit 1; fi; "

	suspend fun launch(
		transfer: ProjectTransfer,
		plan: BundlePlan,
		osUsername: String?,
		userId: String,
		slurmValues: String
	) {
		val work = Paths.get(transfer.workDir ?: throw IllegalStateException("transfer has no work directory"))
		work.createDirsIfNeededAs(osUsername)
		val script = work / "nextpyp_bundle.py"
		script.writeStringAs(osUsername, Resources.readText("/transfers/nextpyp_bundle.py"))
		val planPath = work / "plan.json"
		planPath.writeStringAs(osUsername, plan.toJson())
		val progressPath = work / "progress.json"
		transfer.progressPath = progressPath.toString()
		transfer.save()

		val command = buildString {
			append("export NEXTPYP_PYP_SIF=")
			append(Posix.quote(edu.duke.bartesaghi.micromon.Config.instance.pyp.container.toString()))
			append("; ")
			append(PYTHON_PROBE)
			// -I keeps the user's PYTHONHOME, PYTHONPATH and site packages out of the tool.
			append("\"\$PY\" -I -u ")
			append(Posix.quote(script.toString()))
			append(" --plan ")
			append(Posix.quote(planPath.toString()))
			append(" --progress ")
			append(Posix.quote(progressPath.toString()))
		}
		val slurm = slurmLaunch(slurmValues)
		val clusterJob = ClusterJob(
			osUsername = osUsername,
			userProperties = Database.instance.users.getProperties(userId),
			containerId = null,
			commands = CommandsScript(listOf(command), null),
			dir = work,
			args = slurm.args,
			ownerId = transfer.ownerId,
			ownerListener = ProjectTransfer,
			webName = transfer.label,
			clusterName = "nextpyp_transfer",
			type = "transfer",
			template = slurm.template,
			loginId = Project[transfer.userId, transfer.projectId]?.slurmLogin
		)
		clusterJob.submit()
		transfer.clusterJobId = clusterJob.id
		transfer.status = edu.duke.bartesaghi.micromon.services.ProjectTransferStatus.Running
		transfer.save()
		ProjectTransferEvents.fire(transfer.toData())
		watch(transfer.id)
	}

	fun watch(transferId: String) {
		Backend.instance.scope.launch {
			poll(transferId)
		}
	}

	private suspend fun poll(transferId: String) {
		while (true) {
			delay(2_000)
			// one failed read (eg a brief database error) must not stop the poll for good
			try {
				val transfer = ProjectTransfer.get(transferId) ?: return
				if (!transfer.isActive()) {
					return
				}
				readProgress(transfer)
				val current = ProjectTransfer.get(transferId) ?: return
				if (!current.isActive()) {
					return
				}
				// The script can finish, and the files can be in place, before the cluster
				// job record says the job ended. Waiting on that record is what left the
				// row on Stop after a successful export.
				if (current.copyAlreadyFinished()) {
					ProjectTransfer.ended(current.ownerId, ClusterJobResultType.Success)
					return
				}
				val clusterJobId = current.clusterJobId
				val log = clusterJobId?.let { ClusterJob.getLog(it) }
				if (log != null && log.isTerminal()) {
					val result = log.result?.type ?: log.resultTypeFromHistory()
					ProjectTransfer.ended(current.ownerId, result)
					return
				}
			} catch (t: kotlinx.coroutines.CancellationException) {
				throw t
			} catch (t: Throwable) {
				Backend.log.warn("Transfer $transferId: progress poll failed, retrying", t)
			}
		}
	}

	private suspend fun readProgress(transfer: ProjectTransfer) {
		val path = transfer.progressPath ?: return
		val text = try {
			Paths.get(path).readStringAs(transfer.osUsername)
		} catch (_: Throwable) {
			return
		}
		val tool = try {
			json.decodeFromString<ToolProgress>(text)
		} catch (_: Throwable) {
			return
		}
		transfer.progress = ProjectTransferProgress(
			phase = tool.phase,
			bytesDone = tool.bytesDone,
			bytesTotal = tool.bytesTotal,
			filesDone = tool.filesDone,
			filesTotal = tool.filesTotal,
			docsDone = transfer.progress.docsDone,
			docsTotal = transfer.progress.docsTotal,
			message = tool.message
		)
		if (!transfer.save()) {
			return
		}
		ProjectTransferEvents.fire(transfer.toData())
		if (tool.phase == "failed") {
			val current = ProjectTransfer.get(transfer.id) ?: return
			if (!current.isActive()) {
				return
			}
			current.error = tool.error ?: tool.message ?: "The file copy failed."
			if (!current.save()) {
				return
			}
			ProjectTransfer.ended(transfer.ownerId, ClusterJobResultType.Failure)
		}
	}

	private fun slurmLaunch(values: String): SlurmLaunch {
		if (values.isBlank()) {
			return SlurmLaunch(emptyList(), null)
		}
		val parsed = values.toArgValues(MicromonArgs.args)
		return SlurmLaunch(
			parsed.toSbatchArgs(),
			parsed.slurmTemplateFor(SlurmResourceSection.Launch)
		)
	}

	private data class SlurmLaunch(val args: List<String>, val template: String?)
}


@Serializable
private data class ToolProgress(
	val phase: String = "",
	val bytesDone: Long = 0,
	val bytesTotal: Long = 0,
	val filesDone: Long = 0,
	val filesTotal: Long = 0,
	val message: String? = null,
	val error: String? = null
)
