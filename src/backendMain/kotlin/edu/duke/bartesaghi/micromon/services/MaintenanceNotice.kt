package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.Config
import java.nio.file.Files

/**
 * Text for the banner shown while nextpyp maintenance is on.
 * The file is written by the administrator. A missing file means jobs are not paused.
 */
object MaintenanceNotice {

	const val clearCommand = "nextpyp maintenance off"

	fun message(body: String?): String? {
		if (body == null) {
			return null
		}
		val detail = body.trim()
		return buildString {
			append("New jobs are paused.")
			if (detail.isNotEmpty()) {
				append("\n")
				append(detail)
			}
			append("\nClear it with: ")
			append(clearCommand)
		}
	}

	fun read(): String? {
		val path = try {
			Config.instance.web.sharedExecDir.resolve("maintenance")
		} catch (t: Throwable) {
			return null
		}
		if (!Files.isRegularFile(path)) {
			return null
		}
		val body = try {
			Files.readString(path)
		} catch (t: Throwable) {
			""
		}
		return message(body)
	}
}
