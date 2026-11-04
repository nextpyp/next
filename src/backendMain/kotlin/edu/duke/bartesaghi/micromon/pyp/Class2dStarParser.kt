package edu.duke.bartesaghi.micromon.pyp

import java.nio.file.Path
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.isSymbolicLink
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name


data class Class2dStarTable(
	val labels: List<String>,
	val classes: List<Class2dStarRow>
) {
	companion object {
		val empty = Class2dStarTable(emptyList(), emptyList())
	}
}

data class Class2dStarRow(
	val classNum: Int,
	val numParticles: Int,
	val metadata: Map<String, Double>
)

data class ClassSelectionStar(
	val selectedClassNums: Set<Int>,
	val scores: Map<Int, Double>
) {
	companion object {
		val empty = ClassSelectionStar(emptySet(), emptyMap())
	}
}


object Class2dStarParser {

	private val skipLabels = setOf(
		"rlnReferenceImage",
		"rlnClassNumber",
		"rlnSelected"
	)

	/** `_rlnNrClasses` from the model header. Does not read the particle STAR. */
	fun nrClasses(class2dDir: Path, twoDClassesId: String): Int {
		val modelStar = locateStar(class2dDir, twoDClassesId, listOf("_model.star", ".star"))
			?: return 0
		modelStar.toFile().bufferedReader().useLines { lines ->
			for (line in lines) {
				val parts = line.trim().split(Regex("\\s+"))
				if (parts.size >= 2 && (parts[0] == "_rlnNrClasses" || parts[0] == "_rlnNumberOfClasses")) {
					return parts[1].toIntOrNull() ?: parts[1].toDoubleOrNull()?.toInt() ?: 0
				}
				if (line.startsWith("data_model_classes")) {
					break
				}
			}
		}
		return 0
	}

	fun parseClassTable(
		class2dDir: Path,
		twoDClassesId: String,
		countParticles: Boolean = true
	): Class2dStarTable {
		val modelStar = locateStar(class2dDir, twoDClassesId, listOf("_model.star", ".star"))
			?: return Class2dStarTable.empty
		val table = parseClassLoop(modelStar)
			?: return Class2dStarTable.empty
		if (!countParticles) {
			return applyParticleCounts(table, totalParticles = 0)
		}
		val dataStar = locateStar(class2dDir, twoDClassesId, listOf("_data.star"))
		val byClass = dataStar?.let { countParticlesByClass(it) }.orEmpty()
		val totalParticles = when {
			byClass.isNotEmpty() -> byClass.values.sum()
			else -> dataStar?.let { countParticleRows(it) } ?: 0
		}
		return applyParticleCounts(table, totalParticles, byClass)
	}

	/**
	 * Counts Relion particle rows in a STAR file (`data_particles`, or legacy `data_`).
	 * Optics and other tables are ignored.
	 */
	fun countParticleRows(starFile: Path): Int {
		if (!starFile.exists() || !starFile.isRegularFile()) {
			return 0
		}
		val counts = linkedMapOf<String, Int>()
		var currentData = ""
		var inLoop = false
		var headersDone = false
		var count = 0

		fun flush() {
			if (inLoop && headersDone && currentData.isNotEmpty()) {
				counts[currentData] = count
			}
			inLoop = false
			headersDone = false
			count = 0
		}

		starFile.toFile().forEachLine { line ->
			val trimmed = line.trim()
			when {
				trimmed.startsWith("data_") -> {
					flush()
					currentData = trimmed
				}
				trimmed == "loop_" -> {
					flush()
					inLoop = true
				}
				inLoop && trimmed.startsWith("_") -> headersDone = true
				inLoop && headersDone && trimmed.isNotEmpty() && !trimmed.startsWith("#") -> count++
			}
		}
		flush()
		return counts["data_particles"]
			?: counts["data_"]
			?: 0
	}

