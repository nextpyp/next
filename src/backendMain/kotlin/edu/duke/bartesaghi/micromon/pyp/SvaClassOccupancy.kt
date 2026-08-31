package edu.duke.bartesaghi.micromon.pyp

/**
 * Parses `Class N(count):` membership lines from 3DAVG mode-1 (`MPI_Classification`) logs.
 *
 * The binary prints a 0-based class index and the number of particles it assigned
 * to that class. `cutOffset` on `*_classes.txt` is not a reliable occupancy: class 0
 * shares the default value with particles that were never assigned.
 *
 * Values returned here are keyed by the 1-based class numbers used on the tiles.
 */
object SvaClassOccupancy {

	/** Mongo / substring needle that hits the membership header without matching 3-foldedness. */
	const val LOG_NEEDLE = """Class \d+\("""

	private val LINE = Regex(
		"""Class\s+(\d+)\s*\(\s*(\d+)\s*\)\s*:"""
	)

	data class Hit(
		/** 0-based class index as printed by MPI_Classification */
		val classIndex: Int,
		val numParticles: Int
	) {
		val classNum: Int get() = classIndex + 1
	}

	fun parseLine(line: String): Hit? {
		val match = LINE.find(line) ?: return null
		val classIndex = match.groupValues[1].toIntOrNull() ?: return null
		val numParticles = match.groupValues[2].toIntOrNull() ?: return null
		return Hit(classIndex, numParticles)
	}

	fun parse(text: String): List<Hit> =
		text.lineSequence().mapNotNull { parseLine(it) }.toList()

	/** Last printed count for each 1-based class, so a later iteration overwrites an earlier one. */
	fun latestByClass(text: String): Map<Int, Int> =
		latestByClass(text.lineSequence())

	fun latestByClass(lines: Sequence<String>): Map<Int, Int> {
		val out = linkedMapOf<Int, Int>()
		for (line in lines) {
			val hit = parseLine(line) ?: continue
			out[hit.classNum] = hit.numParticles
		}
		return out
	}
}
