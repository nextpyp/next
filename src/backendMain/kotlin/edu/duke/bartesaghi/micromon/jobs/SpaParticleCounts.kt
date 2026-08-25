package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.services.ParticlesList
import edu.duke.bartesaghi.micromon.services.TwoDClassData
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.floor


data class SpaSourceCounts(
	val numMicrographs: Long,
	val numParticles: Long
)


/**
 * Particle counts shown on Relion SPA blocks after 2D classification use Relion
 * extracted-particle rows (Extract/particles.star or Class2D data.star), including
 * helical segments. Upstream picking and class-selection thumbnails stay in Mongo
 * auto-particle units.
 */
fun Job.spaSourceCounts(): SpaSourceCounts {
	var current: Job? = this
	val seen = mutableSetOf<String>()
	while (current != null) {
		val id = current.id ?: break
		if (!seen.add(id)) break
		val numMicrographs = Database.instance.micrographs.count(id)
		if (numMicrographs > 0L) {
			return SpaSourceCounts(
				numMicrographs,
				Database.instance.particles.countAllParticles(id, ParticlesList.AutoParticles)
			)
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

fun Job.spaDisplayedParticleCount(): Long =
	when (this) {
		is SingleParticleClassSelectionJob -> selectedParticleCount()
		is SingleParticleClass2dRefinementJob -> {
			val extracted = extractedParticleCount()
			if (extracted > 0L) {
				extracted
			} else {
				val parent = directParentJob()
				if (parent is SingleParticleClassSelectionJob) {
					parent.selectedParticleCount()
				} else {
					spaSourceCounts().numParticles
				}
			}
		}
		is SingleParticleHelixInimodel2dJob,
		is SingleParticleRelionRefinementJob,
		is SingleParticleInitialRefineRelionJob ->
			directParentJob()?.spaDisplayedParticleCount()
				?: spaSourceCounts().numParticles
		else -> spaSourceCounts().numParticles
	}

fun Job.jobInfoWithSourceParticleCounts(raw: String): String {
	if (raw.isBlank() || !raw.startsWith("Iteration ")) {
		return raw
	}
	val colon = raw.indexOf(':')
	if (colon <= 0) {
		return raw
	}
	val used = spaDisplayedParticleCount()
	val total = spaSourceCounts().numParticles
	if (used <= 0L && total <= 0L) {
		return raw
	}
	val formatter = NumberFormat.getIntegerInstance(Locale.US)
	val iteration = raw.substring("Iteration ".length, colon).trim()
	val usedText = formatter.format(used.coerceAtMost(total.coerceAtLeast(used)))
	val totalText = formatter.format(total.coerceAtLeast(used))
	return "Iteration $iteration: $usedText from $totalText particles"
}

fun scaleParticleCountsToTotal(weights: List<Long>, target: Long): List<Long> {
	if (weights.isEmpty()) {
		return emptyList()
	}
	if (target <= 0L) {
		return weights.map { 0L }
	}
	val sum = weights.sum()
	if (sum <= 0L) {
		return weights.map { 0L }
	}
	val raw = weights.map { it.toDouble() * target / sum }
	val floors = LongArray(raw.size) { floor(raw[it]).toLong() }
	var remainder = (target - floors.sum()).toInt()
	val order = raw.indices.sortedByDescending { raw[it] - floors[it] }
	for (i in order) {
		if (remainder <= 0) break
		floors[i] = floors[i] + 1L
		remainder--
	}
	return floors.toList()
}

fun List<TwoDClassData>.scaledToParentParticles(parentCount: Long): List<TwoDClassData> {
	if (isEmpty() || parentCount <= 0L) {
		return this
	}
	val scaled = scaleParticleCountsToTotal(map { it.numParticles.toLong() }, parentCount)
	return mapIndexed { index, cls ->
		cls.copy(numParticles = scaled[index].toInt())
	}
}

fun selectedParticleCountFromClasses(classes: List<TwoDClassData>, excludedClassNums: Set<Int>, parentCount: Long): Long {
	if (parentCount <= 0L) {
		return 0L
	}
	if (classes.isEmpty()) {
		return 0L
	}
	val scaled = classes.scaledToParentParticles(parentCount)
	return scaled
		.filter { it.classNum !in excludedClassNums }
		.sumOf { it.numParticles.toLong() }
		.coerceAtMost(parentCount)
}
