package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.Config
import java.nio.file.Files
import java.nio.file.Path

/**
 * What the website says while the compute container is not ready to run.
 * containers/fetch-status.json is written by the administrator during the download.
 */
object ContainerFetch {

	const val watchCommand = "nextpyp fetch-status --watch"
	const val resumeCommand = "nextpyp fetch-containers"

	data class Status(
		val state: String,
		val bytes: Long = 0,
		val total: Long = 0,
		val error: String = ""
	)

	fun parse(text: String): Status? {
		val state = Regex(""""state"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
			?: return null
		val bytes = Regex(""""bytes"\s*:\s*(\d+)""").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0
		val total = Regex(""""total"\s*:\s*(\d+)""").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0
		val error = Regex(""""error"\s*:\s*"([^"]*)"""").find(text)?.groupValues?.get(1) ?: ""
		return Status(state, bytes, total, error)
	}

	fun read(dir: Path): Status? {
		val path = dir.resolve("fetch-status.json")
		if (!Files.isRegularFile(path)) {
			return null
		}
		val text = try {
			Files.readString(path)
		} catch (t: Throwable) {
			return null
		}
		return parse(text)
	}

	/**
	 * Job-launch text. Null when jobs are allowed to start.
	 *
	 * Jobs run the container at pyp.sif. While that file exists, jobs can start, whatever the
	 * fetch status says: the status also describes the download of the next version's
	 * container, a checksum of a staged file, or a stale record left by a crash, and none of
	 * those takes the live container away. Only a missing container blocks jobs.
	 */
	fun blockMessage(status: Status?, containerExists: Boolean): String? {
		if (containerExists) {
			return null
		}
		return when (status?.state) {
			"downloading" -> explain(status)
			"verifying" -> explain(status)
			"failed" -> explain(status)
			"verified" -> "The compute container was marked verified, but the container file is missing."
			else -> "The compute container is not installed yet. Jobs cannot start until it is downloaded and verified."
		}
	}

	/** One sentence for the Setup tab. The command is shown separately. */
	fun explain(status: Status): String {
		val progress = progress(status)
		return when (status.state) {
			"downloading" -> "The compute container is still downloading${progress}. Jobs cannot start until it is verified."
			"verifying" -> "The compute container is being checked${progress}. Jobs cannot start until that check passes."
			"failed" -> {
				val why = status.error.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""
				"The compute container download failed$why. Resume it with: $resumeCommand"
			}
			else -> "The compute container is ${status.state}. Jobs cannot start until it is verified."
		}
	}

	/** Banner text. The watch command stays off this; the progress bar carries the amounts. */
	fun banner(status: Status?, containerExists: Boolean): ContainerNotice? {
		if (status == null) {
			if (containerExists) {
				return null
			}
			return ContainerNotice(
				message = "The compute container is not installed yet. Jobs cannot start until it is downloaded and verified.",
				state = "missing"
			)
		}
		// With a container installed, the banner describes the download of the next one; jobs
		// keep running (see blockMessage). Without one, it says why jobs cannot start.
		val message = when (status.state) {
			"downloading" ->
				if (containerExists) "The next compute container is still downloading. Jobs keep using the installed one."
				else "The compute container is still downloading. Jobs cannot start until it is verified."
			"verifying" ->
				if (containerExists) "The next compute container is being checked. Jobs keep using the installed one."
				else "The compute container is being checked. Jobs cannot start until that check passes."
			"failed" ->
				if (containerExists) "The download of the next compute container failed. Jobs keep using the installed one. Resume it with: $resumeCommand"
				else explain(status)
			"verified" -> {
				if (containerExists) {
					return null
				}
				"The compute container was marked verified, but the container file is missing."
			}
			else -> {
				if (containerExists) {
					return null
				}
				"The compute container is ${status.state}. Jobs cannot start until it is verified."
			}
		}
		return ContainerNotice(
			message = message,
			state = status.state,
			bytes = status.bytes,
			total = status.total
		)
	}

	/**
	 * Why jobs can't start now, or null when they can. Same test as the submit check in
	 * Cluster: only a missing container blocks jobs, not the download of the next one
	 * (which [notice] still reports for the banner).
	 */
	fun launchBlockMessage(): String? {
		val config = try {
			Config.instance
		} catch (t: Throwable) {
			return null
		}
		if (config.pyp.mock != null) {
			return null
		}
		val status = try {
			read(config.web.sharedExecDir.resolve("containers"))
		} catch (t: Throwable) {
			null
		}
		val exists = try {
			Files.exists(config.pyp.container)
		} catch (t: Throwable) {
			false
		}
		return blockMessage(status, exists)
	}

	fun notice(): ContainerNotice? {
		val config = try {
			Config.instance
		} catch (t: Throwable) {
			return null
		}
		if (config.pyp.mock != null) {
			return null
		}
		val status = try {
			read(config.web.sharedExecDir.resolve("containers"))
		} catch (t: Throwable) {
			null
		}
		val exists = try {
			Files.exists(config.pyp.container)
		} catch (t: Throwable) {
			false
		}
		return banner(status, exists)
	}

	private fun progress(status: Status): String {
		if (status.total > 0) {
			val left = (status.total - status.bytes).coerceAtLeast(0)
			return " (${formatBytes(status.bytes)} of ${formatBytes(status.total)}, ${formatBytes(left)} left)"
		}
		if (status.bytes > 0) {
			return " (${formatBytes(status.bytes)} so far)"
		}
		return ""
	}

	internal fun formatBytes(bytes: Long): String =
		formatFetchBytes(bytes)
}
