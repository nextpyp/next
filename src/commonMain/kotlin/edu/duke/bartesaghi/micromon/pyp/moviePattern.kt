package edu.duke.bartesaghi.micromon.pyp

import kotlinx.serialization.Serializable


const val DEFAULT_MOVIE_PATTERN = "TILTSERIES_SCANORD_ANGLE.tif"


enum class MoviePatternToken {
	TILTSERIES,
	SCANORD,
	ANGLE;

	companion object {
		fun fromName(name: String): MoviePatternToken? =
			values().firstOrNull { it.name == name }
	}
}


data class MoviePatternParts(
	val tokens: Set<MoviePatternToken>,
	val middleLiteral: String,
	val extension: String
)


fun parseMoviePatternParts(pattern: String): MoviePatternParts {
	if (pattern.isEmpty()) {
		return MoviePatternParts(emptySet(), "", "tif")
	}
	val extension = if ('.' in pattern) pattern.substringAfterLast('.') else "tif"
	val stem = if ('.' in pattern) pattern.substringBeforeLast('.') else pattern
	val tokens = MoviePatternToken.values().filter { stem.contains(it.name) }.toSet()
	var middle = stem
	for (token in MoviePatternToken.values()) {
		middle = middle.replace(token.name, "")
	}
	val middleLiteral = when {
		middle.replace("_", "").isEmpty() -> ""
		else -> {
			val trimmed = middle.trim('_')
			if (trimmed.isEmpty()) "" else "_$trimmed"
		}
	}
	return MoviePatternParts(tokens, middleLiteral, extension)
}


fun rebuildMoviePattern(parts: MoviePatternParts): String {
	val stem = MoviePatternToken.values()
		.filter { it in parts.tokens }
		.joinToString("_") { it.name } + parts.middleLiteral
	return if (parts.extension.isNotEmpty()) "$stem.${parts.extension}" else stem
}


fun withPatternToken(
	parts: MoviePatternParts,
	token: MoviePatternToken,
	enabled: Boolean
): MoviePatternParts {
	val tokens = parts.tokens.toMutableSet()
	if (enabled) {
		tokens.add(token)
	} else {
		tokens.remove(token)
	}
	return parts.copy(tokens = tokens)
}


sealed class MoviePatternPiece {
	data class Token(val token: MoviePatternToken) : MoviePatternPiece()
	data class Literal(val text: String) : MoviePatternPiece()
}


@Serializable
data class MoviePatternMatch(
	val filename: String,
	val series: String?,
	val scanOrd: Int?,
	val angle: Double?
)


@Serializable
data class MoviePatternGroup(
	val series: String,
	val tilts: List<MoviePatternMatch>
)


@Serializable
data class MoviePatternPreview(
	val matches: List<MoviePatternMatch>,
	val unmatched: List<String>,
	val groups: List<MoviePatternGroup>,
	val warnings: List<String>,
	val truncated: Boolean = false
)


@Serializable
data class MoviePatternSuggestion(
	val pattern: String,
	val score: Double,
	val seriesCount: Int,
	val matched: Int,
	val unmatched: Int,
	val reason: String
)


private val MOVIE2REGEX_STAR = "[\\w,\\W]+"
private const val MOVIE2REGEX_STAR_NUM_LETTER = "[0-9a-zA-Z]+"
private val REGEX_METACHARS = setOf('\\', '^', '$', '.', '|', '?', '*', '+', '(', ')', '[', ']', '{', '}')


fun regexEscapeLiteral(text: String): String =
	buildString {
		for (ch in text) {
			if (ch in REGEX_METACHARS) {
				append('\\')
			}
			append(ch)
		}
	}


/**
 * Port of PYP `movie2regex`. The resulting string is a full-match regex (`^…$`).
 *
 * Literals are escaped as regex metacharacters only. PYP also backslash-escapes `_` and `-`,
 * but those are not special outside a character class and are rejected by Kotlin/JS Unicode regexes.
 */
