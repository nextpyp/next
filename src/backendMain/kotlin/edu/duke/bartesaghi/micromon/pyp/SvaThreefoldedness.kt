package edu.duke.bartesaghi.micromon.pyp

/**
 * Parses per-class 3-fold / reference-distance scores from 3DAVG mode-1
 * (`MPI_Classification`) logs.
 *
 * Iteration 1 prints `3-foldedness(N) = V`. Later classify iterations compare
 * the new averages to the previous reference and print
 * `Distances to …: (0,N)` plus a `[ v0 v1 … ]` vector instead.
 *
 * The binary uses a 0-based class index. Values returned here are keyed by the
 * 1-based class numbers used on the tiles.
 */
object SvaThreefoldedness {

	const val METADATA_LABEL = "3-fold symmetry score"
	const val DISTANCE_LABEL = "Distance to reference"

	data class Scores(
		val values: Map<Int, Double> = emptyMap(),
		val label: String = METADATA_LABEL
	) {
		fun isNotEmpty(): Boolean = values.isNotEmpty()
		fun isEmpty(): Boolean = values.isEmpty()

		companion object {
			val Empty = Scores()
		}
	}

	private val LINE = Regex(
		"""3-foldedness\(\s*(?:class\s+)?(\d+)\s*\)\s*=\s*([-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?)"""
	)
	private val DISTANCES_HEADER = Regex(
		"""Distances to\s+\S+:\s*\(\s*(\d+)\s*,\s*(\d+)\s*\)"""
	)
	private val NUMBER = Regex(
		"""[-+]?(?:\d+\.\d+|\.\d+)(?:[eE][-+]?\d+)?"""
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
		latestScores(text).values

	fun latestByClass(lines: Sequence<String>): Map<Int, Double> =
		latestScores(lines).values

	fun latestScores(text: String): Scores =
		latestScores(text.lineSequence())

	fun latestScores(lines: Sequence<String>): Scores {
		val folded = linkedMapOf<Int, Double>()
		var pendingCount: Int? = null
		val pendingNums = ArrayList<Double>()
		var lastDistances = linkedMapOf<Int, Double>()

		fun flushDistances() {
			val n = pendingCount ?: return
			if (pendingNums.size >= n) {
				val next = linkedMapOf<Int, Double>()
				for (i in 0 until n) {
					next[i + 1] = pendingNums[i]
				}
				lastDistances = next
			}
			pendingCount = null
			pendingNums.clear()
		}

		for (line in lines) {
			parseLine(line)?.let { folded[it.classNum] = it.value }
			val header = DISTANCES_HEADER.find(line)
			if (header != null) {
				flushDistances()
				val lo = header.groupValues[1].toInt()
				val hi = header.groupValues[2].toInt()
				pendingCount = (hi - lo + 1).coerceAtLeast(0)
				pendingNums.clear()
				val after = line.substring(header.range.last + 1)
				NUMBER.findAll(after).forEach { pendingNums.add(it.value.toDouble()) }
				if (pendingCount == 0 || pendingNums.size >= pendingCount!!) {
					flushDistances()
				}
				continue
			}
			if (pendingCount != null) {
				NUMBER.findAll(line).forEach { pendingNums.add(it.value.toDouble()) }
				if (pendingNums.size >= pendingCount!!) {
					flushDistances()
				}
			}
		}
		flushDistances()
		return when {
			folded.isNotEmpty() -> Scores(folded, METADATA_LABEL)
			lastDistances.isNotEmpty() -> Scores(lastDistances, DISTANCE_LABEL)
			else -> Scores.Empty
		}
	}

	fun labelFor(scores: Scores, iteration: Int = 1): String =
		when {
			scores.isNotEmpty() -> scores.label
			iteration > 1 -> DISTANCE_LABEL
			else -> METADATA_LABEL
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