	/**
	 * Rows in `data_particles` whose `_rlnTomoName` is [tomoName].
	 * Native stack extraction keeps one combined STAR after deleting the per-series files.
	 */
	fun countParticlesNamed(starFile: Path, tomoName: String): Int {
		if (!starFile.exists() || !starFile.isRegularFile() || tomoName.isEmpty()) {
			return 0
		}
		var currentData = ""
		var inLoop = false
		var nameCol = -1
		var col = 0
		var count = 0

		starFile.toFile().forEachLine { line ->
			val trimmed = line.trim()
			when {
				trimmed.startsWith("data_") -> {
					currentData = trimmed
					inLoop = false
					nameCol = -1
					col = 0
				}
				trimmed == "loop_" -> {
					inLoop = true
					nameCol = -1
					col = 0
				}
				inLoop && trimmed.startsWith("_") -> {
					if (trimmed.substringBefore(" ") == "_rlnTomoName") {
						nameCol = col
					}
					col++
				}
				inLoop && currentData == "data_particles" && nameCol >= 0
					&& trimmed.isNotEmpty() && !trimmed.startsWith("#") && !trimmed.startsWith("_") -> {
					val fields = trimmed.split(Regex("\\s+"))
					if (nameCol < fields.size && fields[nameCol] == tomoName) {
						count++
					}
				}
			}
		}
		return count
	}

	fun parseSelection(selectDir: Path): ClassSelectionStar {
		val backup = selectDir / "backup_selection.star"
		val selectedFile = selectDir / "selected_classes.txt"
		val scoreFiles = listOf(
			selectDir / "rank_model.star",
			selectDir / "class_averages.star",
			selectDir / "rank_optimiser.star"
		)

		val scores = scoreFiles.firstNotNullOfOrNull { file ->
			if (file.exists() && file.isRegularFile()) {
				parseScores(file).takeIf { it.isNotEmpty() }
			} else {
				null
			}
		} ?: emptyMap()

		val selected = when {
			backup.exists() && backup.isRegularFile() -> parseBackupSelection(backup)
			selectedFile.exists() && selectedFile.isRegularFile() -> {
				selectedFile.toFile().readLines()
					.mapNotNull { it.trim().toIntOrNull() }
					.toSet()
			}
			else -> emptySet()
		}
		return ClassSelectionStar(selected, scores)
	}

	fun locateStar(dir: Path, stem: String, suffixes: List<String>): Path? {
		if (!dir.exists()) return null
		val stems = listOf(stem, stem.removeSuffix("_classes")).distinct()
		for (id in stems) {
			for (suffix in suffixes) {
				val exact = dir / "$id$suffix"
				if (exact.exists() && exact.isRegularFile()) {
					return exact
				}
			}
		}
		val files = dir.listDirectoryEntries().filter { it.isRegularFile() }
		val suffixMatches = files.filter { file -> suffixes.any { suffix -> file.name.endsWith(suffix) } }
		for (id in stems) {
			suffixMatches
				.filter { it.name.contains(id) }
				.maxByOrNull { it.name }
				?.let { return it }
		}
		val fallbackSuffix = suffixes.firstOrNull { it != ".star" } ?: return null
		return files
			.filter { it.name.endsWith(fallbackSuffix) }
			.maxByOrNull { it.name }
	}

	fun countParticlesByClass(starFile: Path): Map<Int, Int> {
		if (!starFile.exists() || !starFile.isRegularFile()) {
			return emptyMap()
		}
		val counts = linkedMapOf<Int, Int>()
		var currentData = ""
		var inLoop = false
		val headers = mutableListOf<String>()
		var classCol = -1
		var collecting = false

		starFile.toFile().forEachLine { line ->
			val trimmed = line.trim()
			when {
				trimmed.startsWith("data_") -> {
					inLoop = false
					collecting = false
					headers.clear()
					classCol = -1
					currentData = trimmed
				}
				trimmed == "loop_" -> {
					inLoop = true
					collecting = false
					headers.clear()
					classCol = -1
				}
				inLoop && trimmed.startsWith("_") -> {
					val header = trimmed.split(Regex("\\s+"))[0]
					headers.add(header)
					if (header.removePrefix("_") == "rlnClassNumber") {
						classCol = headers.lastIndex
					}
				}
				inLoop && headers.isNotEmpty() && trimmed.isNotEmpty() && !trimmed.startsWith("#") -> {
					if (!collecting) {
						collecting = currentData == "data_particles" || currentData == "data_"
						if (!collecting || classCol < 0) {
							inLoop = false
							return@forEachLine
						}
					}
					val parts = trimmed.split(Regex("\\s+"))
					val num = parts.getOrNull(classCol)?.toIntOrNull() ?: return@forEachLine
					counts[num] = (counts[num] ?: 0) + 1
				}
			}
		}
		return counts
	}