fun movie2regex(pattern: String, filename: String = "*"): String {
	val out = StringBuilder()
	out.append('^')
	var i = 0
	while (i < pattern.length) {
		when {
			pattern.startsWith("TILTSERIES", i) -> {
				if (filename == "*") {
					out.append('(').append(MOVIE2REGEX_STAR).append(')')
				} else {
					out.append('(').append(regexEscapeLiteral(filename)).append(')')
				}
				i += "TILTSERIES".length
			}
			pattern.startsWith("SCANORD", i) -> {
				out.append("(\\d+)")
				i += "SCANORD".length
			}
			pattern.startsWith("ANGLE", i) -> {
				out.append("([+-]?[0-9]+(\\.[0-9]+)?)")
				i += "ANGLE".length
			}
			pattern[i] == '*' -> {
				out.append(MOVIE2REGEX_STAR_NUM_LETTER)
				i += 1
			}
			else -> {
				out.append(regexEscapeLiteral(pattern[i].toString()))
				i += 1
			}
		}
	}
	out.append('$')
	return out.toString()
}


fun parseMoviePatternPieces(pattern: String): List<MoviePatternPiece> {
	if (pattern.isEmpty()) {
		return emptyList()
	}
	val tokens = MoviePatternToken.values().map { it.name }
	val pieces = ArrayList<MoviePatternPiece>()
	var i = 0
	while (i < pattern.length) {
		val token = tokens.firstOrNull { pattern.startsWith(it, i) }
		if (token != null) {
			pieces.add(MoviePatternPiece.Token(MoviePatternToken.valueOf(token)))
			i += token.length
		} else {
			val next = tokens.mapNotNull { name ->
				val at = pattern.indexOf(name, i)
				if (at >= 0) at else null
			}.minOrNull() ?: pattern.length
			pieces.add(MoviePatternPiece.Literal(pattern.substring(i, next)))
			i = next
		}
	}
	return pieces
}


fun moviePatternPiecesToString(pieces: List<MoviePatternPiece>): String =
	pieces.joinToString("") { piece ->
		when (piece) {
			is MoviePatternPiece.Token -> piece.token.name
			is MoviePatternPiece.Literal -> piece.text
		}
	}


/** Capture-group index (1-based) for each token, accounting for ANGLE's inner decimal group. */
fun moviePatternTokenGroups(pattern: String): Map<MoviePatternToken, Int> {
	val found = MoviePatternToken.values()
		.filter { pattern.contains(it.name) }
		.sortedBy { pattern.indexOf(it.name) }
	val groups = HashMap<MoviePatternToken, Int>()
	var group = 1
	for (token in found) {
		groups[token] = group
		group += 1
		if (token == MoviePatternToken.ANGLE) {
			group += 1
		}
	}
	return groups
}


fun matchMovieFilename(pattern: String, filename: String): MoviePatternMatch? =
	movieFilenameMatcher(pattern)?.invoke(filename)


/**
 * Compiles [pattern] once and returns a matcher that can be applied to many filenames,
 * or null if the pattern does not compile.
 */
fun movieFilenameMatcher(pattern: String): ((String) -> MoviePatternMatch?)? {
	val regex = try {
		Regex(movie2regex(pattern))
	} catch (t: Throwable) {
		return null
	}
	val groups = moviePatternTokenGroups(pattern)
	return { filename ->
		regex.matchEntire(filename)?.let { match ->
			fun group(token: MoviePatternToken): String? =
				groups[token]?.let { index ->
					if (index in match.groupValues.indices) match.groupValues[index].takeIf { it.isNotEmpty() } else null
				}
			MoviePatternMatch(
				filename = filename,
				series = group(MoviePatternToken.TILTSERIES),
				scanOrd = group(MoviePatternToken.SCANORD)?.toIntOrNull(),
				angle = group(MoviePatternToken.ANGLE)?.toDoubleOrNull()
			)
		}
	}
}


data class TiltScheme(
	val anglesInOrder: List<Double>,
	val angleByScanord: Map<Int, Double>,
	val scanordByAngle: Map<Double, Int>
) {
	fun angleForScanord(scanOrd: Int): Double? =
		angleByScanord[scanOrd] ?: anglesInOrder.getOrNull(scanOrd)

	fun scanordForAngle(angle: Double, tolerance: Double = 0.05): Int? {
		scanordByAngle[angle]?.let { return it }
		val close = scanordByAngle.entries.firstOrNull { kotlin.math.abs(it.key - angle) <= tolerance }
		if (close != null) {
			return close.value
		}
		val idx = anglesInOrder.indexOfFirst { kotlin.math.abs(it - angle) <= tolerance }
		return idx.takeIf { it >= 0 }
	}

	val isEmpty: Boolean
		get() = anglesInOrder.isEmpty() && angleByScanord.isEmpty() && scanordByAngle.isEmpty()
}


