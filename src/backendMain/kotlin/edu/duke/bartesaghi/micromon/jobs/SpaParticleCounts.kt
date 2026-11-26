package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.services.ParticlesList
import edu.duke.bartesaghi.micromon.services.TwoDClassData
import java.text.NumberFormat
import java.util.Locale


data class SpaSourceCounts(
	val numMicrographs: Long,
	val numParticles: Long
)


/**
 * Particle counts shown on Relion SPA blocks after 2D classification use Relion
 * extracted-particle rows (Extract/particles.star or Class2D data.star), including
 * helical segments. Class Selection reports particles in the classes kept in the
 * UI, not every row of an unfiltered filament run_data.star. Upstream picking
 * thumbnails stay in Mongo auto-particle units.
 *
 * PYP sends the row count when the block finishes. It is stored on the job as
 * [Job.displayedParticleCount]. Project load uses that value. A missing value
 * (a block that finished before this was recorded) is counted from the STAR file
 * by the next per-block load and then saved.
 */
fun Job.storedDisplayedParticleCount(): Long? {
	displayedParticleCount?.takeIf { it > 0L }?.let { return it }
	val jobId = id ?: return null
	return JobDataLoadContext.displayedParticleCount(jobId)
}

/** Saved extract size while the block is up to date. Null when it must be measured again. */
fun Job.artifactBytesForDisplay(): Long? =
	if (stale) null else artifactBytes

fun Job.rememberArtifactBytes(count: Long) {
	artifactBytes = count
	val jobId = id ?: return
	try {
		Database.instance.jobs.update(jobId, Updates.set("artifactBytes", count))
	} catch (_: Throwable) {
	}
}

fun Job.measureAndRememberArtifactBytes(kind: ExtractArtifactKind): Long {
	val measured = ExtractGallery.measureArtifactBytes(dir, kind)
	if (!stale) {
		rememberArtifactBytes(measured)
	}
	return measured
}

fun Job.clearArtifactBytes() {
	artifactBytes = null
	val jobId = id ?: return
	try {
		Database.instance.jobs.update(jobId, Updates.set("artifactBytes", null))
	} catch (_: Throwable) {
	}
}

fun Job.rememberDisplayedParticleCount(count: Long) {
	if (count <= 0L) {
		return
	}
	displayedParticleCount = count
	val jobId = id ?: return
	JobDataLoadContext.rememberDisplayedParticleCount(jobId, count)
	try {
		Database.instance.jobs.update(jobId, Updates.set("displayedParticleCount", count))
	} catch (_: Throwable) {
	}
}

fun Job.storedDisplayedSeriesCount(): Long? {
	displayedSeriesCount?.takeIf { it > 0L }?.let { return it }
	val jobId = id ?: return null
	return JobDataLoadContext.displayedSeriesCount(jobId)
}

fun Job.rememberDisplayedSeriesCount(count: Long) {
	if (count <= 0L) {
		return
	}
	displayedSeriesCount = count
	val jobId = id ?: return
	JobDataLoadContext.rememberDisplayedSeriesCount(jobId, count)
	try {
		Database.instance.jobs.update(jobId, Updates.set("displayedSeriesCount", count))
	} catch (_: Throwable) {
	}
}

/**
 * Count shown on a block card. Project load skips the filesystem and uses a
 * stored value. A missing value stays unknown until a later per-block load
 * counts it and saves it.
 */
fun Job.displayCount(stored: Long?, countOnDisk: () -> Long): Long? {
	stored?.let { return it }
	if (JobDataLoadContext.skipFilesystemCounts) {
		return null
	}
	return countOnDisk()
}
fun Job.spaSourceCounts(): SpaSourceCounts {
	val jobId = id ?: return computeSpaSourceCounts()
	return JobDataLoadContext.spaSourceCounts(jobId) { computeSpaSourceCounts() }
}

private fun Job.computeSpaSourceCounts(): SpaSourceCounts {
	var current: Job? = this
	val seen = mutableSetOf<String>()
	while (current != null) {
		val id = current.id ?: break
		if (!seen.add(id)) break
		JobDataLoadContext.cachedSpaSourceCounts(id)?.let { return it }
		val numMicrographs = Database.instance.micrographs.count(id)
		if (numMicrographs > 0L) {
			val counts = SpaSourceCounts(
				numMicrographs,
				Database.instance.particles.countAllParticles(id, ParticlesList.AutoParticles)
			)
			JobDataLoadContext.rememberSpaSourceCounts(id, counts)
			return counts
		}
		val parents = current.inputs.toList()
		current = if (parents.size == 1) {
			try { parents[0].resolveJob<Job>() } catch (_: Exception) { null }
		} else null
	}
	return SpaSourceCounts(0L, 0L)
}