	/**
	 * Filament selection writes `Select/run_data.star` and symlinks `particles.star`
	 * at it. A normal class selection has neither, and must not fall back to the
	 * upstream Class2D data star.
	 */
	fun filamentRunData(selectDir: Path): Path? {
		val particles = selectDir / "particles.star"
		if (!particles.isSymbolicLink()) {
			return null
		}
		val runData = selectDir / "run_data.star"
		if (runData.isRegularFile() && !runData.isSymbolicLink()) {
			return runData
		}
		return null
	}

	/**
	 * Copy [source] to the caller, keeping particle rows whose class is in [included].
	 * Optics and other tables are copied whole. Does not load the file into one string.
	 * Returns the number of particle rows written.
	 */
	suspend fun filterParticlesByClass(
		source: Path,
		included: Set<Int>,
		writeLine: suspend (String) -> Unit
	): Int {
		if (!source.exists() || !source.isRegularFile()) {
			return 0
		}
		var kept = 0
		var inParticles = false
		var inLoop = false
		var headersDone = false
		var classIndex = -1
		var headerCount = 0
		source.toFile().bufferedReader().use { reader ->
			while (true) {
				val line = reader.readLine() ?: break
				val trimmed = line.trim()
				when {
					trimmed.startsWith("data_") -> {
						val name = trimmed.removePrefix("data_")
						inParticles = name == "particles" || name == "images" || name.endsWith("_particles")
						inLoop = false
						headersDone = false
						classIndex = -1
						headerCount = 0
						writeLine(line + "\n")
					}
					trimmed == "loop_" -> {
						inLoop = true
						headersDone = false
						classIndex = -1
						headerCount = 0
						writeLine(line + "\n")
					}
					inParticles && inLoop && trimmed.startsWith("_") -> {
						writeLine(line + "\n")
						val label = trimmed.split(Regex("\\s+"))[0]
						if (label == "_rlnClassNumber") {
							classIndex = headerCount
						}
						headerCount++
						headersDone = true
					}
					inParticles && inLoop && headersDone && trimmed.isNotEmpty() && !trimmed.startsWith("#") -> {
						if (classIndex < 0) {
							writeLine(line + "\n")
							kept++
						} else {
							val parts = trimmed.split(Regex("\\s+"))
							val raw = parts.getOrNull(classIndex)
							val classNum = raw?.toDoubleOrNull()?.toInt()
							if (classNum != null && classNum in included) {
								writeLine(line + "\n")
								kept++
							}
						}
					}
					else -> writeLine(line + "\n")
				}
			}
		}
		return kept
	}

	private fun applyParticleCounts(
		table: Class2dStarTable,
		totalParticles: Int,
		byClass: Map<Int, Int> = emptyMap()
	): Class2dStarTable {
		val classes = table.classes.map { row ->
			val fromClass = byClass[row.classNum]
			val fromSamples = row.metadata["rlnNrOfSignificantSamples"]?.toInt()
			val fromDistribution = row.metadata["rlnClassDistribution"]
				?.takeIf { totalParticles > 0 }
				?.let { kotlin.math.round(it * totalParticles).toInt() }
			val numParticles = when {
				fromClass != null && fromClass > 0 -> fromClass
				row.numParticles > 0 -> row.numParticles
				fromSamples != null && fromSamples > 0 -> fromSamples
				fromDistribution != null -> fromDistribution
				else -> 0
			}
			row.copy(numParticles = numParticles)
		}
		return table.copy(classes = classes)
	}

	private fun parseClassLoop(starFile: Path): Class2dStarTable? {
		val preferred = listOf("data_model_classes", "data_class_averages", "data_classes")
		val loops = parseLoops(starFile)
		val loop = preferred.firstNotNullOfOrNull { name -> loops[name] }
			?: loops.entries.firstOrNull { (name, loop) ->
				name.contains("class", ignoreCase = true) && loop.headers.any { it.contains("Resolution") || it.contains("Distribution") }
			}?.value
			?: loops.values.firstOrNull { it.headers.any { h -> h.contains("EstimatedResolution") || h.contains("ClassDistribution") } }
			?: return null
		return rowsFromLoop(loop)
	}

