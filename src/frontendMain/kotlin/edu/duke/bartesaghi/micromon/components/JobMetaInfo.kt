package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.SingleParticleClass2dRefinementData
import edu.duke.bartesaghi.micromon.services.SingleParticleClass3dSelectionData
import edu.duke.bartesaghi.micromon.services.SingleParticleClassSelectionData
import edu.duke.bartesaghi.micromon.services.SingleParticleFineRefinementData
import edu.duke.bartesaghi.micromon.services.TomographyFineRefinementData
import edu.duke.bartesaghi.micromon.services.SingleParticleHelixInimodel2dData
import edu.duke.bartesaghi.micromon.services.SingleParticleHelixToolboxData
import edu.duke.bartesaghi.micromon.services.SingleParticleImageHandlerData
import edu.duke.bartesaghi.micromon.services.SingleParticleStackHandlerData
import edu.duke.bartesaghi.micromon.services.SingleParticleInitialRefineRelionData
import edu.duke.bartesaghi.micromon.services.SingleParticleRelionClass3dData
import edu.duke.bartesaghi.micromon.services.SingleParticleRelionCtfRefineData
import edu.duke.bartesaghi.micromon.services.SingleParticleRelionExtractData
import edu.duke.bartesaghi.micromon.services.SingleParticleRelionPolishData
import edu.duke.bartesaghi.micromon.services.SingleParticleRelionRefinementData
import edu.duke.bartesaghi.micromon.services.TomographyClass3dSelectionData
import edu.duke.bartesaghi.micromon.services.TomographyClassSelectionData
import edu.duke.bartesaghi.micromon.services.Tomography3DAVGData
import edu.duke.bartesaghi.micromon.services.TomographySvaCenterData
import edu.duke.bartesaghi.micromon.services.TomographySvaClassifyData
import edu.duke.bartesaghi.micromon.services.TomographySvaMraData
import edu.duke.bartesaghi.micromon.services.TomographySvaRefineData
import edu.duke.bartesaghi.micromon.services.TomographyInitialRefineRelionData
import edu.duke.bartesaghi.micromon.services.TomographyRelionClass3dData
import edu.duke.bartesaghi.micromon.services.TomographyStackExtractData
import edu.duke.bartesaghi.micromon.services.TomographySubvolExtractData
import edu.duke.bartesaghi.micromon.services.TomographyRelionRefinementData
import io.kvision.core.Container
import io.kvision.html.div


/** Clears all metadata rows from the block page status bar host. */
fun Container.clearBlockMetaBar() {
	removeAll()
}

/**
 * Replaces metadata in the block view bar with at most two rows — matching the layout used by
 * micrograph/tilt-series stats + PypStatsLine. Mirrors the block card gallery metadata.
 */
fun Container.setJobMetaInfo(job: JobData) {
	setJobMetaInfoLines(job.metaInfoLines())
}

/** Replaces metadata rows from [lines], using at most two visible lines. */
fun Container.setJobMetaInfoLines(lines: List<String>) {
	clearBlockMetaBar()
	renderJobMetaInfoLines(lines)
}

/** @see setJobMetaInfo */
fun Container.addJobMetaInfo(job: JobData) {
	setJobMetaInfo(job)
}

/** @see setJobMetaInfoLines */
fun Container.addJobMetaInfoLines(lines: List<String>) {
	setJobMetaInfoLines(lines)
}

private fun Container.renderJobMetaInfoLines(lines: List<String>) {
	if (lines.isEmpty()) {
		return
	}

	div(classes = setOf("job-meta-info-group")) {
		fun addRow(text: String) {
			div(text, classes = setOf("job-meta-info"))
		}

		if (lines.size <= 2) {
			for (line in lines) {
				addRow(line)
			}
		} else {
			val splitAt = (lines.size + 1) / 2
			addRow(lines.take(splitAt).joinToString(", "))
			addRow(lines.drop(splitAt).joinToString(", "))
		}
	}
}

