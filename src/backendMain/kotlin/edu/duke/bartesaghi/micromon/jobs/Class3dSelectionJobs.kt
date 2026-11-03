package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeStringAs
import edu.duke.bartesaghi.micromon.mongo.getListOfNullables
import edu.duke.bartesaghi.micromon.pyp.Class3dClassInfo
import edu.duke.bartesaghi.micromon.pyp.Class3dIterationInfo
import edu.duke.bartesaghi.micromon.pyp.Class3dModelCatalog
import edu.duke.bartesaghi.micromon.services.Class3dClassInfoData
import edu.duke.bartesaghi.micromon.services.Class3dIterationData
import edu.duke.bartesaghi.micromon.services.Class3dSelectionCatalog
import edu.duke.bartesaghi.micromon.services.Class3dSelectionState
import org.bson.Document
import java.nio.file.Path
import kotlin.io.path.div


/**
 * Iteration + excluded-class selection shared by the SPA and tomography
 * 3D Class Selection blocks. Included class numbers and the chosen iteration
 * are written under `relion/Select3D/` before PYP filters the Class3D STAR.
 */
object Class3dSelectionJobs {

	data class Stored(
		var selectedIteration: Int? = null,
		var excludedClassNums: List<Int> = emptyList(),
		var finishedSelectedIteration: Int? = null,
		var finishedExcludedClassNums: List<Int>? = null
	)

	fun read(doc: Document) = Stored(
		selectedIteration = (doc.get("selectedIteration") as? Number)?.toInt(),
		excludedClassNums = doc.getListOfNullables<Number>("excludedClassNums")
			?.mapNotNull { it?.toInt() }
			?: emptyList(),
		finishedSelectedIteration = (doc.get("finishedSelectedIteration") as? Number)?.toInt(),
		finishedExcludedClassNums = doc.get("finishedExcludedClassNums")?.let { raw ->
			(raw as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }
		}
	)

	fun write(doc: Document, stored: Stored) {
		doc["selectedIteration"] = stored.selectedIteration
		doc["excludedClassNums"] = stored.excludedClassNums
		doc["finishedSelectedIteration"] = stored.finishedSelectedIteration
		doc["finishedExcludedClassNums"] = stored.finishedExcludedClassNums
	}

	fun iterations(upstream: Job?): List<Class3dIterationInfo> =
		upstream?.let { Class3dModelCatalog.iterations(it) }.orEmpty()

	/**
	 * Keep the stored iteration and classes when that iteration still exists and
	 * every excluded class is still in it. Otherwise reset to the latest iteration
	 * with every class included.
	 */
	fun reconcile(stored: Stored, iterations: List<Class3dIterationInfo>): Boolean {
		if (iterations.isEmpty()) {
			return false
		}
		val current = iterations.find { it.iteration == stored.selectedIteration }
		val classNums = current?.classes?.map { it.classNum }?.toSet().orEmpty()
		val excludedStillValid = current != null && stored.excludedClassNums.all { it in classNums }
		if (excludedStillValid) {
			return false
		}
		stored.selectedIteration = iterations.maxOf { it.iteration }
		stored.excludedClassNums = emptyList()
		return true
	}

	fun iteration(stored: Stored, iterations: List<Class3dIterationInfo>): Class3dIterationInfo? {
		if (iterations.isEmpty()) {
			return null
		}
		return iterations.find { it.iteration == stored.selectedIteration }
			?: iterations.maxByOrNull { it.iteration }
	}

	fun selectedClassNums(classes: List<Class3dClassInfo>, excluded: List<Int>): List<Int> {
		val drop = excluded.toSet()
		return classes.map { it.classNum }.filter { it !in drop }
	}

	fun particleCount(classes: List<Class3dClassInfo>, excluded: List<Int>): Long {
		val drop = excluded.toSet()
		return classes.filter { it.classNum !in drop }.sumOf { it.particleCount.toLong() }
	}

	fun catalog(upstream: Job?, iterations: List<Class3dIterationInfo>): Class3dSelectionCatalog =
		Class3dSelectionCatalog(
			upstreamJobId = upstream?.idOrThrow ?: "",
			iterations = iterations.map { iteration ->
				Class3dIterationData(
					iteration = iteration.iteration,
					classes = iteration.classes.map { cls ->
						Class3dClassInfoData(
							classNum = cls.classNum,
							particleCount = cls.particleCount,
							particleFraction = cls.particleFraction,
							resolutionAngstrom = cls.resolutionAngstrom
						)
					}
				)
			}
		)

	fun selectionState(job: Job, stored: Stored, iterations: List<Class3dIterationInfo>): Class3dSelectionState {
		val iteration = iteration(stored, iterations)
		val classes = iteration?.classes.orEmpty()
		val included = selectedClassNums(classes, stored.excludedClassNums)
		val particles = particleCount(classes, stored.excludedClassNums)
		val finished = job.finishedArgValues() != null
		return Class3dSelectionState(
			iteration = iteration?.iteration ?: stored.selectedIteration ?: 0,
			excludedClassNums = stored.excludedClassNums,
			includedCount = included.size,
			totalCount = classes.size,
			statusMessage = statusMessage(finished, classes.size),
			stale = job.stale,
			hasFinishedOutput = finished,
			numParticles = particles
		)
	}

	fun statusMessage(finished: Boolean, total: Int): String =
		when {
			!finished -> "Run the block to apply 3D class selection"
			total <= 0 -> "No 3D classes on the upstream Relion 3D classification"
			else -> "Manual selection"
		}

	/** True when the saved choice differs from the last finished run. */
	fun selectionDiffersFromFinished(stored: Stored): Boolean {
		val finishedExcluded = stored.finishedExcludedClassNums ?: return true
		return stored.selectedIteration != stored.finishedSelectedIteration
			|| stored.excludedClassNums.toSet() != finishedExcluded.toSet()
	}

	suspend fun writeFiles(job: Job, iteration: Int?, included: List<Int>) {
		val project = job.projectOrThrow()
		val outDir = job.dir / "relion" / "Select3D"
		outDir.createDirsIfNeededAs(project.osUsername)
		(outDir / "selected_classes.txt").writeStringAs(project.osUsername, included.joinToString("\n"))
		val iterationText = iteration?.toString().orEmpty()
		(outDir / "selected_iteration.txt").writeStringAs(project.osUsername, iterationText)
	}

	fun selectDir(dir: Path): Path =
		dir / "relion" / "Select3D"
}