	private fun rowsFromLoop(loop: StarLoop): Class2dStarTable {
		val labels = loop.headers.filter { header ->
			val short = header.removePrefix("_")
			short !in skipLabels && loop.rows.any { row -> row[header]?.toDoubleOrNull() != null }
		}.map { it.removePrefix("_") }

		val classes = loop.rows.mapIndexed { index, row ->
			val classNum = row.classNumber(index)
			val metadata = linkedMapOf<String, Double>()
			for (label in labels) {
				val raw = row["_$label"] ?: row[label]
				val value = raw?.toDoubleOrNull() ?: continue
				metadata[label] = value
			}
			Class2dStarRow(
				classNum = classNum,
				numParticles = 0,
				metadata = metadata
			)
		}
		return Class2dStarTable(labels, classes)
	}

	private fun Map<String, String>.classNumber(index: Int): Int {
		this["_rlnClassNumber"]?.toIntOrNull()?.let { return it }
		this["rlnClassNumber"]?.toIntOrNull()?.let { return it }
		val image = this["_rlnReferenceImage"] ?: this["rlnReferenceImage"]
		val fromImage = image?.let { Regex("""(\d+)@""").find(it)?.groupValues?.get(1)?.toIntOrNull() }
		return fromImage ?: (index + 1)
	}

	private fun parseBackupSelection(starFile: Path): Set<Int> {
		val loops = parseLoops(starFile)
		val loop = loops.values.firstOrNull { it.headers.any { h -> h.contains("Selected") || h.contains("ClassNumber") } }
			?: return emptySet()
		val selected = linkedSetOf<Int>()
		loop.rows.forEachIndexed { index, row ->
			val classNum = row.classNumber(index)
			val flag = row["_rlnSelected"] ?: row["rlnSelected"] ?: row["_rlnClassScore"]
			val included = when {
				flag == null -> true
				flag.toDoubleOrNull() != null -> (flag.toDoubleOrNull() ?: 0.0) > 0.0
				else -> flag == "1" || flag.equals("true", ignoreCase = true) || flag.equals("Yes", ignoreCase = true)
			}
			if (included) {
				selected.add(classNum)
			}
		}
		return selected
	}

	private fun parseScores(starFile: Path): Map<Int, Double> {
		val loops = parseLoops(starFile)
		val loop = loops.values.firstOrNull { it.headers.any { h -> h.contains("ClassScore") } }
			?: return emptyMap()
		val scores = linkedMapOf<Int, Double>()
		loop.rows.forEachIndexed { index, row ->
			val classNum = row.classNumber(index)
			val score = (row["_rlnClassScore"] ?: row["rlnClassScore"])?.toDoubleOrNull() ?: return@forEachIndexed
			scores[classNum] = score
		}
		return scores
	}

	private data class StarLoop(
		val headers: List<String>,
		val rows: List<Map<String, String>>
	)

	private fun parseLoops(starFile: Path): Map<String, StarLoop> {
		val loops = linkedMapOf<String, StarLoop>()
		var currentData = ""
		var inLoop = false
		val headers = mutableListOf<String>()
		val rows = mutableListOf<Map<String, String>>()

		fun flush() {
			if (inLoop && headers.isNotEmpty()) {
				loops[currentData] = StarLoop(headers.toList(), rows.toList())
			}
			inLoop = false
			headers.clear()
			rows.clear()
		}

		starFile.toFile().forEachLine { line ->
			val trimmed = line.trim()
			when {
				trimmed.startsWith("data_") -> {
					flush()
					currentData = trimmed
				}
				trimmed == "loop_" -> {
					flush()
					inLoop = true
				}
				inLoop && trimmed.startsWith("_") -> {
					headers.add(trimmed.split(Regex("\\s+"))[0])
				}
				inLoop && headers.isNotEmpty() && trimmed.isNotEmpty() && !trimmed.startsWith("#") -> {
					val parts = trimmed.split(Regex("\\s+"))
					if (parts.size >= headers.size) {
						rows.add(headers.zip(parts).toMap())
					}
				}
			}
		}
		flush()
		return loops
	}
}