fun parseTiltScheme(text: String): TiltScheme {
	val anglesInOrder = ArrayList<Double>()
	val angleByScanord = LinkedHashMap<Int, Double>()
	val scanordByAngle = LinkedHashMap<Double, Int>()
	fun addScanordAngle(scanOrd: Int, angle: Double) {
		if (scanOrd !in angleByScanord) {
			angleByScanord[scanOrd] = angle
		}
		if (angle !in scanordByAngle) {
			scanordByAngle[angle] = scanOrd
		}
	}
	val parts = text.split('\n', ',', ';')
	for (raw in parts) {
		val line = raw.trim()
		if (line.isEmpty() || line.startsWith("#")) {
			continue
		}
		val sep = when {
			':' in line -> ':'
			'=' in line -> '='
			else -> null
		}
		if (sep != null) {
			val left = line.substringBefore(sep).trim()
			val right = line.substringAfter(sep).trim()
			val leftInt = left.toIntOrNull()
			val leftDouble = left.toDoubleOrNull()
			val rightInt = right.toIntOrNull()
			val rightDouble = right.toDoubleOrNull()
			when {
				leftInt != null && rightDouble != null && (right.contains('.') || right.startsWith('-') || rightDouble != rightInt?.toDouble()) -> {
					angleByScanord[leftInt] = rightDouble
					addScanordAngle(leftInt, rightDouble)
				}
				leftDouble != null && rightInt != null && (left.contains('.') || left.startsWith('-') || leftInt == null) -> {
					scanordByAngle[leftDouble] = rightInt
					addScanordAngle(rightInt, leftDouble)
				}
				leftInt != null && rightDouble != null -> {
					angleByScanord[leftInt] = rightDouble
					addScanordAngle(leftInt, rightDouble)
				}
				leftDouble != null -> {
					anglesInOrder.add(leftDouble)
				}
			}
		} else {
			line.toDoubleOrNull()?.let { anglesInOrder.add(it) }
		}
	}
	if (anglesInOrder.isNotEmpty()) {
		anglesInOrder.forEachIndexed { index, angle ->
			addScanordAngle(index, angle)
		}
	}
	return TiltScheme(anglesInOrder, angleByScanord, scanordByAngle)
}


fun serializeTiltSchemeScanordToAngle(map: Map<Int, Double>): String =
	map.toList()
		.sortedBy { it.first }
		.joinToString("\n") { (scanOrd, angle) -> "$scanOrd: $angle" }


fun serializeTiltSchemeAngleToScanord(map: Map<Double, Int>): String =
	map.toList()
		.sortedBy { it.first }
		.joinToString("\n") { (angle, scanOrd) -> "$angle: $scanOrd" }


fun collectMatchedScanords(filenames: List<String>, pattern: String): List<Int> =
	filenames.mapNotNull { matchMovieFilename(pattern, it)?.scanOrd }
		.toSet()
		.sorted()


fun collectMatchedAngles(filenames: List<String>, pattern: String): List<Double> =
	filenames.mapNotNull { matchMovieFilename(pattern, it)?.angle }
		.toSet()
		.sorted()


data class ScanordFilenameExample(
	val scanOrd: Int,
	val filename: String,
)


data class AngleFilenameExample(
	val angle: Double,
	val filename: String,
)


/**
 * Unique SCANORD values with one example filename each.
 * Prefers filenames from the largest matching tilt series so the table reads as one series.
 */
fun collectMatchedScanordExamples(filenames: List<String>, pattern: String): List<ScanordFilenameExample> {
	val matches = filenames.mapNotNull { matchMovieFilename(pattern, it) }
		.filter { it.scanOrd != null }
	if (matches.isEmpty()) {
		return emptyList()
	}
	val preferred = matches.groupBy { it.series.orEmpty() }
		.maxByOrNull { it.value.size }
		?.value
		.orEmpty()
	val preferredByOrd = preferred.associateBy { it.scanOrd!! }
	val fallbackByOrd = matches.associateBy { it.scanOrd!! }
	return matches.map { it.scanOrd!! }.toSet().sorted().map { ord ->
		val file = preferredByOrd[ord]?.filename ?: fallbackByOrd.getValue(ord).filename
		ScanordFilenameExample(ord, file)
	}
}


