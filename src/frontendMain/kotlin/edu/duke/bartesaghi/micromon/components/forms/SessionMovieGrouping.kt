package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.pyp.*
import io.kvision.html.Div


/**
 * The raw-data import block's Grouping tab, adapted for tomography session settings.
 *
 * Movie and mdoc locations come from the Data tab (`data.path`, `data.path_mdoc`) instead of
 * a Sources tab. The grouping args (`movie.no_frames`, `movie.source`, `movie.pattern`, and the
 * mdoc-name prefix options) are edited here and hidden from the Movie tab. Session-specific
 * differences from the import block:
 *  - no tilt-scheme editor: sessions use `stream.tilt_angles` / `stream.tilt_order` instead,
 *  - no silent pixel-size / voltage fill: [SessionMdocScope] offers those for approval.
 */
class SessionMovieGrouping(
	private val pypArgs: Args,
	private val enabled: Boolean,
) {

	private val container = Div(classes = setOf("session-movie-grouping"))

	/** Shown right after the Data tab. */
	val tab = ArgsForm.ExtraTab(
		"Grouping",
		ArgsForm.ExtraTab.Position.Before,
		classes = setOf("movie-grouping-tab"),
		afterGroupId = "data",
	) {
		add(container)
	}

	/** Pass to the ArgsForm so these args are only edited on the Grouping tab. */
	val excludeArgFullIds: Set<String> = buildSet {
		pypArgs.movieNoFrames?.let { add(it.fullId) }
		pypArgs.movieSource?.let { add(it.fullId) }
		pypArgs.moviePattern?.let { add(it.fullId) }
		MicromonArgs.movieGroupingArgs.forEach { add(it.fullId) }
	}

	/**
	 * Grouping args that other tabs are conditioned on: Frame alignment rows on
	 * `movie.no_frames`, and `stream.num_tilts` on `movie.source`.
	 */
	val externalConditionArgFullIds: Set<String> = buildSet {
		pypArgs.movieNoFrames?.let { add(it.fullId) }
		pypArgs.movieSource?.let { add(it.fullId) }
	}

	private var argsForm: ArgsForm? = null
	private var input: MovieGroupingInput? = null
	private var sourcesKey: List<DataPathEntry>? = null
	private var syncing = false

	/** Grouping values as they are stored in the form; compared with defaults filled in. */
	private data class GroupingValues(
		val noFrames: Boolean,
		val source: String,
		val pattern: String,
		val mdocPrefix: Boolean,
		val mdocPrefixSep: String,
	)

	private val defaultPattern: String =
		pypArgs.moviePattern?.default?.value as? String ?: DEFAULT_MOVIE_PATTERN

	private fun ArgValues.grouping() = GroupingValues(
		noFrames = movieNoFrames ?: false,
		source = movieSource ?: "pattern",
		pattern = moviePattern?.takeIf { it.isNotBlank() } ?: defaultPattern,
		mdocPrefix = movieMdocPrefix,
		mdocPrefixSep = movieMdocPrefixSep,
	)

	private fun MovieGroupingInput.grouping() = GroupingValues(
		noFrames = noFrames,
		// what applyToArgValues writes: filename mode when there are no mdoc paths
		source = if (hasMdocPaths()) source else "pattern",
		pattern = pattern.takeIf { it.isNotBlank() } ?: defaultPattern,
		mdocPrefix = mdocPrefix,
		mdocPrefixSep = mdocPrefixSep.ifBlank { "_" },
	)

	/** Call after the form is built and initialized with the session's saved args. */
	fun attach(argsForm: ArgsForm) {
		this.argsForm = argsForm
		val prev = argsForm.onValuesChange
		argsForm.onValuesChange = {
			prev?.invoke()
			onFormValuesChanged()
		}
		onFormValuesChanged()
	}

	private fun currentValues(): ArgValues? =
		argsForm?.value?.toArgValues(pypArgs)

	private fun onFormValuesChanged() {
		if (syncing) {
			return
		}
		val values = currentValues() ?: return

		// (Re)build when first attached, or when the form changed the grouping args itself (e.g. Reset).
		val current = input
		if (current == null || current.grouping() != values.grouping()) {
			rebuild(values)
		} else {
			current.setScopeValues(
				values.scopePixel?.v,
				values.scopeVoltage,
				values.scopeTiltAxis,
				values.scopeDoseRate,
			)
		}

		val key = dataPathEntries(values)
		if (key != sourcesKey) {
			sourcesKey = key
			input?.refreshFromSources()
			// adding / removing mdoc paths can switch the effective movie source
			syncFormFromInput()
		}
	}

	private fun rebuild(values: ArgValues) {
		val grouping = values.grouping()
		val next = MovieGroupingInput(
			initialNoFrames = grouping.noFrames,
			initialSource = grouping.source,
			initialPattern = grouping.pattern,
			initialScopePixel = values.scopePixel?.v,
			initialScopeVoltage = values.scopeVoltage,
			initialScopeTiltAxis = values.scopeTiltAxis,
			initialScopeDose = values.scopeDoseRate,
			initialMdocPrefix = grouping.mdocPrefix,
			initialMdocPrefixSep = grouping.mdocPrefixSep,
			sourcesName = "Data",
			showTiltScheme = false,
			autoFillScope = false,
		).apply {
			this.enabled = this@SessionMovieGrouping.enabled
			dataPathsProvider = { currentValues()?.let { dataPathEntries(it) } ?: emptyList() }
			onChange = { syncFormFromInput() }
		}
		container.removeAll()
		container.add(next)
		input = next
		// force a refresh of the file lists for the new input
		sourcesKey = null
	}

	/** Write the grouping args into the form, only when they differ (so loading doesn't mark it modified). */
	private fun syncFormFromInput() {
		val form = argsForm ?: return
		val input = input ?: return
		val values = currentValues() ?: return
		if (values.grouping() == input.grouping()) {
			return
		}
		syncing = true
		try {
			// the tilt scheme stays blank (editor hidden), so this clears it
			form.updateExternalArgValues { argValues ->
				input.applyToArgValues(argValues, pypArgs)
			}
		} finally {
			syncing = false
		}
	}

	/** Movie globs from `data.path`, paired by index with mdoc globs from `data.path_mdoc`. */
	private fun dataPathEntries(values: ArgValues): List<DataPathEntry> {
		val movies = parseDataPathCommaSeparated(values.dataPath)
		val mdocs = parseDataPathCommaSeparated(values.dataPathMdoc)
		return (0 until maxOf(movies.size, mdocs.size)).map { i ->
			val (path, recursive) = movies.getOrNull(i)
				?.let { parseDisplayDataPath(it) }
				?: ("" to false)
			DataPathEntry(
				path = path,
				mdoc = mdocs.getOrNull(i),
				recursive = recursive,
			)
		}
	}
}
