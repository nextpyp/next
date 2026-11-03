package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.services.RelionClass3dClassPoint
import edu.duke.bartesaghi.micromon.services.RelionClass3dIterationPoint
import java.nio.file.Path
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.math.round


data class Class3dClassInfo(
	val classNum: Int,
	val particleCount: Int,
	val particleFraction: Double,
	val resolutionAngstrom: Double?
)

data class Class3dIterationInfo(
	val iteration: Int,
	val classes: List<Class3dClassInfo>
)


/**
 * Per-iteration class table from an upstream Relion Class3D `run_it*_model.star`.
 * Particle counts come from the matching `run_it*_data.star` when it is present.
 */
object Class3dModelCatalog {

	private val iterationFile = Regex("""run_it(\d+)_model\.star""")

	/**
	 * Class distribution, SSNR resolution, and average Pmax for every Class3D iteration.
	 *
	 * Particle counts are the soft occupancy (`_rlnClassDistribution` times the particle
	 * rows). The data STAR's `_rlnClassNumber` is not used: before classification finishes
	 * that column is still the upstream 2D class.
	 */
	fun history(job: Job): List<RelionClass3dIterationPoint> {
		val dir = class3dDir(job) ?: return emptyList()
		return historyIn(dir)
	}

	fun historyIn(dir: Path): List<RelionClass3dIterationPoint> {
		if (!dir.isDirectory()) {
			return emptyList()
		}
		return dir.listDirectoryEntries("run_it*_model.star")
			.mapNotNull { path ->
				val iteration = iterationFile.matchEntire(path.name)?.groupValues?.get(1)?.toIntOrNull()
					?: return@mapNotNull null
				val stem = path.name.removeSuffix("_model.star")
				readIteration(dir, iteration, stem)
			}
			.sortedBy { it.iteration }
			.filter { it.classes.isNotEmpty() }
	}

	fun iterations(job: Job): List<Class3dIterationInfo> {
		val dir = class3dDir(job) ?: return emptyList()
		return dir.listDirectoryEntries("run_it*_model.star")
			.mapNotNull { path ->
				val iteration = iterationFile.matchEntire(path.name)?.groupValues?.get(1)?.toIntOrNull()
					?: return@mapNotNull null
				val stem = path.name.removeSuffix("_model.star")
				iteration to stem
			}
			.sortedBy { it.first }
			.map { (iteration, stem) ->
				Class3dIterationInfo(iteration, classesAt(dir, stem))
			}
			.filter { it.classes.isNotEmpty() }
	}

	private fun readIteration(dir: Path, iteration: Int, stem: String): RelionClass3dIterationPoint? {
		val table = Class2dStarParser.parseClassTable(dir, stem, countParticles = false)
		if (table.classes.isEmpty()) {
			return null
		}
		val dataStar = dir / "${stem}_data.star"
		val total = if (dataStar.exists() && dataStar.isRegularFile()) {
			Class2dStarParser.countParticleRows(dataStar)
		} else {
			0
		}
		val classes = table.classes.map { row ->
			val fraction = row.metadata["rlnClassDistribution"] ?: 0.0
			val count = if (total > 0 && row.metadata.containsKey("rlnClassDistribution")) {
				round(fraction * total).toInt()
			} else {
				0
			}
			val resolution = row.metadata["rlnEstimatedResolution"]
				?.takeIf { it.isFinite() && it > 0.0 && it < 900.0 }
			val accuracy = row.metadata["rlnAccuracyRotations"]
				?.takeIf { it.isFinite() && it >= 0.0 }
			RelionClass3dClassPoint(
				classNum = row.classNum,
				particleCount = count,
				particleFraction = fraction,
				resolutionAngstrom = resolution,
				accuracyRotations = accuracy
			)
		}
		return RelionClass3dIterationPoint(
			iteration = iteration,
			averagePmax = averagePmax(dir / "${stem}_model.star"),
			classes = classes
		)
	}

	/** `_rlnAveragePmax` from `data_model_general`. Zero is a real value (no assignments yet). */
	private fun averagePmax(modelStar: Path): Double? {
		if (!modelStar.exists() || !modelStar.isRegularFile()) {
			return null
		}
		modelStar.toFile().bufferedReader().useLines { lines ->
			for (line in lines) {
				val trimmed = line.trim()
				if (trimmed.startsWith("data_") && trimmed != "data_model_general") {
					return null
				}
				val parts = trimmed.split(Regex("\\s+"))
				if (parts.size >= 2 && parts[0] == "_rlnAveragePmax") {
					return parts[1].toDoubleOrNull()?.takeIf { it.isFinite() }
				}
			}
		}
		return null
	}

	private fun classesAt(dir: Path, stem: String): List<Class3dClassInfo> {
		val table = Class2dStarParser.parseClassTable(dir, stem, countParticles = true)
		val total = table.classes.sumOf { it.numParticles }.coerceAtLeast(0)
		return table.classes.map { row ->
			val fraction = row.metadata["rlnClassDistribution"]
				?: if (total > 0) row.numParticles.toDouble() / total else 0.0
			val resolution = row.metadata["rlnEstimatedResolution"]
				?.takeIf { it > 0.0 && it < 900.0 }
			Class3dClassInfo(
				classNum = row.classNum,
				particleCount = row.numParticles,
				particleFraction = fraction,
				resolutionAngstrom = resolution
			)
		}
	}

	private fun class3dDir(job: Job): Path? {
		val candidates = listOf(
			job.dir / "relion" / "Class3D" / "job001",
			job.dir / "relion" / "Class3D",
			job.dir / "Class3D" / "job001",
			job.dir / "Class3D"
		)
		return candidates.firstOrNull { dir ->
			dir.isDirectory() && dir.listDirectoryEntries("run_it*_model.star").isNotEmpty()
		}
	}
}
