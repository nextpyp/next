package edu.duke.bartesaghi.micromon.cluster

import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.linux.Command
import edu.duke.bartesaghi.micromon.linux.hostprocessor.UnavailableError
import edu.duke.bartesaghi.micromon.mongo.Database
import kotlinx.coroutines.runBlocking
import java.nio.file.Paths

/**
 * When the last job pinned to an older container finishes, ask the host
 * `nextpyp prune --when-idle` to delete that container. Jobs still using it,
 * and jobs that follow the live symlink, are left alone. The shell command
 * refuses the delete if its own job query disagrees.
 *
 * The website runs inside Apptainer, so the command is run through the
 * host-processor. NEXTPYP_BIN names the host nextpyp path; start exports it.
 */
object PreviousContainerPrune {

	fun holdsOlderContainer(path: String?, liveName: String?): Boolean {
		if (path.isNullOrBlank()) {
			return false
		}
		val name = Paths.get(path).fileName?.toString() ?: return false
		return liveName == null || name != liveName
	}

	fun lastHolderFinished(liveName: String?, remainingPaths: List<String?>): Boolean =
		remainingPaths.none { holdsOlderContainer(it, liveName) }

	fun liveName(): String? {
		return try {
			val path = Container.pinnedPath("pyp") ?: return null
			Paths.get(path).fileName?.toString()
		} catch (t: Throwable) {
			null
		}
	}

	fun remainingPaths(exceptJobId: String): List<String?> {
		val paths = ArrayList<String?>()
		for (doc in Database.instance.cluster.log.findParentsWithoutResult()) {
			if (doc.getString("submitFailure") != null) {
				continue
			}
			val id = doc.getString("_id") ?: continue
			if (id == exceptJobId) {
				continue
			}
			val history = doc.get("history") as? List<*> ?: continue
			val last = history.lastOrNull() as? List<*> ?: continue
			val statusId = last.getOrNull(0) as? String ?: continue
			if (statusId == "ended" || statusId == "finished" || statusId == "abandoned") {
				continue
			}
			paths.add(ClusterJob.get(id)?.containerPath)
		}
		return paths
	}

	fun nextpypBin(fromEnv: String? = System.getenv("NEXTPYP_BIN")): String =
		fromEnv?.takeIf { it.isNotBlank() } ?: "nextpyp"

	fun afterJobEnded(jobId: String) {
		try {
			if (!lastHolderFinished(liveName(), remainingPaths(jobId))) {
				return
			}
			val bin = nextpypBin()
			try {
				val result = runBlocking { pruneOnHost(bin) }
				if (result.exitCode != null && result.exitCode != 0) {
					System.err.println("nextpyp prune --when-idle exited ${result.exitCode}")
					if (result.console.isNotBlank()) {
						System.err.println(result.console.trim())
					}
				}
			} catch (_: UnavailableError) {
				// Tests and hosts without a host processor fall back to a direct exec.
				val process = ProcessBuilder(bin, "prune", "--when-idle")
					.redirectErrorStream(true)
					.start()
				val output = process.inputStream.bufferedReader().readText()
				val code = process.waitFor()
				if (code != 0) {
					System.err.println("nextpyp prune --when-idle exited $code")
					if (output.isNotBlank()) {
						System.err.println(output.trim())
					}
				}
			}
		} catch (t: Throwable) {
			System.err.println("Could not prune the previous container: ${t.message ?: t::class.simpleName}")
		}
	}

	private suspend fun pruneOnHost(bin: String) =
		Backend.instance.hostProcessor.execStream(
			Command(bin, "prune", "--when-idle"),
			stdout = true,
			stderr = true
		).run()
}
