package edu.duke.bartesaghi.micromon.cluster

import edu.duke.bartesaghi.micromon.mongo.Database
import java.nio.file.Paths

/**
 * When the last job pinned to an older container finishes, ask the host
 * `nextpyp prune --when-idle` to delete that container. Jobs still using it,
 * and jobs that follow the live symlink, are left alone. The shell command
 * refuses the delete if its own job query disagrees.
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

	fun afterJobEnded(jobId: String) {
		try {
			if (!lastHolderFinished(liveName(), remainingPaths(jobId))) {
				return
			}
			val bin = System.getenv("NEXTPYP_BIN") ?: "nextpyp"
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
		} catch (t: Throwable) {
			System.err.println("Could not prune the previous container: ${t.message ?: t::class.simpleName}")
		}
	}
}
