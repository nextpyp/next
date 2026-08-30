package edu.duke.bartesaghi.micromon.pyp

import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.name


/**
 * Filters 3DAVG / sub-tomogram-averaging particle lists to rows whose class
 * is in the user-selected set. Accepts Relion STAR files and whitespace- or
 * comma-separated txt tables with a class column.
 *
 * Class numbers in files may be 0- or 1-indexed. Parsed class numbers are
 * always 1-indexed to match the Sub-tomogram averaging UI.
 */
object SvaParticleClassFilter {

	data class ParticleRow(
		val line: String,
		val classNum: Int?
	)

	data class ParsedList(
		val kind: Kind,
		val preamble: List<String>,
		val rows: List<ParticleRow>,
		val footer: List<String> = emptyList()
	) {
		fun countsByClass(): Map<Int, Int> {
			val counts = linkedMapOf<Int, Int>()
			for (row in rows) {
				val cls = row.classNum ?: continue
				counts[cls] = (counts[cls] ?: 0) + 1
			}
			return counts
		}

		fun filter(selectedClassNums: Set<Int>): String {
			val kept = rows.filter { row ->
				val cls = row.classNum
				cls != null && cls in selectedClassNums
			}
			return when (kind) {
				Kind.Star -> renderStar(preamble, kept, footer)
				Kind.Table -> (preamble + kept.map { it.line } + footer).joinToString("\n").let { text ->
					if (text.endsWith("\n") || text.isEmpty()) text else "$text\n"
				}
			}
		}

		fun selectedCount(selectedClassNums: Set<Int>): Int =
			rows.count { it.classNum != null && it.classNum in selectedClassNums }
	}

	enum class Kind { Star, Table }

	fun parse(text: String): ParsedList {
		val lines = text.replace("\r\n", "\n").replace("\r", "\n").lines()
		return if (isStar(lines)) {
			parseStar(lines)
		} else {
			parseTable(lines)
		}
	}

	fun looksLikeParticleList(name: String, extension: String): Boolean {
		val ext = extension.lowercase()
		if (ext !in setOf("txt", "star", "csv", "dat")) {
			return false
		}
		val lower = name.lowercase()
		if (lower.contains("webp") || lower.contains("mrc") || lower.contains("log")) {
			return false
		}
		return true
	}

	private val ITERATION_CLASSES = Regex("""iteration_(\d+)_classes\.txt$""", RegexOption.IGNORE_CASE)

	fun nameScore(name: String): Int {
		val n = name.lowercase()
		if (n.contains("refined_classes")) {
			return 100
		}
		ITERATION_CLASSES.find(n)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { iter ->
			return 2_000_000 + iter
		}
		if (n.contains("class")) return 10_000
		if (n.contains("particle")) return 5_000
		if (n.contains("select")) return 2_000
		return 0
	}

	fun scoreCandidate(path: Path, parsed: ParsedList): Int {
		if (parsed.rows.none { it.classNum != null }) {
			return -1
		}
		var score = nameScore(path.name) + parsed.rows.count { it.classNum != null }
		if (path.extension.lowercase() == "star") score += 1_000
		return score
	}

	private fun isStar(lines: List<String>): Boolean =
		lines.any { it.trimStart().startsWith("data_") || it.trim() == "loop_" }

	private fun parseStar(lines: List<String>): ParsedList {
		val preamble = mutableListOf<String>()
		val rows = mutableListOf<ParticleRow>()
		val footer = mutableListOf<String>()
		var currentData = ""
		var inLoop = false
		val headers = mutableListOf<String>()
		var headersDone = false
		var classIndex = -1
		var inParticleTable = false
		var finishedParticles = false

		fun isParticleTable(name: String): Boolean {
			val n = name.lowercase()
			return n == "data_particles" || n == "data_" || n.contains("particle")
		}

		for (line in lines) {
			val trimmed = line.trim()
			when {
				finishedParticles -> footer.add(line)
				trimmed.startsWith("data_") -> {
					if (inParticleTable && headersDone) {
						finishedParticles = true
						footer.add(line)
						continue
					}
					currentData = trimmed
					inLoop = false
					headers.clear()
					headersDone = false
					classIndex = -1
					inParticleTable = isParticleTable(currentData)
					preamble.add(line)
				}
				trimmed == "loop_" -> {
					inLoop = true
					headers.clear()
					headersDone = false
					preamble.add(line)
				}
				inLoop && trimmed.startsWith("_") -> {
					val header = trimmed.split(Regex("\\s+"))[0]
					headers.add(header)
					if (header.contains("ClassNumber", ignoreCase = true) || header.endsWith("Class", ignoreCase = true)) {
						classIndex = headers.lastIndex
					}
					preamble.add(line)
				}
				inLoop && headers.isNotEmpty() && trimmed.isNotEmpty() && !trimmed.startsWith("#") -> {
					headersDone = true
					if (inParticleTable) {
						val parts = trimmed.split(Regex("\\s+"))
						val raw = if (classIndex in parts.indices) parts[classIndex].toIntOrNull() else null
						rows.add(ParticleRow(line = line, classNum = raw))
					} else {
						preamble.add(line)
					}
				}
				else -> {
					if (inParticleTable && headersDone) {
						footer.add(line)
					} else {
						preamble.add(line)
					}
				}
			}
		}

		val parsed = ParsedList(Kind.Star, preamble, rows, footer)
		return normalizeIndexing(parsed)
	}