/**
 * Unique ANGLE values with one example filename each.
 * Prefers filenames from the largest matching tilt series so the table reads as one series.
 */
fun collectMatchedAngleExamples(filenames: List<String>, pattern: String): List<AngleFilenameExample> {
	val matches = filenames.mapNotNull { matchMovieFilename(pattern, it) }
		.filter { it.angle != null }
	if (matches.isEmpty()) {
		return emptyList()
	}
	val preferred = matches.groupBy { it.series.orEmpty() }
		.maxByOrNull { it.value.size }
		?.value
		.orEmpty()
	val preferredByAngle = preferred.associateBy { it.angle!! }
	val fallbackByAngle = matches.associateBy { it.angle!! }
	return matches.map { it.angle!! }.toSet().sorted().map { angle ->
		val file = preferredByAngle[angle]?.filename ?: fallbackByAngle.getValue(angle).filename
		AngleFilenameExample(angle, file)
	}
}


/** Groups that have both order and angle on every tilt, fullest first. */
fun completeMoviePatternGroups(preview: MoviePatternPreview, limit: Int = 5): List<MoviePatternGroup> =
	preview.groups
		.filter { group ->
			group.tilts.isNotEmpty() &&
				group.tilts.all { it.angle != null && it.scanOrd != null }
		}
		.sortedByDescending { it.tilts.size }
		.take(limit)


fun applyTiltScheme(match: MoviePatternMatch, scheme: TiltScheme): MoviePatternMatch {
	if (scheme.isEmpty) {
		return match
	}
	val angle = match.angle ?: match.scanOrd?.let { scheme.angleForScanord(it) }
	val scanOrd = match.scanOrd ?: match.angle?.let { scheme.scanordForAngle(it) }
	return match.copy(scanOrd = scanOrd, angle = angle)
}


/**
 * Sidecar files PYP reads when [movie_pattern] is missing SCANORD and/or ANGLE.
 * Lines must align with movies in sorted-filename order (same as PYP's sorted(listdir)).
 */
data class TiltSchemeSidecar(
	val series: String,
	/** One angle per sorted movie; null means do not write `.rawtlt`. */
	val rawtlt: List<String>?,
	/** One scanord per sorted movie; null means do not write `.order`. */
	val order: List<String>?
)


/**
 * Build per–tilt-series `.rawtlt` / `.order` contents from filenames + tilt scheme.
 * Matches the session daemon handoff: files are consumed by PYP preprocess when tokens
 * are missing from [pattern].
 */
fun buildTiltSchemeSidecars(
	filenames: List<String>,
	pattern: String,
	scheme: TiltScheme
): List<TiltSchemeSidecar> {
	if (scheme.isEmpty || pattern.isBlank()) {
		return emptyList()
	}
	val hasScanord = pattern.contains("SCANORD")
	val hasAngle = pattern.contains("ANGLE")
	if (hasScanord && hasAngle) {
		return emptyList()
	}

	val bySeries = filenames
		.mapNotNull { matchMovieFilename(pattern, it) }
		.filter { !it.series.isNullOrBlank() }
		.groupBy { it.series!! }

	val sidecars = ArrayList<TiltSchemeSidecar>()
	for ((series, matches) in bySeries) {
		// PYP: detected_movies = sorted(listdir) matches
		val sorted = matches.sortedBy { it.filename }
		val rawtlt = if (!hasAngle) {
			val lines = ArrayList<String>(sorted.size)
			var ok = true
			for ((index, match) in sorted.withIndex()) {
				val angle = match.angle
					?: match.scanOrd?.let { scheme.angleForScanord(it) }
					?: scheme.anglesInOrder.getOrNull(index)
				if (angle == null) {
					ok = false
					break
				}
				lines.add(formatTiltSchemeAngle(angle))
			}
			lines.takeIf { ok && it.size == sorted.size }
		} else {
			null
		}
		val order = if (!hasScanord) {
			val lines = ArrayList<String>(sorted.size)
			var ok = true
			for ((index, match) in sorted.withIndex()) {
				val scanOrd = match.scanOrd
					?: match.angle?.let { scheme.scanordForAngle(it) }
					?: index.takeIf { !hasAngle }
				if (scanOrd == null) {
					ok = false
					break
				}
				lines.add(scanOrd.toString())
			}
			lines.takeIf { ok && it.size == sorted.size }
		} else {
			null
		}
		if (rawtlt == null && order == null) {
			continue
		}
		sidecars.add(TiltSchemeSidecar(series, rawtlt, order))
	}
	return sidecars.sortedBy { it.series }
}


