package edu.duke.bartesaghi.micromon.services

/**
 * Reads version-info.js as data. The file is never executed.
 * The only accepted text is a list of quoted version numbers.
 */
object VersionInfo {

	private val file = Regex(
		"""^(?:var|let|const)?\s*versions\s*=\s*\[(.*)]\s*;\s*$""",
		setOf(RegexOption.DOT_MATCHES_ALL)
	)
	private val token = Regex("""^(?:\d+\.\d+(?:\.\d+)?|latest)$""")

	fun parse(text: String): List<String>? {
		val collapsed = text.replace(Regex("\\s+"), " ").trim()
		if (collapsed.any { it.code !in 32..126 }) {
			return null
		}
		val body = file.matchEntire(collapsed)?.groupValues?.get(1)?.trim() ?: return null
		if (body.isEmpty()) {
			return emptyList()
		}
		val versions = ArrayList<String>()
		for (part in body.split(",")) {
			val item = part.trim()
			if (item.length < 2 || item.first() != '"' || item.last() != '"') {
				return null
			}
			val value = item.substring(1, item.length - 1)
			if (!token.matches(value)) {
				return null
			}
			versions.add(value)
		}
		return versions
	}

	/** The last real version in the list when it is newer than [installed]. */
	fun newer(installed: String?, versions: List<String>): String? {
		val latest = versions.lastOrNull { it != "latest" } ?: return null
		if (installed.isNullOrBlank() || installed == "unknown") {
			return latest
		}
		return if (compare(latest, installed) > 0) latest else null
	}

	fun compare(left: String, right: String): Int {
		val a = left.split(".").map { it.toIntOrNull() ?: 0 }
		val b = right.split(".").map { it.toIntOrNull() ?: 0 }
		val n = maxOf(a.size, b.size)
		for (i in 0 until n) {
			val d = (a.getOrElse(i) { 0 }).compareTo(b.getOrElse(i) { 0 })
			if (d != 0) {
				return d
			}
		}
		return 0
	}
}
