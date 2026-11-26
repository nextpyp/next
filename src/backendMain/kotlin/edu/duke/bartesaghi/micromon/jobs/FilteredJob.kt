package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.deleteAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeStringAs
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.pyp.Micrograph
import edu.duke.bartesaghi.micromon.pyp.TiltSeries
import edu.duke.bartesaghi.micromon.services.FilterChoiceSeparator
import edu.duke.bartesaghi.micromon.services.FilterIdGate
import edu.duke.bartesaghi.micromon.services.NoneFilterOption
import edu.duke.bartesaghi.micromon.services.PreprocessingFilter
import edu.duke.bartesaghi.micromon.services.PreprocessingFilterType
import edu.duke.bartesaghi.micromon.services.PreprocessingFilters
import edu.duke.bartesaghi.micromon.services.intersectIdLists
import edu.duke.bartesaghi.micromon.services.parseFilterChoice
import edu.duke.bartesaghi.micromon.services.resolveCombinationIds
import io.kvision.remote.ServiceException
import java.nio.file.Path
import kotlin.io.path.div
import kotlin.io.path.isRegularFile
import kotlin.io.path.isSymbolicLink


interface FilteredJob {

	val filterableJobId: String
	val filters: PreprocessingFilters

	fun resolveFilter(filter: PreprocessingFilter): List<String>

	suspend fun writeFilter(name: String, dir: Path, osUsername: String?, filterType: PreprocessingFilterType) {

		val filtersForType = PreprocessingFilters.ofJob(filterableJobId, filterType)
		val filter = filtersForType[name]
			?: throw missingFilter(name, filterType)

		dir.createDirsIfNeededAs(osUsername)
		val realClasses = filter.selectedClassesReal ?: filter.selectedClasses
		val fourierClasses = filter.selectedClassesFourier ?: filter.selectedClasses
		if (realClasses != null || fourierClasses != null) {
			// class-based filter: write one file for real, one for Fourier
			val realFile = dir / "${dir.fileName}.real.classes"
			realFile.writeStringAs(osUsername, (realClasses ?: emptyList()).joinToString("\n"))
			val fourierFile = dir / "${dir.fileName}.fft.classes"
			fourierFile.writeStringAs(osUsername, (fourierClasses ?: emptyList()).joinToString("\n"))
		} else {
			val ids = if (filterType == PreprocessingFilterType.COMBO) {
				resolveCombination(filter)
			} else {
				resolveFilter(filter)
			}
			val file = dir / "${dir.fileName}.micrographs"
			file.writeStringAs(osUsername, ids.joinToString("\n"))
		}
	}

	fun resolveCombination(filter: PreprocessingFilter): List<String> {
		val tables = PreprocessingFilters.ofJob(filterableJobId, PreprocessingFilterType.TABLE)
		val plots = PreprocessingFilters.ofJob(filterableJobId, PreprocessingFilterType.PLOT)
		return resolveCombinationIds(
			filter,
			availableTables = tables.getAll().map { it.name }.toSet(),
			availablePlots = plots.getAll().map { it.name }.toSet(),
			resolveTable = { name -> resolveFilter(tables[name]!!) },
			resolvePlot = { name -> resolveFilter(plots[name]!!) },
		)
	}

	suspend fun writeFilterOrClear(name: String?, dir: Path, osUsername: String?, filterType: PreprocessingFilterType) {
		writeFiltersOrClear(dir, osUsername, listOf(name to filterType))
	}

	suspend fun writeFiltersOrClear(
		dir: Path,
		osUsername: String?,
		filters: List<Pair<String?, PreprocessingFilterType>>,
	) {
		val chosen = filters.mapNotNull { (raw, type) -> normalizeFilterChoice(raw, type) }
		if (chosen.isEmpty()) {
			clearFilterList(dir, osUsername)
			return
		}
		val idChosen = chosen.filter { it.second != PreprocessingFilterType.PRISMPYP }
		val classChosen = chosen.filter { it.second == PreprocessingFilterType.PRISMPYP }
		if (idChosen.isNotEmpty()) {
			dir.createDirsIfNeededAs(osUsername)
			val lists = idChosen.map { (name, filterType) ->
				val stored = PreprocessingFilters.ofJob(filterableJobId, filterType)[name]
					?: throw missingFilter(name, filterType)
				val ids = if (filterType == PreprocessingFilterType.COMBO) {
					resolveCombination(stored)
				} else {
					resolveFilter(stored)
				}
				ids.toSet()
			}
			val file = dir / "${dir.fileName}.micrographs"
			file.writeStringAs(osUsername, intersectIdLists(lists).joinToString("\n"))
		}
		for ((name, filterType) in classChosen) {
			writeFilter(name, dir, osUsername, filterType)
		}
	}

