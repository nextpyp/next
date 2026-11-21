package edu.duke.bartesaghi.micromon.pyp

import kotlinx.serialization.Serializable


@Serializable
data class MdocTilt(
	val filename: String,
	val angle: Double?,
	val order: Int?,
	val dateTime: MdocDateTime?,
	val movieFound: Boolean = true
)


@Serializable
data class MdocDateTime(
	val year: Int,
	val month: Int,
	val day: Int,
	val hour: Int,
	val minute: Int,
	val second: Int
) : Comparable<MdocDateTime> {
	override fun compareTo(other: MdocDateTime): Int =
		compareValuesBy(this, other, { it.year }, { it.month }, { it.day }, { it.hour }, { it.minute }, { it.second })

	override fun toString(): String =
		"${year.toString().padStart(4, '0')}-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')} " +
			"${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}:${second.toString().padStart(2, '0')}"
}


@Serializable
data class MdocScopeFields(
	val pixelSpacing: Double? = null,
	val voltage: Double? = null,
	val rotationAngle: Double? = null,
	val exposureDose: Double? = null,
	val magnification: Double? = null
)


@Serializable
data class ParsedMdoc(
	val path: String,
	val seriesName: String,
	val imageFileStem: String?,
	val tilts: List<MdocTilt>,
	val scope: MdocScopeFields,
	val errors: List<String>
)


@Serializable
data class MdocSeriesPreview(
	val series: String,
	val mdocCount: Int,
	val tilts: List<MdocTilt>,
	val angleMin: Double?,
	val angleMax: Double?,
	val firstTime: String?,
	val lastTime: String?,
	val moviesMissing: Int,
	val imageFileStem: String?,
	val errors: List<String>
)


@Serializable
data class MdocScopeFieldPreview(
	val reading: Double? = null,
	val consistent: Boolean = true,
	val min: Double? = null,
	val max: Double? = null,
	val present: Boolean = false
)


@Serializable
data class MdocPreview(
	val mdocCount: Int,
	val layout: String,
	val series: List<MdocSeriesPreview>,
	val warnings: List<String>,
	val scopePixel: MdocScopeFieldPreview,
	val scopeVoltage: MdocScopeFieldPreview,
	val scopeTiltAxis: MdocScopeFieldPreview,
	val scopeDose: MdocScopeFieldPreview,
	val scopeMagnification: MdocScopeFieldPreview,
	/**
	 * Tilts per series. [MdocScopeFieldPreview.reading] is the most common count even when
	 * series disagree (e.g. a tilt-series still being acquired), so it can still be applied.
	 * Only filled by full mdoc parses ([buildMdocPreview]), not header-only scope reads.
	 */
	val scopeNumTilts: MdocScopeFieldPreview = MdocScopeFieldPreview()
)


private val MONTHS = listOf(
	"jan", "feb", "mar", "apr", "may", "jun",
	"jul", "aug", "sep", "oct", "nov", "dec"
)

private val DATETIME_TWO_SPACES = Regex("""^(\d{2,4})-([A-Za-z]{3})-(\d{2,4})  (\d{1,2}):(\d{2}):(\d{2})$""")
private val DATETIME_DAY_FIRST = Regex("""^(\d{1,2})-([A-Za-z]{3})-(\d{2,4})  (\d{1,2}):(\d{2}):(\d{2})$""")