fun formatTiltSchemeAngle(angle: Double): String {
	val asInt = angle.toInt()
	return if (angle == asInt.toDouble()) {
		asInt.toString()
	} else {
		angle.toString()
	}
}


data class FilenameAnnotation(
	val seriesIndices: Set<Int>,
	val scanOrdIndex: Int?,
	val angleIndex: Int?,
	val ignoreIndices: Set<Int>
)


/**
 * Map a saved movie_pattern back onto a filename for the annotate UI.
 * Returns null when the filename does not match the pattern.
 */
fun inferAnnotationFromPattern(pattern: String, filename: String): FilenameAnnotation? {
	val segments = splitFilenameSegments(filename)
	if (segments.isEmpty() || pattern.isBlank()) {
		return null
	}
	val regex = try {
		Regex(movie2regex(pattern))
	} catch (t: Throwable) {
		return null
	}
	val match = regex.matchEntire(filename) ?: return null
	val tokenGroups = moviePatternTokenGroups(pattern)

	fun indicesInRange(range: IntRange): Set<Int> =
		segments.indices.filter { idx ->
			val seg = segments[idx]
			!seg.isDelimiter &&
				seg.start >= range.first &&
				seg.start + seg.text.length - 1 <= range.last
		}.toSet()

	var searchFrom = 0
	fun locate(value: String): IntRange? {
		if (value.isEmpty()) {
			return null
		}
		val start = filename.indexOf(value, searchFrom)
		if (start < 0) {
			return null
		}
		searchFrom = start + value.length
		return start until (start + value.length)
	}

	val seriesRange = tokenGroups[MoviePatternToken.TILTSERIES]?.let { locate(match.groupValues[it]) }
	val scanRange = tokenGroups[MoviePatternToken.SCANORD]?.let { locate(match.groupValues[it]) }
	val angleRange = tokenGroups[MoviePatternToken.ANGLE]?.let { locate(match.groupValues[it]) }

	val series = seriesRange?.let { indicesInRange(it) } ?: emptySet()
	val scanIndices = scanRange?.let { indicesInRange(it) } ?: emptySet()
	val angleIndices = angleRange?.let { indicesInRange(it) } ?: emptySet()
	val scan = scanIndices.firstOrNull()
	val angle = angleIndices.firstOrNull()

	val ignore = linkedSetOf<Int>()
	if (pattern.contains('*')) {
		val labeled = series + scanIndices + angleIndices
		val lastTokenEnd = listOfNotNull(
			angleRange?.last,
			scanRange?.last,
			seriesRange?.last
		).maxOrNull() ?: -1
		val extDot = filename.lastIndexOf('.')
		val tailPattern = pattern
			.let { value -> if ('.' in value) value.substringBeforeLast('.') else value }
			.substringAfter(MoviePatternToken.ANGLE.name)
		val fixedLiterals = tailPattern.split('*')
			.map { literal -> literal.replace("_", "").replace("-", "").replace(".", "") }
			.filter { literal -> literal.isNotEmpty() }
		for ((idx, seg) in segments.withIndex()) {
			if (seg.isDelimiter || idx in labeled) {
				continue
			}
			if (seg.start <= lastTokenEnd) {
				continue
			}
			if (extDot > 0 && seg.start >= extDot) {
				continue
			}
			if (seg.text in fixedLiterals) {
				continue
			}
			ignore.add(idx)
		}
	}

	return FilenameAnnotation(series, scan, angle, ignore)
}


