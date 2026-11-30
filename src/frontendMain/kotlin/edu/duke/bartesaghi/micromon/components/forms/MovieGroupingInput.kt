package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.ToggleSwitch
import edu.duke.bartesaghi.micromon.onClick
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.MoviePreviewPath
import edu.duke.bartesaghi.micromon.services.Services
import io.kvision.core.onEvent
import io.kvision.form.text.TextInput
import io.kvision.html.*
import io.kvision.panel.SimplePanel
import io.kvision.panel.tabPanel
import kotlinx.browser.window
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay


private const val MDOC_PREVIEW_SERIES_LIMIT = 5
private const val PATTERN_PREVIEW_SERIES_LIMIT = 5


class MovieGroupingInput(
	initialNoFrames: Boolean = false,
	initialSource: String = "pattern",
	initialPattern: String = DEFAULT_MOVIE_PATTERN,
	initialScopePixel: Double? = null,
	initialScopeVoltage: Double? = null,
	initialScopeTiltAxis: Double? = null,
	initialScopeDose: Double? = null,
	initialMdocPrefix: Boolean = false,
	initialMdocPrefixSep: String = "_",
	initialTiltScheme: String = "",
	/** Name of the tab where the movie / mdoc paths are entered, for hints. */
	private val sourcesName: String = "Sources",
	/**
	 * Show the "Order / angles" tilt-scheme editor when the pattern lacks SCANORD or ANGLE.
	 * Sessions turn this off: they use stream.tilt_angles / stream.tilt_order instead.
	 */
	private val showTiltScheme: Boolean = true,
	/** Fill empty pixel size / voltage from mdocs without asking (import blocks only). */
	private val autoFillScope: Boolean = true,
) : SimplePanel(setOf("movie-grouping-input")) {

	var onChange: (() -> Unit)? = null
	var onApplyScope: ((MdocScopeApply) -> Unit)? = null
	/** Fired whenever mdoc preview state changes (for the Microscope-tab banner). */
	var onMdocPreviewStateChange: (() -> Unit)? = null
	var dataPathsProvider: () -> List<DataPathEntry> = { emptyList() }
	/** Fired after the grouping is recomputed, so Run can follow [groupingProblem]. */
	var onGroupingStateChange: (() -> Unit)? = null

	var noFrames: Boolean = initialNoFrames
		private set
	var source: String = initialSource
		private set
	var pattern: String = initialPattern
		private set
	var mdocPrefix: Boolean = initialMdocPrefix
		private set
	var mdocPrefixSep: String = initialMdocPrefixSep.ifBlank { "_" }
		private set
	var tiltSchemeText: String = initialTiltScheme
		private set

	var lastSeriesCount: Int? = null
		private set

	private var movieNames = emptyList<String>()
	private var filesTruncated = false
	private var filesListing = false
	private var mdocPreview: MdocPreview? = null
	private var mdocPreviewLoading = false
	private var mdocPreviewError: String? = null
	private var mdocPreviewRequestId = 0
	private var mdocScopePreview: MdocPreview? = null
	private var mdocScopeLoading = false
	private var mdocScopeError: String? = null
	private var mdocScopeRequestId = 0
	private var suggestions = emptyList<MoviePatternSuggestion>()
	private var showSuggestions = false
	private var showMdocExamples = false
	private var assembledSeriesTabIndex = 0
	private var mdocSeriesTabIndex = 0
	private var annotateSeries = linkedSetOf<Int>()
	private var annotateScan: Int? = null
	private var annotateAngle: Int? = null
	private var annotateIgnore = linkedSetOf<Int>()
	private var annotateFile: String? = null
	private var listJob: Job? = null
	private var mdocJob: Job? = null
	private var mdocScopeJob: Job? = null
	private var didAutoFillScope = false
	/** mdoc paths seen at the last [refreshFromSources], null before the first call */
	private var lastMdocPaths: List<String>? = null

	private var currentScopePixel = initialScopePixel
	private var currentScopeVoltage = initialScopeVoltage
	private var currentScopeTiltAxis = initialScopeTiltAxis
	private var currentScopeDose = initialScopeDose

	var enabled: Boolean = true
		set(value) {
			field = value
			renderBody()
		}

	private val body = div(classes = setOf("movie-grouping-body"))

	/** Mode-dependent content, re-rendered without touching the Movie metadata select. */
	private var modeBody: Div? = null
	private var sourceRow: ArgFormFieldRow? = null
	private var shellNoFrames: Boolean? = null
	private var shellHasMdocPaths: Boolean? = null

	init {
		add(body)
		renderBody()
	}

	fun hasMdocPaths(): Boolean =
		mdocPaths().isNotEmpty()

	/** Filename mode when Sources has no mdoc paths; otherwise the user-selected source. */
	private fun effectiveSource(): String =
		if (hasMdocPaths()) source else "pattern"

	fun mdocPreviewSnapshot(): MdocPreviewState =
		MdocPreviewState(
			hasMdocPaths = hasMdocPaths(),
			loading = mdocScopeLoading,
			error = mdocScopeError,
			preview = mdocScopePreview,
		)

	fun setScopeValues(pixel: Double?, voltage: Double?, tiltAxis: Double?, dose: Double?) {
		currentScopePixel = pixel
		currentScopeVoltage = voltage
		currentScopeTiltAxis = tiltAxis
		currentScopeDose = dose
	}

	fun applyScopeFields(apply: MdocScopeApply) {
		apply.pixel?.let { currentScopePixel = it }
		apply.voltage?.let { currentScopeVoltage = it }
		apply.tiltAxis?.let { currentScopeTiltAxis = it }
		apply.dose?.let { currentScopeDose = it }
	}

	fun refreshFromSources() {
		switchToMdocIfNewlyGiven()
		scheduleFileRefresh()
		scheduleMdocScope()
		scheduleMdocPreview()
	}

	/**
	 * A newly given (or changed, non-empty) mdoc location means the tilt metadata should come
	 * from those mdocs, so select "read from *.mdoc files"; otherwise the form keeps matching
	 * filenames and reports every movie as unmatched. The user can switch back afterwards.
	 * The first call only records the paths the form was opened with.
	 */
	private fun switchToMdocIfNewlyGiven() {
		val paths = mdocPaths()
		val previous = lastMdocPaths
		lastMdocPaths = paths
		if (previous == null || paths == previous || paths.isEmpty() || noFrames || source == "mdoc") {
			return
		}
		source = "mdoc"
		notifyChange()
		// rebuild the whole body so the Movie metadata select shows the new choice
		renderBody()
	}

	fun refreshMdocPreview() {
		scheduleMdocScope()
		scheduleMdocPreview()
	}

	fun applyToArgValues(argValues: ArgValues, pypArgs: Args) {
		pypArgs.movieNoFrames?.let { argValues[it] = noFrames }
		pypArgs.movieSource?.let { argValues[it] = effectiveSource() }
		pypArgs.moviePattern?.let { argValues[it] = pattern.takeIf { value -> value.isNotBlank() } }
		argValues[MicromonArgs.movieMdocPrefix] = mdocPrefix
		argValues[MicromonArgs.movieMdocPrefixSep] = mdocPrefixSep.takeIf { it.isNotBlank() && it != "_" }
		argValues[MicromonArgs.movieTiltScheme] = tiltSchemeText.takeIf { it.isNotBlank() }
	}

	private fun notifyChange() {
		onChange?.invoke()
	}

	private fun notifyMdocPreviewState() {
		onMdocPreviewStateChange?.invoke()
	}

	private fun setNoFrames(value: Boolean) {
		if (noFrames == value) return
		noFrames = value
		notifyChange()
		renderBody()
	}

	private fun setSource(value: String) {
		if (source == value) return
		source = value
		notifyChange()
		renderModeBody()
		scheduleMdocScope()
		scheduleMdocPreview()
	}

	private fun setPattern(value: String, fromUser: Boolean = true) {
		if (pattern == value) return
		pattern = value
		annotateFile?.let { syncAnnotationForFile(it) }
		if (fromUser) {
			notifyChange()
		}
		renderModeBody()
	}

	private fun setMdocPrefix(value: Boolean) {
		if (mdocPrefix == value) return
		mdocPrefix = value
		notifyChange()
		scheduleMdocPreview()
		renderModeBody()
	}

	private fun setMdocPrefixSep(value: String) {
		val next = value.ifBlank { "_" }
		if (mdocPrefixSep == next) return
		mdocPrefixSep = next
		notifyChange()
		if (mdocPrefix) {
			scheduleMdocPreview()
		}
		renderModeBody()
	}

	private fun setTiltSchemeText(value: String) {
		if (tiltSchemeText == value) return
		tiltSchemeText = value
		notifyChange()
		renderModeBody()
	}

	private fun currentTiltScheme(): TiltScheme? =
		tiltSchemeText.takeIf { it.isNotBlank() }?.let { parseTiltScheme(it) }

	private fun moviePreviewPaths(): List<MoviePreviewPath> =
		dataPathsProvider().map { MoviePreviewPath(it.path, it.recursive) }

	private fun mdocPaths(): List<String> =
		dataPathsProvider().mapNotNull { it.mdoc?.takeIf { path -> path.isNotBlank() } }

	private fun scheduleFileRefresh() {
		listJob?.cancel()
		filesListing = true
		listJob = AppScope.launch {
			delay(200)
			val names = ArrayList<String>()
			var truncated = false
			for (entry in dataPathsProvider()) {
				if (entry.path.isBlank()) continue
				try {
					val listed = Services.forms.globPickerList(entry.path, entry.recursive, 2000)
					names.addAll(listed.names)
					if (listed.truncated) {
						truncated = true
					}
				} catch (t: Throwable) {
					// leave names as-is for this path
				}
			}
			movieNames = names
			filesTruncated = truncated
			filesListing = false
			if (annotateFile == null || annotateFile !in movieNames) {
				annotateFile = movieNames.firstOrNull()
			}
			renderModeBody()
		}
	}

	private fun scheduleMdocScope() {
		val paths = mdocPaths()
		if (paths.isEmpty()) {
			mdocScopeJob?.cancel()
			mdocScopePreview = null
			mdocScopeLoading = false
			mdocScopeError = null
			notifyMdocPreviewState()
			return
		}
		val requestId = ++mdocScopeRequestId
		mdocScopeJob?.cancel()
		mdocScopeLoading = true
		mdocScopeError = null
		notifyMdocPreviewState()
		mdocScopeJob = AppScope.launch {
			delay(150)
			try {
				val preview = Services.forms.previewMdocScope(
					moviePreviewPaths(),
					paths,
					currentScopeTiltAxis
				)
				if (requestId == mdocScopeRequestId) {
					mdocScopePreview = preview
					mdocScopeError = null
				}
			} catch (t: Throwable) {
				if (requestId == mdocScopeRequestId) {
					mdocScopePreview = null
					mdocScopeError = t.message?.takeIf { it.isNotBlank() }
						?: "Could not read mdoc microscope parameters."
				}
			} finally {
				if (requestId == mdocScopeRequestId) {
					mdocScopeLoading = false
					autoFillScopeIfNeeded()
					notifyMdocPreviewState()
				}
			}
		}
	}

	private fun scheduleMdocPreview() {
		val paths = mdocPaths().filter { it.isNotBlank() }
		if (paths.isEmpty() || effectiveSource() != "mdoc") {
			mdocJob?.cancel()
			mdocPreview = null
			mdocPreviewLoading = false
			mdocPreviewError = null
			if (source == "mdoc") {
				renderModeBody()
			}
			return
		}
		val requestId = ++mdocPreviewRequestId
		mdocJob?.cancel()
		mdocPreviewLoading = true
		mdocPreviewError = null
		renderModeBody()
		mdocJob = AppScope.launch {
			delay(200)
			try {
				val preview = Services.forms.previewMdoc(
					moviePreviewPaths(),
					paths,
					currentScopeTiltAxis,
					mdocPrefix,
					mdocPrefixSep
				)
				if (requestId == mdocPreviewRequestId) {
					mdocPreview = preview
					mdocPreviewError = null
				}
			} catch (t: Throwable) {
				if (requestId == mdocPreviewRequestId) {
					mdocPreview = null
					mdocPreviewError = t.message?.takeIf { it.isNotBlank() }
						?: "Could not read mdoc files."
				}
			} finally {
				if (requestId == mdocPreviewRequestId) {
					mdocPreviewLoading = false
					renderModeBody()
				}
			}
		}
	}

	private fun autoFillScopeIfNeeded() {
		if (!autoFillScope || didAutoFillScope) {
			return
		}
		val preview = mdocScopePreview ?: return
		val pixel = preview.scopePixel.reading.takeIf { preview.scopePixel.consistent }
		val voltage = preview.scopeVoltage.reading.takeIf { preview.scopeVoltage.consistent }
		val apply = MdocScopeApply(
			pixel = pixel.takeIf { currentScopePixel == null },
			voltage = voltage.takeIf { currentScopeVoltage == null }
		)
		if (apply.pixel == null && apply.voltage == null) {
			return
		}
		didAutoFillScope = true
		onApplyScope?.invoke(apply)
	}

	/** Rebuilds everything, including the Movie metadata select. */
	private fun renderBody() {
		modeBody = null
		sourceRow = null
		shellNoFrames = noFrames
		shellHasMdocPaths = hasMdocPaths()
		body.removeAll()
		body.add(Div(classes = setOf("param-grid", "movie-grouping-layout")).apply {
			val noFramesToggle = ToggleSwitch(
				value = noFrames,
				title = "Select if the files are already tilt-series stacks",
				classes = setOf("arg-bool-toggle", "movie-grouping-toggle")
			).apply {
				id = "movie-grouping-no-frames"
				enabled = this@MovieGroupingInput.enabled
				onChange = { setNoFrames(it) }
			}
			add(
				ArgFormFieldRow(
					name = "No movie frames",
					control = noFramesToggle,
					required = false,
					isSpecified = { noFrames },
					description = "Turn on if each selected file is already a tilt-series stack (no movie frames to group).",
				)
			)

			if (noFrames) {
				lastSeriesCount = if (movieNames.isEmpty()) null else movieNames.size
				return@apply
			}

			add(Div(classes = setOf("args-tree-children")).apply {
				if (hasMdocPaths()) {
					val sourceSelect = BodySelect(
						name = "movie_source",
						options = listOf(
							"pattern" to "infer based on filenames",
							"mdoc" to "read from *.mdoc files",
						),
						value = source,
					).apply {
						disabled = !this@MovieGroupingInput.enabled
						addCssClass("movie-grouping-source-select")
						input.setAttribute("data-width", "100%")
					}
					sourceSelect.onEvent {
						change = {
							setSource(sourceSelect.value ?: "pattern")
						}
					}
					val row = ArgFormFieldRow(
						name = "Movie metadata",
						control = sourceSelect,
						required = false,
						isSpecified = { source != "pattern" },
						description = "How to determine tilt angles and acquisition order for each movie.",
					)
					this@MovieGroupingInput.sourceRow = row
					add(row)
				}

				add(Div(classes = setOf("args-tree-children", "movie-grouping-mode-body")).also {
					this@MovieGroupingInput.modeBody = it
				})
			})
		})
		renderModeBody()
	}

	/**
	 * Rebuilds only the content below the Movie metadata select, so that select (a bootstrap-select
	 * whose menu lives in document.body) is never destroyed while the user is interacting with it.
	 */
	private fun renderModeBody() {
		try {
			renderModeBodyContent()
		} finally {
			onGroupingStateChange?.invoke()
		}
	}

	/**
	 * Why these sources would import no tilt-series, or null when they would import some or it
	 * isn't known yet (no paths, a listing or mdoc preview still loading, or stacks without frames).
	 * A truncated file listing only shows part of the movies, so it warns in the Totals strip
	 * but never blocks Run.
	 */
	fun groupingProblem(): String? {
		if (noFrames) {
			return null
		}
		if (dataPathsProvider().none { it.path.isNotBlank() || !it.mdoc.isNullOrBlank() }) {
			return null
		}
		return if (effectiveSource() == "pattern") {
			if (filesListing || filesTruncated || movieNames.isEmpty()) {
				return null
			}
			val preview = previewMoviePattern(movieNames, pattern, filesTruncated, currentTiltScheme())
			if (preview.groups.isEmpty()) {
				"The movie pattern groups the movies into 0 tilt series"
			} else {
				null
			}
		} else {
			if (mdocPreviewLoading || mdocPreviewError != null) {
				return null
			}
			val preview = mdocPreview
				?: return null
			val seriesCount = when (preview.layout) {
				"one-per-series" -> preview.mdocCount
				else -> preview.series.size
			}
			if (seriesCount == 0) {
				"The mdoc files describe 0 tilt series"
			} else {
				null
			}
		}
	}

	private fun renderModeBodyContent() {
		if (noFrames != shellNoFrames || hasMdocPaths() != shellHasMdocPaths) {
			renderBody()
			return
		}
		if (noFrames) {
			lastSeriesCount = movieNames.size.takeIf { it > 0 }
			return
		}
		val target = modeBody ?: return
		sourceRow?.refreshIcon()
		target.removeAll()
		if (effectiveSource() == "pattern") {
			target.add(annotatePanel())
			val parts = parseMoviePatternParts(pattern)
			val needsScheme = MoviePatternToken.ANGLE !in parts.tokens || MoviePatternToken.SCANORD !in parts.tokens
			if (needsScheme && showTiltScheme) {
				target.add(section("Order / angles") {
					add(tiltSchemeContent())
				})
			}
			target.add(statusStrip())
			target.add(patternPreviewPanel())
		} else {
			target.add(mdocMatchPanel())
			target.add(statusStrip())
			target.add(mdocPreviewPanel())
		}
	}

	/**
	 * Re-renders after the current browser event finishes, so a bootstrap-select can close its own
	 * menu before we remove the select it belongs to.
	 */
	private fun renderModeBodyDeferred() {
		window.setTimeout({ renderModeBody() }, 0)
	}

	private fun statusStrip(): Div =
		section("Totals") {
			add(Div(classes = setOf("movie-grouping-status")).apply {
				when {
					dataPathsProvider().none { it.path.isNotBlank() || !it.mdoc.isNullOrBlank() } -> {
						lastSeriesCount = null
						span("No $sourcesName paths yet", classes = setOf("movie-grouping-summary"))
						span("Add movie or mdoc paths on the $sourcesName tab to preview grouping.", classes = setOf("movie-grouping-hint"))
					}
					effectiveSource() == "pattern" -> {
						val preview = previewMoviePattern(movieNames, pattern, filesTruncated, currentTiltScheme())
						lastSeriesCount = preview.groups.size.takeIf { preview.matches.isNotEmpty() }
						val unmatched = preview.unmatched.size
						val parts = parseMoviePatternParts(pattern)
						val third = when {
							movieNames.isEmpty() -> "no movies"
							MoviePatternToken.TILTSERIES !in parts.tokens -> "needs TILTSERIES"
							unmatched > 0 -> "$unmatched movies unmatched"
							preview.groups.isEmpty() -> "no tilt series"
							else -> "OK"
						}
						span(
							"${preview.groups.size} tilt series · ${preview.matches.size} movies · $third",
							classes = setOf(
								"movie-grouping-summary",
								if (third == "OK") "movie-grouping-status-ok" else "movie-grouping-warning"
							)
						)
					}
					else -> {
						when {
							mdocPreviewLoading -> {
								span("Reading mdoc files…", classes = setOf("movie-grouping-summary"))
							}
							mdocPreviewError != null -> {
								span("mdoc preview failed", classes = setOf("movie-grouping-summary"))
								div(mdocPreviewError!!, classes = setOf("movie-grouping-warning"))
							}
							mdocPreview == null -> {
								lastSeriesCount = null
								span("No mdoc preview yet", classes = setOf("movie-grouping-summary"))
							}
							else -> {
								val preview = mdocPreview!!
								lastSeriesCount = when (preview.layout) {
									"one-per-series" -> preview.mdocCount
									else -> preview.series.size
								}
								val missing = preview.series.sumOf { it.moviesMissing }
								val seriesCount = lastSeriesCount ?: preview.series.size
								val third = when {
									preview.mdocCount == 0 -> "no mdocs"
									missing > 0 -> "$missing movies missing"
									else -> "OK"
								}
								span(
									"$seriesCount tilt series · ${preview.mdocCount} mdoc · $third",
									classes = setOf(
										"movie-grouping-summary",
										if (third == "OK") "movie-grouping-status-ok" else "movie-grouping-warning"
									)
								)
							}
						}
					}
				}
			})
		}

	private fun patternSecondaryControls(): Div {
		val parts = parseMoviePatternParts(pattern)
		return Div(classes = setOf("movie-grouping-pattern-secondary")).apply {
			div(classes = setOf("movie-grouping-field-row", "movie-grouping-pattern-edit")) {
				span("Pattern", classes = setOf("movie-grouping-field-label"))
				if (enabled) {
					val patternInput = TextInput(value = pattern, classes = setOf("movie-grouping-pattern-input")).apply {
						placeholder = "TILTSERIES_SCANORD.tif"
					}
					patternInput.onEvent {
						change = {
							setPattern(patternInput.value?.trim().orEmpty())
						}
						keydown = { e ->
							if (e.key == "Enter") {
								e.preventDefault()
								setPattern(patternInput.value?.trim().orEmpty())
							}
						}
					}
					add(patternInput)
				} else {
					span(pattern, classes = setOf("movie-grouping-pattern-value"))
				}
			}
			if (!parts.tokens.contains(MoviePatternToken.TILTSERIES)) {
				div(
					"TILTSERIES is required to group movies into tilt series.",
					classes = setOf("movie-grouping-warning")
				)
			}
			div(classes = setOf("movie-grouping-token-toggles")) {
				MoviePatternToken.values().forEach { token ->
					val active = token in parts.tokens
					add(tokenChip(token, active, parts))
				}
			}
			div(classes = setOf("movie-grouping-chip-actions")) {
				if (enabled) {
					button(
						if (showSuggestions) "Hide suggestions" else "Suggest from files",
						classes = setOf("movie-grouping-mini")
					).onClick {
						if (showSuggestions) {
							showSuggestions = false
							renderModeBody()
						} else {
							AppScope.launch {
								suggestions = try {
									Services.forms.suggestMoviePatterns(moviePreviewPaths())
								} catch (t: Throwable) {
									suggestMoviePatterns(movieNames)
								}
								showSuggestions = true
								renderModeBody()
							}
						}
					}
					button("Reset", classes = setOf("movie-grouping-mini")).onClick {
						setPattern(DEFAULT_MOVIE_PATTERN)
					}
				}
			}
			if (showSuggestions) {
				add(Div(classes = setOf("movie-grouping-suggestions")).apply {
					if (suggestions.isEmpty()) {
						span("No pattern suggestions from the current $sourcesName files.", classes = setOf("movie-grouping-hint"))
					} else {
						suggestions.take(6).forEach { suggestion ->
							div(classes = setOf("movie-grouping-suggestion")) {
								val apply = button(suggestion.pattern, classes = setOf("movie-grouping-mini"))
								if (enabled) {
									apply.onClick {
										setPattern(suggestion.pattern)
										showSuggestions = false
										renderModeBody()
									}
								} else {
									apply.disabled = true
								}
								span(suggestion.reason, classes = setOf("movie-grouping-hint"))
							}
						}
					}
				})
			}
		}
	}

	private fun tiltSchemeContent(): Div {
		val parts = parseMoviePatternParts(pattern)
		val missingAngle = MoviePatternToken.ANGLE !in parts.tokens
		val missingScanord = MoviePatternToken.SCANORD !in parts.tokens
		val scheme = currentTiltScheme() ?: TiltScheme(emptyList(), emptyMap(), emptyMap())
		return Div(classes = setOf("movie-grouping-scheme")).apply {
			when {
				missingAngle && !missingScanord -> {
					val examples = collectMatchedScanordExamples(movieNames, pattern)
					span(
						"Filenames provide acquisition order. Enter the tilt angle for each order.",
						classes = setOf("movie-grouping-hint")
					)
					if (examples.isEmpty()) {
						span(
							"No SCANORD values found yet. Add movie paths on $sourcesName, or check the pattern.",
							classes = setOf("movie-grouping-warning")
						)
					} else {
						add(scanordAngleTable(examples, scheme))
					}
				}
				missingScanord && !missingAngle -> {
					val examples = collectMatchedAngleExamples(movieNames, pattern)
					span(
						"Filenames provide tilt angle. Enter the acquisition order for each angle.",
						classes = setOf("movie-grouping-hint")
					)
					if (examples.isEmpty()) {
						span(
							"No ANGLE values found yet. Add movie paths on $sourcesName, or check the pattern.",
							classes = setOf("movie-grouping-warning")
						)
					} else {
						add(angleScanordTable(examples, scheme))
					}
				}
				else -> {
					span(
						"Mark Order or Angle on a filename (or enable those tokens) so the table can list values.",
						classes = setOf("movie-grouping-hint")
					)
				}
			}
		}
	}

	private fun scanordAngleTable(examples: List<ScanordFilenameExample>, scheme: TiltScheme): Div =
		Div(classes = setOf("movie-grouping-scheme-table-wrap")).apply {
			val scanords = examples.map { it.scanOrd }
			table(classes = setOf("movie-grouping-scheme-table")) {
				tr {
					th("File")
					th("Order")
					th("Angle (enter)")
				}
				examples.forEach { example ->
					tr {
						td(example.filename)
						td(example.scanOrd.toString())
						td {
							val current = scheme.angleForScanord(example.scanOrd)?.toString() ?: ""
							val input = TextInput(value = current, classes = setOf("movie-grouping-scheme-input")).apply {
								placeholder = "e.g. -60.0"
								disabled = !enabled
							}
							input.onEvent {
								change = {
									val next = LinkedHashMap<Int, Double>()
									scanords.forEach { key ->
										val raw = if (key == example.scanOrd) {
											input.value
										} else {
											scheme.angleForScanord(key)?.toString()
										}
										raw?.trim()?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()?.let { angle ->
											next[key] = angle
										}
									}
									setTiltSchemeText(serializeTiltSchemeScanordToAngle(next))
								}
							}
							add(input)
						}
					}
				}
			}
		}

	private fun angleScanordTable(examples: List<AngleFilenameExample>, scheme: TiltScheme): Div =
		Div(classes = setOf("movie-grouping-scheme-table-wrap")).apply {
			val angles = examples.map { it.angle }
			table(classes = setOf("movie-grouping-scheme-table")) {
				tr {
					th("File")
					th("Angle")
					th("Order (enter)")
				}
				examples.forEach { example ->
					tr {
						td(example.filename)
						td(example.angle.toString())
						td {
							val current = scheme.scanordForAngle(example.angle)?.toString() ?: ""
							val input = TextInput(value = current, classes = setOf("movie-grouping-scheme-input")).apply {
								placeholder = "e.g. 0"
								disabled = !enabled
							}
							input.onEvent {
								change = {
									val next = LinkedHashMap<Double, Int>()
									angles.forEach { key ->
										val raw = if (key == example.angle) {
											input.value
										} else {
											scheme.scanordForAngle(key)?.toString()
										}
										raw?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull()?.let { scanOrd ->
											next[key] = scanOrd
										}
									}
									setTiltSchemeText(serializeTiltSchemeAngleToScanord(next))
								}
							}
							add(input)
						}
					}
				}
			}
		}

	private fun mdocMatchPanel(): Div =
		Div(classes = setOf("param-grid", "movie-grouping-mdoc-match")).apply {
			val prefixToggle = ToggleSwitch(
				value = mdocPrefix,
				title = "Combine the mdoc name with the SubFramePath filename to find movies",
				classes = setOf("arg-bool-toggle", "movie-grouping-toggle")
			).apply {
				id = "movie-grouping-mdoc-prefix"
				enabled = this@MovieGroupingInput.enabled
				onChange = { setMdocPrefix(it) }
			}
			add(
				ArgFormFieldRow(
					name = "Combine with mdoc name",
					control = prefixToggle,
					required = false,
					isSpecified = { mdocPrefix },
					description = if (mdocPrefix) {
						"Builds a lookup name from the mdoc stem and SubFramePath basename (overlap merge when possible)."
					} else {
						"Looks for the SubFramePath basename as-is in $sourcesName."
					},
				)
			)
			if (mdocPrefix) {
				add(Div(classes = setOf("args-tree-children")).apply {
					val sepInput = TextInput(
						value = mdocPrefixSep,
						classes = setOf("form-control"),
					).apply {
						placeholder = "_"
						disabled = !this@MovieGroupingInput.enabled
					}
					sepInput.onEvent {
						change = {
							setMdocPrefixSep(sepInput.value ?: "_")
						}
					}
					add(
						ArgFormFieldRow(
							name = "Separator",
							control = sepInput,
							required = false,
							isSpecified = { mdocPrefixSep != "_" },
							description = "Used only when the mdoc stem and SubFramePath do not already overlap.",
						)
					)
					if (enabled) {
						button(
							if (showMdocExamples) "Hide examples" else "Show examples",
							classes = setOf("movie-grouping-mini")
						).onClick {
							showMdocExamples = !showMdocExamples
							renderModeBody()
						}
					}
					if (showMdocExamples) {
						add(mdocPrefixExamples())
					}
				})
			} else if (enabled) {
				add(Div(classes = setOf("args-tree-children")).apply {
					button(
						if (showMdocExamples) "Hide examples" else "Show examples",
						classes = setOf("movie-grouping-mini")
					).onClick {
						showMdocExamples = !showMdocExamples
						renderModeBody()
					}
					if (showMdocExamples) {
						add(mdocBasenameExamples())
					}
				})
			}
		}

	private fun mdocPrefixExamples(): Div =
		Div(classes = setOf("movie-grouping-examples")).apply {
			div(classes = setOf("movie-grouping-example")) {
				span("With name overlap", classes = setOf("movie-grouping-example-label"))
				span("mdoc: 1_ts11.mdoc", classes = setOf("movie-grouping-example-line"))
				span("SubFramePath: ts11_000.tif", classes = setOf("movie-grouping-example-line"))
				span("looks for: 1_ts11_000.tif", classes = setOf("movie-grouping-example-result"))
			}
			div(classes = setOf("movie-grouping-example")) {
				span("No overlap (uses separator)", classes = setOf("movie-grouping-example-label"))
				span("mdoc: TS_54.mdoc", classes = setOf("movie-grouping-example-line"))
				span("SubFramePath: 00001.tif", classes = setOf("movie-grouping-example-line"))
				span("looks for: TS_54${mdocPrefixSep}00001.tif", classes = setOf("movie-grouping-example-result"))
			}
		}

	private fun mdocBasenameExamples(): Div =
		Div(classes = setOf("movie-grouping-examples")).apply {
			div(classes = setOf("movie-grouping-example")) {
				span("Basename only", classes = setOf("movie-grouping-example-label"))
				span("SubFramePath: ts11_000.tif", classes = setOf("movie-grouping-example-line"))
				span("looks for: ts11_000.tif", classes = setOf("movie-grouping-example-result"))
			}
		}

	private fun tokenChip(token: MoviePatternToken, active: Boolean, parts: MoviePatternParts): Button {
		val label = when (token) {
			MoviePatternToken.TILTSERIES -> "Tilt series"
			MoviePatternToken.SCANORD -> "Order"
			MoviePatternToken.ANGLE -> "Angle"
		}
		val classes = mutableSetOf("btn", "btn-primary", "btn-primary-chip", "movie-grouping-token-chip")
		if (active) {
			classes.add("active")
		}
		return Button(label, classes = classes).apply {
			disabled = !enabled
			title = token.name
			onClick {
				setPattern(rebuildMoviePattern(withPatternToken(parts, token, !active)))
			}
		}
	}

	private fun applyAnnotation(annotation: FilenameAnnotation) {
		annotateSeries.clear()
		annotateSeries.addAll(annotation.seriesIndices)
		annotateScan = annotation.scanOrdIndex
		annotateAngle = annotation.angleIndex
		annotateIgnore.clear()
		annotateIgnore.addAll(annotation.ignoreIndices)
	}

	private fun syncAnnotationForFile(file: String) {
		inferAnnotationFromPattern(pattern, file)?.let { applyAnnotation(it) }
	}

	private fun annotatePanel(): Div =
		section("Annotate a filename") {
			if (movieNames.isEmpty()) {
				span("Add movie paths on the $sourcesName tab to annotate a real filename.", classes = setOf("movie-grouping-hint"))
				add(patternSecondaryControls())
				return@section
			}
			val file = annotateFile ?: movieNames.first()
			annotateFile = file
			if (enabled) {
				div(classes = setOf("movie-grouping-filename-wrap")) {
					val select = BodySelect(
						name = "movie_annotate_file",
						options = movieNames.take(80).map { it to it },
						value = file,
					).apply {
						disabled = !this@MovieGroupingInput.enabled
						input.addCssClass("movie-grouping-filename")
						input.setAttribute("data-width", "100%")
					}
					select.onEvent {
						change = {
							val newFile = select.value
							if (newFile != null && newFile != annotateFile) {
								annotateFile = newFile
								syncAnnotationForFile(newFile)
								renderModeBodyDeferred()
							}
						}
					}
					add(select)
				}
			} else {
				span(file, classes = setOf("movie-grouping-filename"))
			}
			div(classes = setOf("movie-grouping-annotate-legend")) {
				span("Click parts:", classes = setOf("movie-grouping-hint"))
				span("Tilt series", classes = setOf("movie-grouping-legend-swatch", "series"))
				span("Order", classes = setOf("movie-grouping-legend-swatch", "scanord"))
				span("Angle", classes = setOf("movie-grouping-legend-swatch", "angle"))
				span("Ignore (*)", classes = setOf("movie-grouping-legend-swatch", "ignore"))
				span("Keep", classes = setOf("movie-grouping-legend-swatch", "none"))
			}
			val segments = splitFilenameSegments(file)
			div(classes = setOf("movie-grouping-annotate")) {
				segments.forEachIndexed { index, segment ->
					if (segment.isDelimiter) {
						span(segment.text, classes = setOf("movie-grouping-delim"))
					} else {
						val role = when (index) {
							in annotateSeries -> "series"
							annotateScan -> "scanord"
							annotateAngle -> "angle"
							in annotateIgnore -> "ignore"
							else -> "none"
						}
						val chip = span(segment.text, classes = setOf("movie-grouping-seg", role))
						if (enabled) {
							chip.onClick {
								when (role) {
									"none" -> annotateSeries.add(index)
									"series" -> {
										annotateSeries.remove(index)
										if (annotateScan == index) {
											annotateScan = null
										}
										annotateScan = index
										if (annotateAngle == index) {
											annotateAngle = null
										}
										annotateIgnore.remove(index)
									}
									"scanord" -> {
										if (annotateScan == index) {
											annotateScan = null
										}
										if (annotateAngle == index) {
											annotateAngle = null
										}
										annotateAngle = index
										annotateIgnore.remove(index)
									}
									"angle" -> {
										if (annotateAngle == index) {
											annotateAngle = null
										}
										annotateIgnore.add(index)
									}
									else -> annotateIgnore.remove(index)
								}
								setPattern(
									moviePatternFromLabeledSegments(
										file,
										annotateSeries,
										annotateScan,
										annotateAngle,
										annotateIgnore
									),
									fromUser = true
								)
							}
						}
						add(chip)
					}
				}
			}
			add(patternSecondaryControls())
		}

	private fun patternPreviewPanel(): Div {
		val preview = previewMoviePattern(movieNames, pattern, filesTruncated, currentTiltScheme())
		lastSeriesCount = preview.groups.size.takeIf { preview.matches.isNotEmpty() }
		return section("Preview") {
			add(assembledPreview(preview))
		}
	}

	private fun assembledPreview(preview: MoviePatternPreview): Div =
		Div(classes = setOf("movie-grouping-preview-wrap")).apply {
			if (preview.groups.isEmpty()) {
				span(if (movieNames.isEmpty()) "No files to preview." else "No matching tilt series.", classes = setOf("movie-grouping-hint"))
				return@apply
			}
			val shown = completeMoviePatternGroups(preview, PATTERN_PREVIEW_SERIES_LIMIT)
			if (shown.isEmpty()) {
				span(
					"No complete tilt series yet (need order and angle on every tilt). Fill Order / angles or adjust the pattern.",
					classes = setOf("movie-grouping-hint")
				)
			} else {
				if (preview.groups.size > shown.size) {
					span(
						"Showing ${shown.size} of ${preview.groups.size} tilt series.",
						classes = setOf("movie-grouping-hint")
					)
				}
				val seriesTabs = Div(classes = setOf("movie-grouping-assembled-tabs")).apply {
					val panel = tabPanel(classes = setOf("tabs", "tabs-nested")) {
						shown.forEach { group ->
							val title = buildString {
								append(group.series.ifEmpty { "(unnamed)" })
								append(" (")
								append(group.tilts.size)
								append(")")
							}
							addTab(title, seriesTiltTable(group))
						}
					}
					val index = assembledSeriesTabIndex.coerceIn(0, shown.lastIndex)
					panel.activeIndex = index
					assembledSeriesTabIndex = index
					panel.onEvent {
						tabChange = {
							assembledSeriesTabIndex = panel.activeIndex
						}
					}
				}
				add(seriesTabs)
			}
			preview.warnings.take(4).forEach { warning ->
				div(warning, classes = setOf("movie-grouping-warning"))
			}
			if (preview.unmatched.isNotEmpty()) {
				div("Unmatched: ${preview.unmatched.take(8).joinToString()}", classes = setOf("movie-grouping-warning"))
			}
		}

	private fun seriesTiltTable(group: MoviePatternGroup): Div =
		Div(classes = setOf("movie-grouping-series-panel")).apply {
			div(classes = setOf("movie-grouping-series")) {
				span("${group.tilts.size} tilts", classes = setOf("movie-grouping-hint"))
				val angles = group.tilts.mapNotNull { it.angle }
				val angleMin = angles.minOrNull()
				val angleMax = angles.maxOrNull()
				if (angleMin != null && angleMax != null) {
					span("  ${angleMin}° to ${angleMax}°", classes = setOf("movie-grouping-hint"))
				}
			}
			table(classes = setOf("movie-grouping-tilts")) {
				tr {
					th("File")
					th("Order")
					th("Angle")
				}
				group.tilts.forEach { tilt ->
					tr {
						td(tilt.filename)
						td(tilt.scanOrd?.toString() ?: "—")
						td(tilt.angle?.toString() ?: "—")
					}
				}
			}
		}

	private fun mdocPreviewPanel(): Div {
		val preview = mdocPreview
		lastSeriesCount = when {
			preview == null -> null
			preview.layout == "one-per-series" -> preview.mdocCount
			else -> preview.series.size
		}
		return section("Preview") {
			val parseNotes = preview?.warnings.orEmpty().filter { it.startsWith("Preview parsed ") }
			Div(classes = setOf("movie-grouping-preview-wrap")).apply {
				when {
					mdocPreviewLoading ->
						span("Reading mdoc files…", classes = setOf("movie-grouping-hint"))
					mdocPreviewError != null -> {
						div(mdocPreviewError!!, classes = setOf("movie-grouping-warning"))
						if (enabled) {
							button("Retry", classes = setOf("movie-grouping-mini")).onClick {
								scheduleMdocPreview()
							}
						}
					}
					preview == null ->
						span("No mdoc preview yet.", classes = setOf("movie-grouping-hint"))
					preview.series.isEmpty() ->
						span("No tilt series found in mdoc files.", classes = setOf("movie-grouping-hint"))
					else -> {
						val shownSeries = preview.series
							.sortedByDescending { it.tilts.size }
							.take(MDOC_PREVIEW_SERIES_LIMIT)
						val otherWarnings = preview.warnings.filterNot { it.startsWith("Preview parsed ") }
						otherWarnings.take(8).forEach { warning ->
							div(warning, classes = setOf("movie-grouping-warning"))
						}
						if (preview.series.size > shownSeries.size) {
							span(
								"Showing ${shownSeries.size} of ${preview.series.size} tilt series.",
								classes = setOf("movie-grouping-hint")
							)
						}
						add(Div(classes = setOf("movie-grouping-assembled-tabs")).apply {
							val panel = tabPanel(classes = setOf("tabs", "tabs-nested")) {
								shownSeries.forEach { series ->
									val title = buildString {
										append(series.series.ifEmpty { "(unnamed)" })
										append(" (")
										append(series.tilts.size)
										append(")")
									}
									addTab(title, mdocSeriesTiltTable(series))
								}
							}
							val index = mdocSeriesTabIndex.coerceIn(0, shownSeries.lastIndex)
							panel.activeIndex = index
							mdocSeriesTabIndex = index
							panel.onEvent {
								tabChange = {
									mdocSeriesTabIndex = panel.activeIndex
								}
							}
						})
					}
				}
			}.also { add(it) }
			parseNotes.forEach { note ->
				div(note, classes = setOf("movie-grouping-hint", "movie-grouping-preview-footer"))
			}
		}
	}

	private fun mdocSeriesTiltTable(series: MdocSeriesPreview): Div =
		Div(classes = setOf("movie-grouping-series-panel")).apply {
			div(classes = setOf("movie-grouping-series")) {
				span("${series.tilts.size} tilts", classes = setOf("movie-grouping-hint"))
				if (series.angleMin != null && series.angleMax != null) {
					span("  ${series.angleMin}° to ${series.angleMax}°", classes = setOf("movie-grouping-hint"))
				}
				if (series.moviesMissing > 0) {
					span("  ${series.moviesMissing} movies missing", classes = setOf("movie-grouping-warning"))
				}
			}
			table(classes = setOf("movie-grouping-tilts")) {
				tr {
					th("File")
					th("Order")
					th("Angle")
				}
				series.tilts.forEach { tilt ->
					val lookupName = mdocTiltDisplayName(
						tilt.filename,
						series.series,
						mdocPrefix,
						mdocPrefixSep
					)
					tr {
						td(if (lookupName == tilt.filename) tilt.filename else "$lookupName  (${tilt.filename})")
						td(tilt.order?.toString() ?: "—")
						td(tilt.angle?.toString() ?: "—")
					}
				}
			}
		}

	private fun section(title: String, build: Div.() -> Unit): Div =
		Div(classes = setOf("movie-grouping-section")).apply {
			span(title, classes = setOf("movie-grouping-section-label"))
			build()
		}
}


data class MdocPreviewState(
	val hasMdocPaths: Boolean,
	val loading: Boolean,
	val error: String?,
	val preview: MdocPreview?,
)
