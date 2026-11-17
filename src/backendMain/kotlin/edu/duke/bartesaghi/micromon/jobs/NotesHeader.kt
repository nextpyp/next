package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.PypStats
import edu.duke.bartesaghi.micromon.services.SingleParticleClass2dRefinementData
import edu.duke.bartesaghi.micromon.services.SingleParticleClassSelectionData
import edu.duke.bartesaghi.micromon.services.SingleParticleHelixInimodel2dData
import edu.duke.bartesaghi.micromon.services.SingleParticleInitialRefineRelionData
import edu.duke.bartesaghi.micromon.services.SingleParticleRelionClass3dData
import edu.duke.bartesaghi.micromon.services.SingleParticleRelionCtfRefineData
import edu.duke.bartesaghi.micromon.services.SingleParticleRelionExtractData
import edu.duke.bartesaghi.micromon.services.SingleParticleRelionPolishData
import edu.duke.bartesaghi.micromon.services.SingleParticleRelionRefinementData
import edu.duke.bartesaghi.micromon.services.Tomography3DAVGData
import edu.duke.bartesaghi.micromon.services.TomographyClassSelectionData
import edu.duke.bartesaghi.micromon.services.TomographyInitialRefineRelionData
import edu.duke.bartesaghi.micromon.services.TomographyRelionClass3dData
import edu.duke.bartesaghi.micromon.services.TomographyRelionRefinementData
import edu.duke.bartesaghi.micromon.services.TomographyStackExtractData
import edu.duke.bartesaghi.micromon.services.TomographySubvolExtractData
import edu.duke.bartesaghi.micromon.services.TomographySvaCenterData
import edu.duke.bartesaghi.micromon.services.TomographySvaClassifyData
import edu.duke.bartesaghi.micromon.services.TomographySvaMraData
import edu.duke.bartesaghi.micromon.services.TomographySvaRefineData
import java.util.Locale


/**
 * Block identity for the notes PDF: the name on the diagram, microscope stats,
 * and the same count lines the block status bar shows.
 */
object NotesHeader {

	suspend fun forJob(job: Job): NotesPdf.Header {
		val metadata = try {
			job.data().metadataLines()
		} catch (_: Throwable) {
			emptyList()
		}
		val stats = try {
			job.pypParameters()?.let { PypStats.fromArgValues(it).describe() }
		} catch (_: Throwable) {
			null
		}
		return NotesPdf.Header(
			projectName = job.projectName(),
			blockName = job.blockName(),
			stats = stats,
			metadata = metadata,
		)
	}

	private fun Job.projectName(): String =
		try {
			val project = projectOrThrow()
			project.projectNumber?.let { number -> "P$number-${project.name}" } ?: project.name
		} catch (_: Throwable) {
			""
		}

	private fun Job.blockName(): String =
		jobNumber?.let { number -> "B$number-$name" } ?: name

	private fun PypStats.describe(): String {
		fun one(label: String, value: String?, unit: String) =
			if (value == null) "$label (unknown)" else "$label $value $unit"
		return listOf(
			one("Voltage", scopeVoltage?.let { formatDecimal(it) }, "kV"),
			one("Pixel size", scopePixel?.let { formatDecimal(it.v) }, "A"),
			one("Dose rate", scopeDoseRate?.let { formatDecimal(it) }, "e-/A^2"),
		).joinToString(", ")
	}

	private fun formatDecimal(value: Double): String =
		String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')

	/** Same facts as the block status bar, one line each. */
	private fun JobData.metadataLines(): List<String> {
		val lines = mutableListOf<String>()
		val infoString = prop("jobInfoString") as? String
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

		if (this is SingleParticleClassSelectionData || this is TomographyClassSelectionData || this is TomographySvaClassifyData) {
			val selected = (prop("selectedClassNums") as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }.orEmpty()
			if (selected.isEmpty()) {
				lines.add("No classes selected")
			} else if (selected.size == 1) {
				lines.add("Class ${selected.first()} selected")
			} else {
				lines.add("Classes ${selected.joinToString(", ")} selected")
			}
			if (this is TomographySvaClassifyData) {
				(prop("referenceClassNum") as? Number)?.toInt()?.let { lines.add("Reference class $it") }
			}
		}

		(prop("numClasses") as? Number)?.toLong()?.let { count ->
			lines.add("${count.grouped()} class(es)")
		}
		(prop("numMicrographs") as? Number)?.toLong()?.let { count ->
			lines.add("${count.grouped()} micrograph(s)")
		}
		(prop("numParticles") as? Number)?.toLong()?.let { count ->
			if (this !is TomographySvaClassifyData || count > 0L) {
				lines.add(
					when (this) {
						is SingleParticleClassSelectionData ->
							"${count.grouped()} segment(s) selected"
						is TomographyClassSelectionData,
						is TomographySvaClassifyData ->
							"${count.grouped()} particle(s) selected"
						is SingleParticleClass2dRefinementData,
						is SingleParticleRelionExtractData,
						is TomographyStackExtractData ->
							"${count.grouped()} extracted particle(s)"
						is TomographySubvolExtractData ->
							"${count.grouped()} sub-volume(s)"
						else ->
							"${count.grouped()} particle(s)"
					}
				)
			}
		}
		val numTiltSeries = (prop("numTiltSeries") as? Number)?.toLong()
		if (numTiltSeries != null) {
			lines.add("${numTiltSeries.grouped()} tilt-series")
		}
		val numSeries = (prop("numSeries") as? Number)?.toLong()
		if (numSeries != null && numTiltSeries == null) {
			lines.add("${numSeries.grouped()} tilt-series")
		}
		return lines.distinct()
	}

	private fun Any.prop(name: String): Any? {
		val getter = "get" + name.replaceFirstChar { it.uppercaseChar() }
		val method = javaClass.methods.firstOrNull { it.name == getter && it.parameterCount == 0 }
			?: return null
		return try {
			method.invoke(this)
		} catch (_: Throwable) {
			null
		}
	}

	private fun Long.grouped(): String =
		String.format(Locale.US, "%,d", this)
}