fun previewMoviePattern(
	filenames: List<String>,
	pattern: String,
	truncated: Boolean = false,
	tiltScheme: TiltScheme? = null
): MoviePatternPreview {
	if (pattern.isBlank()) {
		return MoviePatternPreview(
			matches = emptyList(),
			unmatched = filenames,
			groups = emptyList(),
			warnings = listOf("Frame pattern is empty."),
			truncated = truncated
		)
	}
	val matches = ArrayList<MoviePatternMatch>()
	val unmatched = ArrayList<String>()
	for (name in filenames) {
		val parsed = matchMovieFilename(pattern, name)
		if (parsed != null) {
			matches.add(if (tiltScheme != null) applyTiltScheme(parsed, tiltScheme) else parsed)
		} else {
			unmatched.add(name)
		}
	}
	val grouped = matches
		.groupBy { it.series ?: "" }
		.map { (series, tilts) ->
			MoviePatternGroup(
				series = series,
				tilts = tilts.sortedWith(compareBy<MoviePatternMatch> { it.angle ?: Double.MAX_VALUE }.thenBy { it.scanOrd ?: Int.MAX_VALUE })
			)
		}
		.sortedBy { it.series }

	val warnings = ArrayList<String>()
	if (filenames.isEmpty()) {
		warnings.add("No movie files to preview. Add a path on the Sources tab.")
	} else if (matches.isEmpty()) {
		warnings.add("No filenames match this pattern.")
	}
	if (!pattern.contains(MoviePatternToken.TILTSERIES.name) && matches.isNotEmpty()) {
		warnings.add("Pattern has no TILTSERIES token, so files cannot be grouped into tilt-series.")
	}
	if (grouped.size == 1 && matches.size > 8 && pattern.contains(MoviePatternToken.TILTSERIES.name)) {
		warnings.add("All matching files grouped into one tilt-series. TILTSERIES may be matching too much of the filename.")
	}
	val extensions = filenames.map { name -> name.substringAfterLast('.', "") }.filter { it.isNotEmpty() }.toSet()
	val patternExt = pattern.substringAfterLast('.', "")
	if (patternExt.isNotEmpty() && extensions.isNotEmpty() && patternExt !in extensions && matches.isEmpty()) {
		warnings.add("Pattern extension .$patternExt does not match the selected files (${extensions.joinToString { ".$it" }}).")
	}
	for (group in grouped) {
		val orders = group.tilts.mapNotNull { it.scanOrd }
		if (orders.size != orders.toSet().size) {
			warnings.add("Series ${group.series.ifEmpty { "(unnamed)" }} has duplicate SCANORD values.")
		}
		if (group.tilts.any { it.angle == null }) {
			warnings.add("Series ${group.series.ifEmpty { "(unnamed)" }} is missing tilt angles. Add ANGLE to the pattern or provide a tilt scheme.")
		}
		if (group.tilts.any { it.scanOrd == null }) {
			warnings.add("Series ${group.series.ifEmpty { "(unnamed)" }} is missing acquisition order. Add SCANORD to the pattern or provide a tilt scheme.")
		}
		val outOfRange = group.tilts.mapNotNull { it.angle }.filter { it < -90.0 || it > 90.0 }
		if (outOfRange.isNotEmpty()) {
			warnings.add("Series ${group.series.ifEmpty { "(unnamed)" }} has implausible tilt angles.")
		}
	}
	if (truncated) {
		warnings.add("Preview uses a sample of the matching files.")
	}
	return MoviePatternPreview(
		matches = matches,
		unmatched = unmatched,
		groups = grouped,
		warnings = warnings,
		truncated = truncated
	)
}