/** Metadata lines for a job, in display order. */
internal fun JobData.metaInfoLines(): List<String> {
	val d = asDynamic()
	val lines = mutableListOf<String>()

	fun addHandlerLines(mapSize: String, helicalSymmetry: String = "") {
		if (mapSize.isNotBlank()) {
			lines.add(mapSize)
		}
		if (helicalSymmetry.isNotBlank()) {
			lines.add(helicalSymmetry)
		}
	}
	when (this) {
		is SingleParticleImageHandlerData -> addHandlerLines(mapSize)
		is SingleParticleHelixToolboxData -> addHandlerLines(mapSize, helicalSymmetry)
		is SingleParticleStackHandlerData -> addHandlerLines(mapSize)
		else -> {}
	}

	val infoString = d.jobInfoString as? String
	if (!infoString.isNullOrBlank()) {
		val displayInfo = when (this) {
			is SingleParticleHelixInimodel2dData ->
				infoString.replace("particles", "classes").replace("projections", "classes")
			is TomographyRelionRefinementData,
			is TomographyRelionClass3dData,
			is TomographyInitialRefineRelionData,
			is SingleParticleInitialRefineRelionData,
			is SingleParticleRelionClass3dData,
			is SingleParticleRelionRefinementData,
			is SingleParticleRelionCtfRefineData,
			is SingleParticleRelionPolishData -> infoString.replace("projections", "particles")
			else -> infoString
		}
		// Detect the refinement format: "Iteration N: X from Y projections|particles"
		// STA/SVA uses the same "Iteration N: …" shape but the second part is not a map count.
		val isSva = this is Tomography3DAVGData
			|| this is TomographySvaCenterData
			|| this is TomographySvaClassifyData
			|| this is TomographySvaRefineData
			|| this is TomographySvaMraData
		val colonIdx = displayInfo.indexOf(':')
		if (colonIdx > 0 && displayInfo.startsWith("Iteration ") && !isSva) {
			val iterationNumber = displayInfo.substring("Iteration ".length, colonIdx).trim()
			val countPart = displayInfo.substring(colonIdx + 1).trim()
			lines.add("Map(s): $countPart")
			lines.add("Iteration(s): $iterationNumber")
		} else {
			for (part in displayInfo.split(":").reversed()) {
				val trimmed = part.trim()
				if (trimmed.isNotEmpty()) {
					lines.add(trimmed)
				}
			}
		}
	}

	if (this is SingleParticleClassSelectionData || this is SingleParticleClass3dSelectionData || this is TomographyClassSelectionData || this is TomographyClass3dSelectionData || this is TomographySvaClassifyData) {
		val selected = when (this) {
			is SingleParticleClassSelectionData -> selectedClassNums
			is SingleParticleClass3dSelectionData -> selectedClassNums
			is TomographyClassSelectionData -> selectedClassNums
			is TomographyClass3dSelectionData -> selectedClassNums
			is TomographySvaClassifyData -> selectedClassNums
			else -> emptyList()
		}
		if (selected.isEmpty()) {
			lines.add("No classes selected")
		} else if (selected.size == 1) {
			lines.add("Class ${selected.first()} selected")
		} else {
			lines.add("Classes ${selected.joinToString(", ")} selected")
		}
		if (this is TomographySvaClassifyData) {
			referenceClassNum?.let { lines.add("Reference class $it") }
		}
	}

	val numClasses = (d.numClasses as? Number)?.toLong()
	if (numClasses != null) {
		lines.add("${numClasses.formatWithDigitGroupsSeparator()} class(es)")
	}

	val numMicrographs = (d.numMicrographs as? Number)?.toLong()
	if (numMicrographs != null) {
		lines.add("${numMicrographs.formatWithDigitGroupsSeparator()} micrograph(s)")
	}

	val numParticles = (d.numParticles as? Number)?.toLong()
	if (numParticles != null && (this !is TomographySvaClassifyData || numParticles > 0L)) {
		lines.add(
			when (this) {
				is SingleParticleClassSelectionData ->
					"${numParticles.formatWithDigitGroupsSeparator()} segment(s) selected"
				is TomographyClassSelectionData,
				is TomographySvaClassifyData ->
					"${numParticles.formatWithDigitGroupsSeparator()} particle(s) selected"
				is SingleParticleClass2dRefinementData,
				is SingleParticleRelionExtractData,
				is TomographyStackExtractData ->
					"${numParticles.formatWithDigitGroupsSeparator()} extracted particle(s)"
				is TomographySubvolExtractData ->
					"${numParticles.formatWithDigitGroupsSeparator()} sub-volume(s)"
				is SingleParticleFineRefinementData,
				is TomographyFineRefinementData ->
					"${numParticles.formatWithDigitGroupsSeparator()} particle(s) after filtering"
				else ->
					"${numParticles.formatWithDigitGroupsSeparator()} particle(s)"
			}
		)
	}

	val numTiltSeries = (d.numTiltSeries as? Number)?.toLong()
	if (numTiltSeries != null) {
		lines.add("${numTiltSeries.formatWithDigitGroupsSeparator()} tilt-series")
	}

	val numSeries = (d.numSeries as? Number)?.toLong()
	if (numSeries != null && numTiltSeries == null) {
		lines.add("${numSeries.formatWithDigitGroupsSeparator()} tilt-series")
	}

	return lines.distinct()
}