	private fun renderStar(preamble: List<String>, rows: List<ParticleRow>, footer: List<String>): String {
		val body = preamble + rows.map { it.line } + footer
		val text = body.joinToString("\n")
		return if (text.endsWith("\n") || text.isEmpty()) text else "$text\n"
	}

	private fun parseTable(lines: List<String>): ParsedList {
		val preamble = mutableListOf<String>()
		val dataLines = mutableListOf<String>()
		var header: String? = null
		var classIndex = -1

		for (line in lines) {
			val trimmed = line.trim()
			if (trimmed.isEmpty() || trimmed.startsWith("#")) {
				if (dataLines.isEmpty() && header == null) {
					preamble.add(line)
				}
				continue
			}
			if (header == null && dataLines.isEmpty() && looksLikeHeader(trimmed)) {
				header = line
				classIndex = classColumnIndex(splitRow(trimmed))
				preamble.add(line)
				continue
			}
			dataLines.add(line)
		}

		if (classIndex < 0 && dataLines.isNotEmpty()) {
			classIndex = detectNumericClassColumn(dataLines.map { splitRow(it.trim()) })
		}

		val rows = dataLines.map { line ->
			val parts = splitRow(line.trim())
			val raw = if (classIndex in parts.indices) parts[classIndex].toIntOrNull() else null
			ParticleRow(line = line, classNum = raw)
		}

		return normalizeIndexing(ParsedList(Kind.Table, preamble, rows))
	}

	private fun looksLikeHeader(line: String): Boolean {
		val parts = splitRow(line)
		if (parts.isEmpty()) return false
		if (parts.any { it.contains("class", ignoreCase = true) }) return true
		val numeric = parts.count { it.toDoubleOrNull() != null }
		return numeric == 0 && parts.size >= 2
	}

	private fun classColumnIndex(parts: List<String>): Int {
		val exact = parts.indexOfFirst { it.equals("class", ignoreCase = true) || it.equals("class_id", ignoreCase = true) || it.equals("rlnClassNumber", ignoreCase = true) }
		if (exact >= 0) return exact
		val contains = parts.indexOfFirst { it.contains("class", ignoreCase = true) }
		if (contains >= 0) return contains
		return parts.indexOfFirst { it.equals("cutOffset", ignoreCase = true) }
	}

	private fun detectNumericClassColumn(rows: List<List<String>>): Int {
		if (rows.isEmpty()) return -1
		val width = rows.maxOf { it.size }
		var bestIndex = -1
		var bestUnique = Int.MAX_VALUE
		for (col in 0 until width) {
			val values = rows.mapNotNull { row -> row.getOrNull(col)?.toIntOrNull() }
			if (values.size < rows.size * 8 / 10) continue
			val unique = values.toSet()
			if (unique.size < 2 || unique.size > 64) continue
			val min = unique.minOrNull() ?: continue
			val max = unique.maxOrNull() ?: continue
			if (min < 0 || unique.size != max - min + 1) continue
			if (unique.size < bestUnique) {
				bestUnique = unique.size
				bestIndex = col
			}
		}
		return bestIndex
	}

	private fun splitRow(line: String): List<String> =
		if (line.contains('\t') || (line.contains(',') && !line.contains("  "))) {
			line.split(Regex("[\t,]")).map { it.trim() }.filter { it.isNotEmpty() }
		} else {
			line.split(Regex("\\s+")).filter { it.isNotEmpty() }
		}

	private fun normalizeIndexing(parsed: ParsedList): ParsedList {
		val classes = parsed.rows.mapNotNull { it.classNum }
		val minClass = classes.minOrNull() ?: return parsed
		if (minClass > 0) {
			return parsed
		}
		return parsed.copy(
			rows = parsed.rows.map { row ->
				row.copy(classNum = row.classNum?.toOneIndexed())
			}
		)
	}

	private fun Int.toOneIndexed(): Int =
		if (this >= 0) this + 1 else this
}