fun suggestMoviePatterns(filenames: List<String>, limit: Int = 8): List<MoviePatternSuggestion> {
	if (filenames.isEmpty()) {
		return emptyList()
	}
	val extensions = filenames
		.map { it.substringAfterLast('.', "") }
		.filter { it.isNotEmpty() }
		.groupingBy { it }
		.eachCount()
		.entries
		.sortedByDescending { it.value }
		.map { it.key }
	val ext = extensions.firstOrNull() ?: "tif"
	val catalog = LinkedHashSet<String>()
	for (suffix in listOf(ext) + extensions.filter { it != ext }.take(2)) {
		catalog.add("TILTSERIES_SCANORD_ANGLE.$suffix")
		catalog.add("TILTSERIES_ANGLE_SCANORD.$suffix")
		catalog.add("TILTSERIES_SCANORD_ANGLE_EER.$suffix")
		catalog.add("TILTSERIES-SCANORD-ANGLE.$suffix")
		catalog.add("TILTSERIES_SCANORD.$suffix")
		catalog.add("TILTSERIES_ANGLE.$suffix")
	}
	inferSharedSuffixPatterns(filenames, ext).forEach { catalog.add(it) }

	return catalog.map { pattern ->
		val preview = previewMoviePattern(filenames, pattern)
		scoreSuggestion(pattern, preview, filenames.size)
	}
		.filter { it.matched > 0 }
		.sortedWith(compareByDescending<MoviePatternSuggestion> { it.score }.thenBy { it.pattern })
		.take(limit)
}


private fun inferSharedSuffixPatterns(filenames: List<String>, ext: String): List<String> {
	val sample = filenames.take(20)
	val tails = sample.map { name ->
		val stem = name.substringBeforeLast('.', name)
		val idx = stem.indexOfLast { it.isLetter() && !it.isDigit() }
		if (idx >= 0) stem.substring(idx) else ""
	}
	val commonTail = tails.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
		?.takeIf { it.length >= 2 && tails.count { tail -> tail == it } >= sample.size / 2 }
		?: return emptyList()
	return listOf("TILTSERIES_SCANORD_ANGLE$commonTail.$ext")
}


private fun scoreSuggestion(pattern: String, preview: MoviePatternPreview, total: Int): MoviePatternSuggestion {
	val matched = preview.matches.size
	val unmatched = preview.unmatched.size
	val seriesCount = preview.groups.count { it.series.isNotEmpty() }
	val tiltCounts = preview.groups.map { it.tilts.size }
	val tiltSpread = if (tiltCounts.size >= 2) {
		val mean = tiltCounts.average()
		tiltCounts.map { (it - mean) * (it - mean) }.average()
	} else {
		0.0
	}
	val angles = preview.matches.mapNotNull { it.angle }
	val plausibleAngles = angles.count { it in -90.0..90.0 }
	val uniqueOrders = preview.groups.sumOf { group -> group.tilts.mapNotNull { it.scanOrd }.toSet().size }
	var score = 0.0
	if (total > 0) {
		score += 40.0 * matched / total
	}
	if (seriesCount > 1) {
		score += 20.0
	} else if (seriesCount == 1 && matched > 4) {
		score -= 10.0
	}
	if (tiltSpread < 4.0 && tiltCounts.isNotEmpty()) {
		score += 15.0
	}
	if (angles.isNotEmpty()) {
		score += 15.0 * plausibleAngles / angles.size
	}
	if (uniqueOrders >= matched && matched > 0) {
		score += 10.0
	}
	val reason = buildString {
		append("$matched of $total files")
		if (seriesCount > 0) {
			append(" · $seriesCount tilt-series")
		}
	}
	return MoviePatternSuggestion(
		pattern = pattern,
		score = score,
		seriesCount = seriesCount,
		matched = matched,
		unmatched = unmatched,
		reason = reason
	)
}


data class FilenameSegment(
	val text: String,
	val start: Int,
	val isDelimiter: Boolean
)


private fun isFilenameNumericSign(filename: String, index: Int, end: Int): Boolean {
	if (index >= end || filename[index] != '-') {
		return false
	}
	if (index + 1 >= end || !filename[index + 1].isDigit()) {
		return false
	}
	if (index == 0) {
		return true
	}
	val prev = filename[index - 1]
	return prev == '_' || prev == '-' || prev == '.' || prev == '(' || prev == '[' || prev == '{'
}


private fun isFilenameFloatDot(filename: String, index: Int, end: Int): Boolean {
	if (index <= 0 || index + 1 >= end || filename[index] != '.') {
		return false
	}
	return filename[index - 1].isDigit() && filename[index + 1].isDigit()
}


private fun isFilenameBracket(ch: Char): Boolean =
	ch == '[' || ch == ']' || ch == '(' || ch == ')' || ch == '{' || ch == '}'


