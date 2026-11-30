package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.MoviePreviewPath
import edu.duke.bartesaghi.micromon.services.Services
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch


/**
 * Reads microscope parameters (and, for tomography, tilts per series) from the mdoc files of a
 * session and offers to apply them to the session settings, one field at a time, like the
 * Microscope-tab banner of the tomography raw data import block. The single-particle import
 * block uses it as well, since it has no Grouping tab to read the mdocs.
 *
 * mdocs come from `data.path_mdoc` when set, otherwise from `*.mdoc` next to `data.path`.
 * Nothing is changed until the user clicks Apply (and confirms when it would replace a value).
 */
class SessionMdocScope(
	private val pypArgs: Args,
	enabled: Boolean,
	private val tomography: Boolean,
) {

	val banner = MdocScopeBanner(
		enabled = enabled,
		showTiltAxis = tomography && pypArgs.scopeTiltAxis != null,
		showNumTilts = tomography && pypArgs.streamNumTilts != null,
		showWarnings = true,
	)

	/** pyp only reads stream.num_tilts when tilt information comes from filenames, not mdocs. */
	private fun numTiltsUsed(values: ArgValues): Boolean =
		tomography && pypArgs.streamNumTilts != null && (values.movieSource ?: "pattern") == "pattern"

	/** Put this in the ArgsForm's `groupTabExtras` to show the banner atop the Microscope tab. */
	val scopeTabExtra = ArgsForm.GroupTabExtra(
		"scope",
		ArgsForm.GroupTabExtra.Position.Before,
		classes = setOf("mdoc-scope-banner-host")
	) {
		add(banner)
	}

	private var argsForm: ArgsForm? = null
	private var sourcesKey: SourcesKey? = null
	private var preview: MdocPreview? = null
	private var loading = false
	private var error: String? = null
	private var requestId = 0
	private var job: Job? = null

	private data class SourcesKey(
		val moviePaths: List<MoviePreviewPath>,
		val mdocPaths: List<String>,
	) {
		val isEmpty: Boolean get() = moviePaths.isEmpty() && mdocPaths.isEmpty()
	}

	/** Call after the form is built and initialized with the session's saved args. */
	fun attach(argsForm: ArgsForm) {
		this.argsForm = argsForm

		val prev = argsForm.onValuesChange
		argsForm.onValuesChange = {
			prev?.invoke()
			onFormValuesChanged()
		}

		banner.onApplyScope = { apply -> apply(apply) }
		banner.onRefresh = { reload(force = true) }

		onFormValuesChanged()
	}

	private fun currentValues(): ArgValues? =
		argsForm?.value?.toArgValues(pypArgs)

	private fun onFormValuesChanged() {
		val values = currentValues() ?: return
		banner.showNumTilts = numTiltsUsed(values)
		banner.setCurrentValues(
			pixel = values.scopePixel?.v,
			voltage = values.scopeVoltage,
			tiltAxis = values.scopeTiltAxis,
			dose = values.scopeDoseRate,
			numTilts = values.streamNumTilts?.toInt(),
		)
		reload(force = false)
	}

	private fun sourcesKey(values: ArgValues): SourcesKey =
		SourcesKey(
			moviePaths = parseDataPathCommaSeparated(values.dataPath)
				.map { stored ->
					val (path, recursive) = parseDisplayDataPath(stored)
					MoviePreviewPath(path, recursive)
				},
			mdocPaths = parseDataPathCommaSeparated(values.dataPathMdoc),
		)

	private fun reload(force: Boolean) {
		val values = currentValues() ?: return
		val key = sourcesKey(values)
		if (!force && key == sourcesKey) {
			return
		}
		sourcesKey = key

		job?.cancel()
		val id = ++requestId
		if (key.isEmpty) {
			preview = null
			loading = false
			error = null
			publish(hasSources = false)
			return
		}

		loading = true
		error = null
		publish(hasSources = true)
		job = AppScope.launch {
			// debounce typing in the path fields
			delay(if (force) 0 else 400)
			try {
				val result = Services.forms.previewMdocSession(key.moviePaths, key.mdocPaths, values.scopeTiltAxis)
				if (id == requestId) {
					preview = result
					error = null
				}
			} catch (t: Throwable) {
				if (id == requestId) {
					preview = null
					error = t.message?.takeIf { it.isNotBlank() } ?: "Could not read mdoc files."
				}
			} finally {
				if (id == requestId) {
					loading = false
					publish(hasSources = true)
				}
			}
		}
	}

	private fun publish(hasSources: Boolean) {
		banner.setPreviewState(
			hasMdocPaths = hasSources,
			loading = loading,
			error = error,
			preview = preview,
		)
	}

	private fun apply(apply: MdocScopeApply) {
		val form = argsForm ?: return
		form.updateExternalArgValues { values ->
			apply.pixel?.let { values[pypArgs.scopePixel] = it }
			apply.voltage?.let { values[pypArgs.scopeVoltage] = it }
			apply.tiltAxis?.let { axis -> pypArgs.scopeTiltAxis?.let { values[it] = axis } }
			apply.dose?.let { values[pypArgs.scopeDoseRate] = it }
			apply.numTilts?.let { n -> pypArgs.streamNumTilts?.let { values[it] = n.toLong() } }
		}
		form.refreshControlValues()
		banner.applyScopeFields(apply)
	}
}