// SerialEM title line, e.g. `[T = SerialEM: ...   Tilt axis angle = 85.1, binning = 1  spot = 9  camera = 0]`
private val TITLE_TILT_AXIS = Regex("""Tilt axis angle\s*=\s*(-?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)

/**
 * Tilt-axis angle from an mdoc `[T = ...]` title line, or null when the line has none.
 * Used when sections carry no `RotationAngle` (pyp itself only reads `RotationAngle`).
 */
fun parseMdocTitleTiltAxis(line: String): Double? =
	if (line.startsWith("[T")) TITLE_TILT_AXIS.find(line)?.groupValues?.get(1)?.toDoubleOrNull() else null


fun mdocDoubleStem(filename: String): String {
	val base = filename.substringAfterLast('/').substringAfterLast('\\')
	val withoutMdoc = if (base.endsWith(".mdoc", ignoreCase = true)) {
		base.dropLast(5)
	} else {
		base
	}
	val dot = withoutMdoc.lastIndexOf('.')
	return if (dot > 0) withoutMdoc.substring(0, dot) else withoutMdoc
}


/**
 * True when ImageFile matches the mdoc basename, or is a suffix after a separator
 * (e.g. mdoc `1_ts11.mdoc` with `ImageFile = ts11`).
 */
fun mdocImageFileMatchesSeries(imageFileStem: String, seriesName: String): Boolean {
	if (imageFileStem.equals(seriesName, ignoreCase = true)) {
		return true
	}
	if (seriesName.length > imageFileStem.length &&
		seriesName.endsWith(imageFileStem, ignoreCase = true)
	) {
		val before = seriesName[seriesName.length - imageFileStem.length - 1]
		return before == '_' || before == '-' || before == '.'
	}
	if (imageFileStem.length > seriesName.length &&
		imageFileStem.endsWith(seriesName, ignoreCase = true)
	) {
		val before = imageFileStem[imageFileStem.length - seriesName.length - 1]
		return before == '_' || before == '-' || before == '.'
	}
	return false
}


fun mdocSubframeBasename(subFramePath: String): String {
	val normalized = subFramePath.trim().replace('\\', '/')
	return normalized.substringAfterLast('/')
}


/** SerialEM often writes ExposureDose = 0 when unset; treat that as absent. */
fun mdocExposureDoseOrNull(value: Double?): Double? =
	value?.takeIf { it > 0.0 }


fun mdocPrefixedBasename(seriesName: String, basename: String, separator: String = "_"): String {
	if (basename.isEmpty()) {
		return basename
	}
	if (basename.startsWith(seriesName) || basename.startsWith(seriesName, ignoreCase = true)) {
		return basename
	}
	// Overlap when SubFramePath already includes the end of the mdoc name:
	// mdoc 1_ts11.mdoc + SubFramePath ts11_000.tif → 1_ts11_000.tif
	val maxOverlap = minOf(seriesName.length, basename.length)
	for (k in maxOverlap downTo 1) {
		if (seriesName.regionMatches(seriesName.length - k, basename, 0, k, ignoreCase = true)) {
			return seriesName.dropLast(k) + basename
		}
	}
	return seriesName + separator + basename
}


/**
 * Names a SubFramePath movie may have on disk, most literal first. SerialEM writes tilt angles
 * in brackets (`Position_04_001[-10.00]_EER.eer`), which archives such as EMPIAR often store as
 * `Position_04_001_-10.00_EER.eer`. Same rule as pyp `mdoc_frame_name_variants`.
 */
fun mdocFrameNameVariants(basename: String): List<String> =
	if ('[' in basename || ']' in basename) {
		listOf(basename, basename.replace("[", "_").replace("]", ""))
	} else {
		listOf(basename)
	}


fun findMdocMovie(
	basename: String,
	seriesName: String,
	movieBasenames: Collection<String>,
	prefixWithMdoc: Boolean,
	separator: String = "_"
): String? {
	if (movieBasenames.isEmpty()) {
		return null
	}
	val lower = HashMap<String, String>()
	for (name in movieBasenames) {
		val key = name.lowercase()
		if (key !in lower) {
			lower[key] = name
		}
	}
	fun hit(candidate: String): String? {
		if (candidate.isEmpty()) {
			return null
		}
		return lower[candidate.lowercase()]
	}
	val variants = mdocFrameNameVariants(basename)
	for (variant in variants) {
		hit(variant)?.let { return it }
	}
	hit(seriesName)?.let { return it }
	if (prefixWithMdoc) {
		for (variant in variants) {
			hit(mdocPrefixedBasename(seriesName, variant, separator))?.let { return it }
		}
		val suffix = basename.lowercase()
		val suffixHits = movieBasenames.filter { name ->
			val lowerName = name.lowercase()
			lowerName != suffix && lowerName.endsWith(suffix)
		}
		if (suffixHits.size == 1) {
			return suffixHits[0]
		}
	}
	return null
}


fun mdocTiltDisplayName(
	basename: String,
	seriesName: String,
	prefixWithMdoc: Boolean,
	separator: String = "_"
): String =
	if (prefixWithMdoc) mdocPrefixedBasename(seriesName, basename, separator) else basename


fun parseMdocDateTime(raw: String): MdocDateTime? {
	val text = raw.trim()
	fun monthNum(name: String): Int? {
		val idx = MONTHS.indexOf(name.lowercase())
		return if (idx >= 0) idx + 1 else null
	}
	fun yearFrom(value: String): Int {
		val parsed = value.toIntOrNull() ?: return 0
		return if (value.length <= 2) {
			if (parsed <= 68) 2000 + parsed else 1900 + parsed
		} else {
			parsed
		}
	}
	DATETIME_TWO_SPACES.matchEntire(text)?.let { match ->
		val y = match.groupValues[1]
		val d = match.groupValues[3]
		// %Y-%b-%d or %y-%b-%d when first token is year-like (4 digits or we treat first as year)
		if (y.length == 4 || (y.length == 2 && d.length == 2)) {
			val month = monthNum(match.groupValues[2]) ?: return@let
			return MdocDateTime(
				year = yearFrom(y),
				month = month,
				day = d.toInt(),
				hour = match.groupValues[4].toInt(),
				minute = match.groupValues[5].toInt(),
				second = match.groupValues[6].toInt()
			)
		}
	}
	DATETIME_DAY_FIRST.matchEntire(text)?.let { match ->
		val month = monthNum(match.groupValues[2]) ?: return@let
		return MdocDateTime(
			year = yearFrom(match.groupValues[3]),
			month = month,
			day = match.groupValues[1].toInt(),
			hour = match.groupValues[4].toInt(),
			minute = match.groupValues[5].toInt(),
			second = match.groupValues[6].toInt()
		)
	}
	return null
}


/**
 * Reads global microscope fields from the mdoc header and the first tilt section
 * (ExposureDose is often per-tilt). Stops before later ZValue blocks.
 */
fun parseMdocScopeHeader(text: String): MdocScopeFields {
	var pixelSpacing: Double? = null
	var voltage: Double? = null
	var rotationAngle: Double? = null
	var exposureDose: Double? = null
	var magnification: Double? = null
	var titleTiltAxis: Double? = null
	var zValueCount = 0

	for (rawLine in text.lineSequence()) {
		val line = rawLine.trimEnd()
		when {
			line.startsWith("[ZValue") -> {
				zValueCount += 1
				if (zValueCount > 1) {
					break
				}
			}
			line.startsWith("[T") && titleTiltAxis == null -> {
				titleTiltAxis = parseMdocTitleTiltAxis(line)
			}
			line.startsWith("PixelSpacing") && pixelSpacing == null -> {
				pixelSpacing = line.substringAfter('=', "").trim().toDoubleOrNull()
			}
			line.startsWith("Voltage") && voltage == null -> {
				voltage = line.substringAfter('=', "").trim().toDoubleOrNull()
			}
			line.startsWith("Magnification") && magnification == null -> {
				magnification = line.substringAfter('=', "").trim().toDoubleOrNull()
			}
			line.startsWith("ExposureDose") && exposureDose == null -> {
				exposureDose = mdocExposureDoseOrNull(line.substringAfter('=', "").trim().toDoubleOrNull())
			}
			line.startsWith("RotationAngle") && rotationAngle == null -> {
				rotationAngle = line.substringAfter('=', "").trim().toDoubleOrNull()
			}
		}
		if (
			pixelSpacing != null &&
			voltage != null &&
			rotationAngle != null &&
			exposureDose != null &&
			magnification != null &&
			zValueCount >= 1
		) {
			break
		}
	}

	return MdocScopeFields(
		pixelSpacing = pixelSpacing,
		voltage = voltage,
		rotationAngle = rotationAngle ?: titleTiltAxis,
		exposureDose = exposureDose,
		magnification = magnification
	)
}


fun buildMdocScopePreview(
	scopes: List<MdocScopeFields>,
	mdocCount: Int,
	warnings: List<String> = emptyList(),
	scopeTiltAxis: Double? = null
): MdocPreview {
	val outWarnings = warnings.toMutableList()
	if (mdocCount == 0) {
		outWarnings.add("No mdoc files found. Set a location of mdoc files on the Sources tab, or place *.mdoc next to the movies.")
	}
	val firstRotation = scopes.firstNotNullOfOrNull { it.rotationAngle }
	if (firstRotation != null && scopeTiltAxis != null && kotlin.math.abs(firstRotation - scopeTiltAxis) > 0.01) {
		outWarnings.add(
			"Specified tilt-axis angle $scopeTiltAxis differs from the mdoc value $firstRotation. " +
				"SerialEM measures it from a different reference, so they need not match; check the Tilt-axis angle in Microscope parameters."
		)
	}
	return MdocPreview(
		mdocCount = mdocCount,
		layout = "scope-only",
		series = emptyList(),
		warnings = outWarnings.distinct(),
		scopePixel = summarizeScopeField(scopes.map { it.pixelSpacing }, 0.01),
		scopeVoltage = summarizeScopeField(scopes.map { it.voltage }, 0.1),
		scopeTiltAxis = summarizeScopeField(scopes.map { it.rotationAngle }, 0.01),
		scopeDose = summarizeScopeField(scopes.map { mdocExposureDoseOrNull(it.exposureDose) }, 0.01),
		scopeMagnification = summarizeScopeField(scopes.map { it.magnification }, 1.0)
	)
}


fun parseMdocText(path: String, text: String, multipleMdocs: Boolean): ParsedMdoc {
	val errors = ArrayList<String>()
	var imageFileStem: String? = null
	var tiltAngle: Double? = null
	var pixelSpacing: Double? = null
	var voltage: Double? = null
	var rotationAngle: Double? = null
	var exposureDose: Double? = null
	var magnification: Double? = null
	var titleTiltAxis: Double? = null
	val frames = ArrayList<MdocTilt>()
	val seriesName = mdocDoubleStem(path)
	// DateTime may appear before SubFramePath. Hold it until the next frame,
	// and drop it at each [ZValue] so a header timestamp is not applied.
	var pendingDateTime: MdocDateTime? = null

	for (rawLine in text.lineSequence()) {
		val line = rawLine.trimEnd()
		when {
			line.startsWith("[ZValue") -> {
				pendingDateTime = null
			}
			line.startsWith("[T") && titleTiltAxis == null -> {
				titleTiltAxis = parseMdocTitleTiltAxis(line)
			}
			line.startsWith("ImageFile") -> {
				if (imageFileStem == null) {
					val value = line.substringAfter('=', "").trim()
					imageFileStem = value.substringAfterLast('/').substringAfterLast('\\')
						.substringBeforeLast('.')
						.ifEmpty { null }
				}
			}
			line.startsWith("PixelSpacing") && pixelSpacing == null -> {
				pixelSpacing = line.substringAfter('=', "").trim().toDoubleOrNull()
			}
			line.startsWith("Voltage") && voltage == null -> {
				voltage = line.substringAfter('=', "").trim().toDoubleOrNull()
			}
			line.startsWith("Magnification") && magnification == null -> {
				magnification = line.substringAfter('=', "").trim().toDoubleOrNull()
			}
			line.startsWith("ExposureDose") && exposureDose == null -> {
				exposureDose = mdocExposureDoseOrNull(line.substringAfter('=', "").trim().toDoubleOrNull())
			}
			line.startsWith("TiltAngle") -> {
				tiltAngle = line.substringAfter('=', "").trim().toDoubleOrNull()
			}
			line.startsWith("RotationAngle") && rotationAngle == null -> {
				rotationAngle = line.substringAfter('=', "").trim().toDoubleOrNull()
			}
			line.startsWith("SubFramePath") -> {
				val value = line.substringAfter('=', "").trim()
				val filename = mdocSubframeBasename(value).ifEmpty { pypMdocStemAsFrame(path) }
				frames.add(MdocTilt(filename = filename, angle = tiltAngle, order = null, dateTime = pendingDateTime))
				pendingDateTime = null
			}
			line.startsWith("DateTime") -> {
				val time = line.substringAfter('=', "").trim()
				val parsed = parseMdocDateTime(time)
				if (parsed == null) {
					errors.add("$time cannot be matched by the pattern.")
				} else if (frames.isNotEmpty() && frames.last().dateTime == null) {
					val last = frames.removeLast()
					frames.add(last.copy(dateTime = parsed))
				} else {
					pendingDateTime = parsed
				}
			}
		}
	}

	if (frames.isEmpty()) {
		errors.add("No SubFramePath entries.")
	}
	frames.forEach { tilt ->
		if (tilt.angle == null) {
			errors.add("Tilt ${tilt.filename} is missing TiltAngle.")
		}
		if (tilt.dateTime == null && errors.none { it.contains("cannot be matched") }) {
			errors.add("Tilt ${tilt.filename} is missing DateTime.")
		}
		if (tilt.angle != null && (tilt.angle < -90.0 || tilt.angle > 90.0)) {
			errors.add("Tilt ${tilt.filename} has implausible angle ${tilt.angle}.")
		}
	}

	val sorted = frames.sortedWith(compareBy<MdocTilt, MdocDateTime?>(nullsLast()) { it.dateTime })
	val ordered = sorted.mapIndexed { index, tilt -> tilt.copy(order = index) }

	if (imageFileStem != null && !mdocImageFileMatchesSeries(imageFileStem, seriesName)) {
		errors.add("ImageFile stem $imageFileStem does not match mdoc series name $seriesName.")
	}

	return ParsedMdoc(
		path = path,
		seriesName = seriesName,
		imageFileStem = imageFileStem,
		tilts = ordered,
		scope = MdocScopeFields(
			pixelSpacing = pixelSpacing,
			voltage = voltage,
			rotationAngle = rotationAngle ?: titleTiltAxis,
			exposureDose = exposureDose,
			magnification = magnification
		),
		errors = errors
	)
}


/** PYP: `Path(file).stem.replace(".mdoc", "")` when more than one mdoc is in the parse list. */
fun pypMdocStemAsFrame(path: String): String {
	val base = path.substringAfterLast('/').substringAfterLast('\\')
	val stem = if (base.contains('.')) base.substringBeforeLast('.') else base
	return stem.replace(".mdoc", "")
}


fun markMdocMoviesFound(
	parsed: ParsedMdoc,
	movieBasenames: Set<String>,
	prefixWithMdoc: Boolean = false,
	separator: String = "_"
): ParsedMdoc {
	val tilts = parsed.tilts.map { tilt ->
		val found = findMdocMovie(
			basename = mdocSubframeBasename(tilt.filename).ifEmpty { tilt.filename },
			seriesName = parsed.seriesName,
			movieBasenames = movieBasenames,
			prefixWithMdoc = prefixWithMdoc,
			separator = separator
		)
		tilt.copy(movieFound = found != null)
	}
	val missing = tilts.count { !it.movieFound }
	val errors = parsed.errors.toMutableList()
	if (missing > 0) {
		val hint = if (prefixWithMdoc) {
			"$missing movie(s) referenced by SubFramePath were not found in the Sources folder (as filenames, with mdoc-name prefix)."
		} else {
			"$missing movie(s) referenced by SubFramePath were not found in the Sources folder. Matching uses filenames only, not the original absolute paths."
		}
		errors.add(hint)
	}
	return parsed.copy(tilts = tilts, errors = errors)
}


fun buildMdocPreview(
	parsedDocs: List<ParsedMdoc>,
	scopeTiltAxis: Double? = null,
	listedMdocCount: Int? = null,
): MdocPreview {
	val warnings = ArrayList<String>()
	val listedCount = listedMdocCount?.takeIf { it >= 0 }
	if (parsedDocs.isEmpty()) {
		warnings.add("No mdoc files found. Set a location of mdoc files on the Sources tab, or place *.mdoc next to the movies.")
		return MdocPreview(
			mdocCount = listedCount ?: 0,
			layout = "none",
			series = emptyList(),
			warnings = warnings,
			scopePixel = MdocScopeFieldPreview(null, true, present = false),
			scopeVoltage = MdocScopeFieldPreview(null, true, present = false),
			scopeTiltAxis = MdocScopeFieldPreview(null, true, present = false),
			scopeDose = MdocScopeFieldPreview(null, true, present = false),
			scopeMagnification = MdocScopeFieldPreview(null, true, present = false)
		)
	}

	val tiltCounts = parsedDocs.map { it.tilts.size }
	val onePerTilt = tiltCounts.count { it <= 1 } >= parsedDocs.size / 2 && parsedDocs.size > 1
	val layout = if (onePerTilt) "one-per-tilt" else "one-per-series"

	val series = if (onePerTilt) {
		parsedDocs.groupBy { it.imageFileStem ?: it.seriesName.substringBeforeLast('_') }
			.map { (name, docs) ->
				val allTilts = framesFromMdocs(docs)
				seriesPreview(name, docs.size, allTilts, docs)
			}
			.sortedBy { it.series }
	} else {
		parsedDocs.map { doc ->
			seriesPreview(doc.seriesName, 1, doc.tilts, listOf(doc))
		}.sortedBy { it.series }
	}

	val names = series.map { it.series }
	if (names.size != names.toSet().size) {
		warnings.add("Duplicate tilt-series names from mdoc files.")
	}
	series.forEach { item ->
		warnings.addAll(item.errors)
	}

	val firstRotation = parsedDocs.firstNotNullOfOrNull { it.scope.rotationAngle }
	if (firstRotation != null && scopeTiltAxis != null && kotlin.math.abs(firstRotation - scopeTiltAxis) > 0.01) {
		warnings.add(
			"Specified tilt-axis angle $scopeTiltAxis differs from the mdoc value $firstRotation. " +
				"SerialEM measures it from a different reference, so they need not match; check the Tilt-axis angle in Microscope parameters."
		)
	}

	val mdocCount = listedCount ?: parsedDocs.size
	if (listedCount != null && listedCount > parsedDocs.size) {
		warnings.add("Preview parsed ${parsedDocs.size} of $listedCount mdoc files.")
	}

	return MdocPreview(
		mdocCount = mdocCount,
		layout = layout,
		series = series,
		warnings = warnings.distinct(),
		scopePixel = summarizeScopeField(parsedDocs.map { it.scope.pixelSpacing }, 0.01),
		scopeVoltage = summarizeScopeField(parsedDocs.map { it.scope.voltage }, 0.1),
		scopeTiltAxis = summarizeScopeField(parsedDocs.map { it.scope.rotationAngle }, 0.01),
		scopeDose = summarizeScopeField(parsedDocs.map { mdocExposureDoseOrNull(it.scope.exposureDose) }, 0.01),
		scopeMagnification = summarizeScopeField(parsedDocs.map { it.scope.magnification }, 1.0),
		scopeNumTilts = summarizeTiltCounts(series.map { it.tilts.size })
	)
}


/**
 * Summarize tilts per series. The reading is the most common non-zero count (ties go to the
 * larger count), so a partially acquired or aborted series does not hide the usual value.
 */
fun summarizeTiltCounts(counts: List<Int>): MdocScopeFieldPreview {
	val present = counts.filter { it > 0 }
	if (present.isEmpty()) {
		return MdocScopeFieldPreview(null, consistent = true, present = false)
	}
	val mode = present.groupingBy { it }.eachCount()
		.entries
		.maxWithOrNull(compareBy<Map.Entry<Int, Int>> { it.value }.thenBy { it.key })!!
		.key
	val min = present.minOrNull()!!
	val max = present.maxOrNull()!!
	return MdocScopeFieldPreview(
		reading = mode.toDouble(),
		consistent = min == max,
		min = min.toDouble(),
		max = max.toDouble(),
		present = true
	)
}


private fun framesFromMdocs(docs: List<ParsedMdoc>): List<MdocTilt> {
	val combined = docs.flatMap { it.tilts }
	val sorted = combined.sortedWith(compareBy<MdocTilt, MdocDateTime?>(nullsLast()) { it.dateTime })
	return sorted.mapIndexed { index, tilt -> tilt.copy(order = index) }
}


private fun seriesPreview(
	name: String,
	mdocCount: Int,
	tilts: List<MdocTilt>,
	docs: List<ParsedMdoc>
): MdocSeriesPreview {
	val angles = tilts.mapNotNull { it.angle }
	val times = tilts.mapNotNull { it.dateTime }
	return MdocSeriesPreview(
		series = name,
		mdocCount = mdocCount,
		tilts = tilts,
		angleMin = angles.minOrNull(),
		angleMax = angles.maxOrNull(),
		firstTime = times.minOrNull()?.toString(),
		lastTime = times.maxOrNull()?.toString(),
		moviesMissing = tilts.count { !it.movieFound },
		imageFileStem = docs.firstNotNullOfOrNull { it.imageFileStem },
		errors = docs.flatMap { it.errors }.distinct()
	)
}


fun summarizeScopeField(values: List<Double?>, tolerance: Double): MdocScopeFieldPreview {
	val present = values.filterNotNull()
	if (present.isEmpty()) {
		return MdocScopeFieldPreview(null, consistent = true, present = false)
	}
	val min = present.minOrNull()
	val max = present.maxOrNull()
	val consistent = min != null && max != null && kotlin.math.abs(max - min) <= tolerance
	val value = if (consistent) present.first() else null
	return MdocScopeFieldPreview(reading = value, consistent = consistent, min = min, max = max, present = true)
}