private fun isFilenameDelimiter(filename: String, index: Int, end: Int): Boolean {
	if (index >= end) {
		return false
	}
	val ch = filename[index]
	return ch == '_' ||
		isFilenameBracket(ch) ||
		(ch == '-' && !isFilenameNumericSign(filename, index, end)) ||
		(ch == '.' && !isFilenameFloatDot(filename, index, end))
}


fun splitFilenameSegments(filename: String): List<FilenameSegment> {
	val segments = ArrayList<FilenameSegment>()
	if (filename.isEmpty()) {
		return segments
	}
	val extDot = filename.lastIndexOf('.')
	val stemEnd = if (extDot > 0) extDot else filename.length
	var i = 0
	while (i < stemEnd) {
		when {
			isFilenameDelimiter(filename, i, stemEnd) -> {
				segments.add(FilenameSegment(filename[i].toString(), i, true))
				i += 1
			}
			else -> {
				val start = i
				if (isFilenameNumericSign(filename, i, stemEnd)) {
					i += 1
				}
				while (i < stemEnd && !isFilenameDelimiter(filename, i, stemEnd)) {
					i += 1
				}
				if (i == start) {
					i += 1
				}
				segments.add(FilenameSegment(filename.substring(start, i), start, false))
			}
		}
	}
	if (extDot > 0) {
		segments.add(FilenameSegment(".", extDot, true))
		if (extDot + 1 < filename.length) {
			segments.add(FilenameSegment(filename.substring(extDot + 1), extDot + 1, false))
		}
	}
	return segments
}


fun wildcardPatternForIgnored(text: String): String {
	if (text.isEmpty()) {
		return "*"
	}
	val out = StringBuilder()
	var inRun = false
	for (ch in text) {
		if (ch.isLetterOrDigit()) {
			if (!inRun) {
				out.append('*')
				inRun = true
			}
		} else {
			out.append(ch)
			inRun = false
		}
	}
	return if (out.isEmpty()) "*" else out.toString()
}


/**
 * Build a movie_pattern from labeled non-delimiter segment indices.
 * Consecutive series labels (including delimiters between them) become one TILTSERIES token.
 * Ignored segments become `*` wildcards, preserving non-alphanumeric characters (so `16.50.54` becomes `*.*.*`).
 */
fun moviePatternFromLabeledSegments(
	filename: String,
	seriesIndices: Set<Int>,
	scanOrdIndex: Int?,
	angleIndex: Int?,
	ignoreIndices: Set<Int> = emptySet()
): String {
	val segments = splitFilenameSegments(filename)
	if (segments.isEmpty()) {
		return filename
	}
	fun isLabeled(index: Int): Boolean =
		(index in seriesIndices && !segments[index].isDelimiter) ||
			index == scanOrdIndex ||
			index == angleIndex ||
			(index in ignoreIndices && !segments[index].isDelimiter)

	val pieces = ArrayList<MoviePatternPiece>()
	var i = 0
	while (i < segments.size) {
		when {
			i in seriesIndices && !segments[i].isDelimiter -> {
				pieces.add(MoviePatternPiece.Token(MoviePatternToken.TILTSERIES))
				var j = i + 1
				while (j < segments.size) {
					if (j in seriesIndices && !segments[j].isDelimiter) {
						j += 1
					} else if (segments[j].isDelimiter && j + 1 < segments.size && (j + 1) in seriesIndices) {
						j += 1
					} else {
						break
					}
				}
				i = j
			}
			scanOrdIndex == i -> {
				pieces.add(MoviePatternPiece.Token(MoviePatternToken.SCANORD))
				i += 1
			}
			angleIndex == i -> {
				pieces.add(MoviePatternPiece.Token(MoviePatternToken.ANGLE))
				i += 1
			}
			i in ignoreIndices && !segments[i].isDelimiter -> {
				pieces.add(MoviePatternPiece.Literal(wildcardPatternForIgnored(segments[i].text)))
				i += 1
			}
			else -> {
				val literal = StringBuilder(segments[i].text)
				i += 1
				while (i < segments.size && !isLabeled(i)) {
					literal.append(segments[i].text)
					i += 1
				}
				pieces.add(MoviePatternPiece.Literal(literal.toString()))
			}
		}
	}
	return moviePatternPiecesToString(pieces)
}
