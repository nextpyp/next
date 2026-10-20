package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.deleteAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeStringAs
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.pyp.Micrograph
import edu.duke.bartesaghi.micromon.pyp.TiltSeries
import edu.duke.bartesaghi.micromon.services.PreprocessingFilter
import edu.duke.bartesaghi.micromon.services.PreprocessingFilterType
import edu.duke.bartesaghi.micromon.services.PreprocessingFilters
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
			?: throw ServiceException("unrecognized filter: $name")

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
			// micrograph-based filter: write list of micrograph IDs
			val file = dir / "${dir.fileName}.micrographs"
			file.writeStringAs(osUsername, resolveFilter(filter).joinToString("\n"))
		}
	}

	suspend fun writeFilterOrClear(name: String?, dir: Path, osUsername: String?, filterType: PreprocessingFilterType) {
		if (name.isNullOrBlank()) {
			clearFilterList(dir, osUsername)
		} else {
			writeFilter(name, dir, osUsername, filterType)
		}
	}

	suspend fun writeFiltersOrClear(
		dir: Path,
		osUsername: String?,
		filters: List<Pair<String?, PreprocessingFilterType>>,
	) {
		val chosen = filters.filter { !it.first.isNullOrBlank() }
		if (chosen.isEmpty()) {
			clearFilterList(dir, osUsername)
			return
		}
		for ((name, filterType) in chosen) {
			writeFilter(name!!, dir, osUsername, filterType)
		}
	}

	companion object {

		fun resolveFilterMicrographs(jobId: String, filter: PreprocessingFilter): List<String> =
			Database.instance.micrographs.getAll(jobId) { cursor ->
				cursor
					.map { Micrograph(it) }
					.filter { it.isInRanges(filter) && it.micrographId !in filter.excludedIds }
					.map { it.micrographId }
					.toList()
			}

		fun resolveFilterTiltSeries(jobId: String, filter: PreprocessingFilter): List<String> =
			Database.instance.tiltSeries.getAll(jobId) { cursor ->
				cursor
					.map { TiltSeries(it) }
					.filter { it.isInRanges(filter) && it.tiltSeriesId !in filter.excludedIds }
					.map { it.tiltSeriesId }
					.toList()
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

/** Nearest ancestor (including this job) that owns saved micrograph filters. */
fun Job.findMicrographFilterSource(): FilteredJob? =
	ancestry().filterIsInstance<FilteredJob>().firstOrNull()

/** Write the named table filter from the block this job is wired to directly. */
suspend fun Job.writeSelectedTiltSeriesFilter(name: String?) {
	if (name.isNullOrBlank()) {
		clearFilterList(dir, projectOrThrow().osUsername)
		return
	}
	val source = inputs.singleOrNull()?.resolveJob<Job>() as? FilteredJob
		?: throw ServiceException("no upstream block owns saved tilt-series filters")
	source.writeFilter(name, dir, projectOrThrow().osUsername, PreprocessingFilterType.TABLE)
}
