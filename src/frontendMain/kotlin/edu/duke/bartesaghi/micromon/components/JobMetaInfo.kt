package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.services.JobData
import io.kvision.core.Container
import io.kvision.html.div


/**
 * Adds the metadata for a job to the receiver container, using at most two rows in
 * the block view bar — matching the layout used by micrograph/tilt-series stats + PypStatsLine.
 * Mirrors the metadata shown on the block's card in the project gallery view.
 */
fun Container.addJobMetaInfo(job: JobData) {
	val lines = job.metaInfoLines()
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

	val infoString = d.jobInfoString as? String
	if (!infoString.isNullOrBlank()) {
		// Detect the refinement format: "Iteration N: X from Y projections"
		val colonIdx = infoString.indexOf(':')
		if (colonIdx > 0 && infoString.startsWith("Iteration ")) {
			val iterationNumber = infoString.substring("Iteration ".length, colonIdx).trim()
			val projectionPart = infoString.substring(colonIdx + 1).trim()
			lines.add("Map(s): $projectionPart")
			lines.add("Iteration(s): $iterationNumber")
		} else {
			for (part in infoString.split(":").reversed()) {
				val trimmed = part.trim()
				if (trimmed.isNotEmpty()) {
					lines.add(trimmed)
				}
			}
		}
	}

	val numMicrographs = (d.numMicrographs as? Number)?.toLong()
	if (numMicrographs != null) {
		lines.add("${numMicrographs.formatWithDigitGroupsSeparator()} micrograph(s)")
	}

	val numParticles = (d.numParticles as? Number)?.toLong()
	if (numParticles != null) {
		lines.add("${numParticles.formatWithDigitGroupsSeparator()} particle(s)")
	}

	val numTiltSeries = (d.numTiltSeries as? Number)?.toLong()
	if (numTiltSeries != null) {
		lines.add("$numTiltSeries tilt-series")
	}

	return lines
}
