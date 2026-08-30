package edu.duke.bartesaghi.micromon.pyp

/**
 * Parses `3-foldedness(N) = V` lines from 3DAVG mode-1 (`MPI_Classification`) logs.
 *
 * The binary prints a 0-based class index. Values returned here are keyed by the
 * 1-based class numbers used on the Class Selection tiles.
 */
object SvaThreefoldedness {

	const val METADATA_LABEL = "3-foldedness"

	private val LINE = Regex(
		"""3-foldedness\(\s*(?:class\s+)?(\d+)\s*\)\s*=\s*([-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?)"""
	)
	private val MODE_1 = Regex("""\(\s*mode\s*1\s*\)""", RegexOption.IGNORE_CASE)
	private val ITERATION = Regex("""Iteration\s+(\d+)""", RegexOption.IGNORE_CASE)

	data class Hit(
		/** 0-based class index as printed by MPI_Classification */
		val classIndex: Int,
		val value: Double
	) {
		val classNum: Int get() = classIndex + 1
	}

	fun parseLine(line: String): Hit? {
		val match = LINE.find(line) ?: return null
		val classIndex = match.groupValues[1].toIntOrNull() ?: return null
		val value = match.groupValues[2].toDoubleOrNull() ?: return null
		return Hit(classIndex, value)
	}

	fun parse(text: String): List<Hit> =
		text.lineSequence().mapNotNull { parseLine(it) }.toList()

	/** Last printed value for each 1-based class, so a later iteration overwrites an earlier one. */
	fun latestByClass(text: String): Map<Int, Double> =
		latestByClass(text.lineSequence())

	fun latestByClass(lines: Sequence<String>): Map<Int, Double> {
		val out = linkedMapOf<Int, Double>()
		for (line in lines) {
			val hit = parseLine(line) ?: continue
			out[hit.classNum] = hit.value
		}
		return out
	}

	fun looksLikeMode1(webName: String?, clusterName: String? = null): Boolean {
		if (webName != null && MODE_1.containsMatchIn(webName)) {
			return true
		}
		return clusterName == "svarun" && webName?.contains("mode 1", ignoreCase = true) == true
	}

	fun iterationFromName(webName: String?): Int? {
		if (webName == null) return null
		return ITERATION.find(webName)?.groupValues?.getOrNull(1)?.toIntOrNull()
	}
}
