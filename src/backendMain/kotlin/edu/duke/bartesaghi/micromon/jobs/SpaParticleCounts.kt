package edu.duke.bartesaghi.micromon.jobs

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
 * helical segments. Class Selection reports Relion rows in Select/particles.star
 * (or selected-class occupancies before that subset exists). Upstream picking
 * thumbnails stay in Mongo auto-particle units.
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
		is SingleParticleRelionExtractJob -> extractedParticleCount()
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
		is SingleParticleRelionClass3dJob,
		is SingleParticleRelionCtfRefineJob,
		is SingleParticleRelionPolishJob,
		is SingleParticleInitialRefineRelionJob ->
			directParentJob()?.spaDisplayedParticleCount()
				?: spaSourceCounts().numParticles
		else -> spaSourceCounts().numParticles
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
	val used = spaDisplayedParticleCount()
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