fun Job.directParentJob(): Job? {
	val parents = inputs.toList()
	val id = parents.firstOrNull() ?: return null
	return try { id.resolveJob<Job>() } catch (_: Exception) { null }
}

/** Walk parents so Stack operations between Class Selection and helix still uses the selection count. */
fun Job.findUpstreamClassSelectionJob(): SingleParticleClassSelectionJob? {
	var current: Job? = this
	val seen = mutableSetOf<String>()
	while (current != null) {
		val id = current.id ?: break
		if (!seen.add(id)) break
		if (current is SingleParticleClassSelectionJob) {
			return current
		}
		val parents = current.inputs.toList()
		current = if (parents.size == 1) {
			try { parents[0].resolveJob<Job>() } catch (_: Exception) { null }
		} else null
	}
	return null
}

fun Job.spaDisplayedParticleCount(): Long =
	when (this) {
		is SingleParticleClassSelectionJob -> storedDisplayedParticleCount() ?: 0L
		is SingleParticleClass3dSelectionJob -> storedDisplayedParticleCount() ?: selectedParticleCount()
		is SingleParticleRelionExtractJob -> storedDisplayedParticleCount() ?: 0L
		is SingleParticleClass2dRefinementJob ->
			class2dDisplayedParticleCount() ?: spaSourceCounts().numParticles
		is SingleParticleHelixInimodel2dJob,
		is SingleParticleRelionRefinementJob,
		is SingleParticleMcoreRefineJob,
		is SingleParticleRelionClass3dJob,
		is SingleParticleRelionCtfRefineJob,
		is SingleParticleRelionPolishJob,
		is SingleParticleInitialRefineRelionJob ->
			findUpstreamClassSelectionJob()?.selectedParticleCount()
				?: directParentJob()?.spaDisplayedParticleCount()
				?: spaSourceCounts().numParticles
		else -> spaSourceCounts().numParticles
	}

/**
 * [spaDisplayedParticleCount] for a block card. Reads stored counts and Mongo,
 * never STAR files. Null means PYP has not sent a count for this block yet.
 */
fun Job.spaDisplayedParticleCountForDisplay(): Long? {
	return when (this) {
		is SingleParticleClassSelectionJob ->
			if (stale) null else storedDisplayedParticleCount()
		is SingleParticleClass3dSelectionJob ->
			if (stale) null else storedDisplayedParticleCount() ?: selectedParticleCount()
		is SingleParticleRelionExtractJob ->
			storedDisplayedParticleCount()
		is SingleParticleClass2dRefinementJob ->
			class2dDisplayedParticleCount()
		is SingleParticleHelixInimodel2dJob,
		is SingleParticleRelionRefinementJob,
		is SingleParticleMcoreRefineJob,
		is SingleParticleRelionClass3dJob,
		is SingleParticleRelionCtfRefineJob,
		is SingleParticleRelionPolishJob,
		is SingleParticleInitialRefineRelionJob -> {
			val parent = directParentJob()
			if (parent != null) {
				parent.spaDisplayedParticleCountForDisplay()
			} else {
				spaSourceCounts().numParticles
			}
		}
		else -> spaSourceCounts().numParticles
	}
}

/**
 * Particles this 2D classification used.
 *
 * A stored count from before Class Selection is the full extraction. When that
 * count is larger than the parent selection, show the selection instead.
 */
private fun SingleParticleClass2dRefinementJob.class2dDisplayedParticleCount(): Long? {
	val stored = storedDisplayedParticleCount()
	val parent = directParentJob()
	if (parent is SingleParticleClassSelectionJob) {
		val selected = parent.selectedParticleCount()
		if (selected > 0L && (stored == null || stored > selected)) {
			return selected
		}
	}
	return stored
}

fun formatParticleCount(n: Long): String =
	NumberFormat.getIntegerInstance(Locale.US).format(n)

fun Job.jobInfoWithSourceParticleCounts(raw: String): String {
	if (raw.isBlank() || !raw.startsWith("Iteration ")) {
		return raw
	}
	val colon = raw.indexOf(':')
	if (colon <= 0) {
		return raw
	}
	val used = spaDisplayedParticleCountForDisplay()
		?: return raw
	val total = spaSourceCounts().numParticles
	if (used <= 0L && total <= 0L) {
		return raw
	}
	val iteration = raw.substring("Iteration ".length, colon).trim()
	val usedText = formatParticleCount(used.coerceAtMost(total.coerceAtLeast(used)))
	val totalText = formatParticleCount(total.coerceAtLeast(used))
	return "Iteration $iteration: $usedText from $totalText particles"
}

fun selectedParticleCountFromClasses(classes: List<TwoDClassData>, excludedClassNums: Set<Int>): Long {
	if (classes.isEmpty()) {
		return 0L
	}
	return classes
		.filter { it.classNum !in excludedClassNums }
		.sumOf { it.numParticles.toLong() }
}