	companion object {

		fun resolveFilterMicrographs(jobId: String, filter: PreprocessingFilter): List<String> {
			val gate = FilterIdGate(filter)
			return Database.instance.micrographs.getAll(jobId) { cursor ->
				cursor
					.map { Micrograph(it) }
					.filter { gate.accepts(it.micrographId, it.isInRanges(filter)) }
					.map { it.micrographId }
					.toList()
			}
		}

		fun resolveFilterTiltSeries(jobId: String, filter: PreprocessingFilter): List<String> {
			val gate = FilterIdGate(filter)
			return Database.instance.tiltSeries.getAll(jobId) { cursor ->
				cursor
					.map { TiltSeries(it) }
					.filter { gate.accepts(it.tiltSeriesId, it.isInRanges(filter)) }
					.map { it.tiltSeriesId }
					.toList()
			}
		}
	}
}

/**
 * Dropdown cleared: remove the real list this block wrote so PYP uses the
 * full parent set. Symlinks to a parent list, and raw/, stay in place.
 * .films is removed too, otherwise the next start copies the old subset back.
 */
suspend fun clearFilterList(dir: Path, osUsername: String?) {
	val stem = dir.fileName.toString()
	for (suffix in listOf(".micrographs", ".films", ".real.classes", ".fft.classes")) {
		val file = dir / "$stem$suffix"
		if (file.isSymbolicLink() || !file.isRegularFile()) {
			continue
		}
		file.deleteAs(osUsername)
	}
}

/**
 * Nearest ancestor (including this job) that owns saved micrograph filters.
 * Walks every parent, so a Relion block with more than one input port does not
 * stop the search before particle picking.
 */
fun Job.findMicrographFilterSource(): FilteredJob? {
	val seen = HashSet<String>()
	val queue = ArrayDeque<Job>()
	queue.add(this)
	while (queue.isNotEmpty()) {
		val job = queue.removeFirst()
		val id = job.id
		if (id != null && !seen.add(id)) {
			continue
		}
		if (job is FilteredJob) {
			return job
		}
		for (input in job.inputs.toList()) {
			val parent = try {
				input.resolveJob<Job>()
			} catch (_: Exception) {
				null
			} ?: continue
			queue.add(parent)
		}
	}
	return null
}

/**
 * One saved filter, plus an optional prismPYP class filter.
 * [idFilter] may be a plain table name or a lasso/combination value from the Filter dropdown.
 * [legacyCombo] applies only when [idFilter] is empty, so an older combination-only choice still runs.
 * A table filter and a combination are not intersected.
 */
fun chosenIdFilters(
	idFilter: String?,
	legacyCombo: String? = null,
	classFilter: String? = null,
): List<Pair<String?, PreprocessingFilterType>> {
	val id = when {
		parseFilterChoice(idFilter) != null -> idFilter to PreprocessingFilterType.TABLE
		parseFilterChoice(legacyCombo) != null -> legacyCombo to PreprocessingFilterType.COMBO
		else -> null
	}
	val classes = if (parseFilterChoice(classFilter) != null) {
		classFilter to PreprocessingFilterType.PRISMPYP
	} else {
		null
	}
	return listOfNotNull(id, classes)
}

private fun normalizeFilterChoice(raw: String?, type: PreprocessingFilterType): Pair<String, PreprocessingFilterType>? {
	if (raw.isNullOrBlank() || raw == NoneFilterOption) return null
	if (type == PreprocessingFilterType.PRISMPYP || !raw.contains(FilterChoiceSeparator)) {
		return raw to type
	}
	val parsed = parseFilterChoice(raw) ?: return null
	return parsed.name to parsed.type
}

private fun missingFilter(name: String, filterType: PreprocessingFilterType): ServiceException {
	val kind = when (filterType) {
		PreprocessingFilterType.TABLE -> "table"
		PreprocessingFilterType.PLOT -> "lasso"
		PreprocessingFilterType.COMBO -> "combination"
		PreprocessingFilterType.PRISMPYP -> "prismPYP"
	}
	return ServiceException(
		"unrecognized filter: $name. No $kind filter named \"$name\" exists in the upstream block"
			+ " (it may have been renamed or deleted). Choose another filter or (None) in this block's settings."
	)
}

/** Write the one chosen filter from the block this job is wired to directly. */
suspend fun Job.writeSelectedTiltSeriesFilter(name: String?, comboName: String? = null) {
	val chosen = chosenIdFilters(name, comboName)
	if (chosen.isEmpty()) {
		clearFilterList(dir, projectOrThrow().osUsername)
		return
	}
	val source = inputs.singleOrNull()?.resolveJob<Job>() as? FilteredJob
		?: throw ServiceException("no upstream block owns saved tilt-series filters")
	source.writeFiltersOrClear(dir, projectOrThrow().osUsername, chosen)
}
