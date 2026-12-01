package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.onClick
import edu.duke.bartesaghi.micromon.pyp.ArgValues
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.pyp.applyRecursiveDataPath
import edu.duke.bartesaghi.micromon.pyp.dataPath
import edu.duke.bartesaghi.micromon.pyp.dataPathMdoc
import edu.duke.bartesaghi.micromon.pyp.gainReference
import edu.duke.bartesaghi.micromon.pyp.parseCommaSeparatedAligned
import edu.duke.bartesaghi.micromon.pyp.parseDataPathCommaSeparated
import edu.duke.bartesaghi.micromon.pyp.parseDisplayDataPath
import edu.duke.bartesaghi.micromon.pyp.toDataGainCommaSeparated
import edu.duke.bartesaghi.micromon.pyp.toDataPathCommaSeparated
import edu.duke.bartesaghi.micromon.services.Services
import edu.duke.bartesaghi.micromon.components.ToggleSwitch
import io.kvision.core.onEvent
import io.kvision.html.*
import io.kvision.panel.SimplePanel


data class DataPathEntry(
	val path: String,
	val gain: String? = null,
	val mdoc: String? = null,
	val recursive: Boolean = false
)


class DataPathsInput(
	initial: List<DataPathEntry> = emptyList(),
	private val fileTypeLabel: String = "movies",
	private val showMdoc: Boolean = false,
	private val gainRequired: Boolean = false,
	private val mdocRequired: Boolean = false,
) : SimplePanel(setOf("data-paths-input")) {

	private val pathsIcon = ArgIcon(ArgIcon.State.Required)
	private val selectedElem = div(classes = setOf("data-paths-selected"))
	private val selectedSummaryElem = span(classes = setOf("data-paths-selected-summary"))
	private val addPathButton = button("Add path", classes = setOf("data-paths-add"))
	private val validationElem = span(classes = setOf("validation-message"))

	private val addPathHintText = buildString {
		append("Enter filesystem paths or glob patterns for $fileTypeLabel. ")
		append("Enable recursive search to find matching files in subdirectories. ")
		append("Add gain references")
		if (showMdoc) {
			append(" and mdoc locations")
		}
		append(" after paths are added.")
	}

	var onChange: (() -> Unit)? = null

	var value: List<DataPathEntry> = initial
		set(v) {
			field = v
			onChange?.invoke()
		}

	private val pathCountMessages = HashMap<String,String>()
	private val pathMatchedCounts = HashMap<String,Int>()
	private val pathCountPending = HashSet<String>()

	var enabled: Boolean = true
		set(v) {
			field = v
			addPathButton.disabled = !v
			renderSelected()
		}

	val isValid: Boolean
		get() = value.isNotEmpty()

	init {
		div(classes = setOf("data-paths-layout")) {
			div(classes = setOf("data-paths-icon-col")) {
				add(pathsIcon)
			}
			div(classes = setOf("data-paths-content")) {
				div(classes = setOf("data-paths-section")) {
					span("Selected paths", classes = setOf("data-paths-section-label"))
					add(selectedSummaryElem)
					add(selectedElem)
				}
				div(classes = setOf("data-paths-section")) {
					div(classes = setOf("data-paths-add-row")) {
						add(addPathButton)
						span(addPathHintText, classes = setOf("data-paths-hint"))
					}
				}
				add(validationElem)
			}
		}

		addPathButton.onClick {
			browseForPath()
		}

		renderSelected()
		refreshPathCounts()
		refreshIcons()
	}

	private fun refreshIcons() {
		refreshArgIcon(pathsIcon, value.isNotEmpty())
	}

	private fun browseForPath() {
		if (!enabled) {
			return
		}
		val task = FileBrowser.PickFileGlob(value.lastOrNull()?.path)
		// with no path yet, start where a data path was last chosen (F8)
		FileBrowser(task, memoryKey = "data_path").launch {
			addEntry(task.glob?.trim() ?: "")
		}
	}

	private fun addEntry(path: String) {
		if (!enabled || path.isEmpty()) {
			return
		}
		if (value.any { it.path == path }) {
			return
		}
		value = value + DataPathEntry(path)
		schedulePathCount(DataPathEntry(path))
		renderSelected()
	}

	private fun removeEntry(path: String) {
		if (!enabled) {
			return
		}
		value = value.filter { it.path != path }
		pathCountPending.remove(path)
		pathCountMessages.remove(path)
		pathMatchedCounts.remove(path)
		renderSelected()
	}

	private fun editEntry(oldPath: String) {
		if (!enabled) {
			return
		}
		val existing = value.firstOrNull { it.path == oldPath }
			?: return
		val task = FileBrowser.PickFileGlob(existing.path)
		FileBrowser(task).launch {
			val newPath = task.glob?.trim() ?: ""
			if (newPath.isEmpty() || newPath == oldPath) {
				return@launch
			}
			// don't allow collapsing two entries into a duplicate path
			if (value.any { it.path == newPath }) {
				return@launch
			}
			value = value.map { entry ->
				if (entry.path == oldPath) {
					entry.copy(path = newPath)
				} else {
					entry
				}
			}
			pathCountPending.remove(oldPath)
			pathCountMessages.remove(oldPath)
			pathMatchedCounts.remove(oldPath)
			renderSelected()
			value.firstOrNull { it.path == newPath }?.let { schedulePathCount(it) }
		}
	}

	private fun updateRecursive(path: String, recursive: Boolean) {
		if (!enabled) {
			return
		}
		value = value.map { entry ->
			if (entry.path == path) {
				entry.copy(recursive = recursive)
			} else {
				entry
			}
		}
		pathCountPending.remove(path)
		pathCountMessages.remove(path)
		pathMatchedCounts.remove(path)
		value.firstOrNull { it.path == path }?.let { schedulePathCount(it) }
	}

	private fun updateGain(path: String, gain: String?) {
		if (!enabled) {
			return
		}
		value = value.map { entry ->
			if (entry.path == path) {
				entry.copy(gain = gain?.trim()?.takeIf { it.isNotEmpty() })
			} else {
				entry
			}
		}
		renderSelected()
	}

	private fun updateMdoc(path: String, mdoc: String?) {
		if (!enabled) {
			return
		}
		value = value.map { entry ->
			if (entry.path == path) {
				entry.copy(mdoc = mdoc?.trim()?.takeIf { it.isNotEmpty() })
			} else {
				entry
			}
		}
		renderSelected()
	}

	private fun updateSelectedSummary() {
		val withGain = value.count { !it.gain.isNullOrEmpty() }
		val withMdoc = value.count { !it.mdoc.isNullOrEmpty() }
		val totalMatched = value.sumOf { pathMatchedCounts[it.path] ?: 0 }
		val hasAnyCount = value.any { it.path in pathMatchedCounts }
		val hasPendingCount = value.any { it.path in pathCountPending }
		selectedSummaryElem.content = buildString {
			append("${value.size} path(s) (minimum 1)")
			if (withGain > 0) {
				append(" · $withGain with gain reference")
			}
			if (withMdoc > 0) {
				append(" · $withMdoc with mdoc location")
			}
			if (hasAnyCount) {
				append(" · Total matches: $totalMatched")
				if (hasPendingCount) {
					append(" (updating...)")
				}
			}
		}
	}

	private fun renderSelected() {
		selectedElem.removeAll()
		updateSelectedSummary()

		if (value.isEmpty()) {
			selectedElem.span("None selected yet.", classes = setOf("data-paths-empty"))
		} else {
			for (entry in value) {
				selectedElem.div(classes = setOf("data-paths-selected-row")) {
					div(classes = setOf("data-paths-selected-main")) {
						span("Data path", classes = setOf("data-paths-field-label"))
						div(classes = setOf("data-paths-path-details")) {
							span(entry.path, classes = setOf("data-paths-path-label"))
							when {
								pathCountPending.contains(entry.path) ->
									span("Counting matching files...", classes = setOf("data-paths-path-counts"))
								pathCountMessages[entry.path] != null ->
									span(pathCountMessages[entry.path], classes = setOf("data-paths-path-counts"))
							}
						}
						if (enabled) {
							button("", icon = "fas fa-pen", classes = setOf("data-paths-edit")).apply {
								title = "Edit path"
								onClick { editEntry(entry.path) }
							}
							button("", icon = "fas fa-trash", classes = setOf("data-paths-remove")).apply {
								title = "Remove"
								onClick { removeEntry(entry.path) }
							}
						}
					}
					div(classes = setOf("data-paths-recursive-row")) {
						val recursiveToggle = ToggleSwitch(
							value = entry.recursive,
							title = "Search subdirectories recursively",
							classes = setOf("data-paths-recursive-toggle"),
						).apply {
							this.enabled = this@DataPathsInput.enabled
							onChange = { updateRecursive(entry.path, it) }
						}
						add(recursiveToggle)
						span("Search subdirectories recursively", classes = setOf("data-paths-recursive-label"))
					}
					div(classes = setOf("data-paths-gain-row")) {
						span("Gain reference", classes = setOf("data-paths-field-label"))
						val gainPicker = FilesystemPicker.Single(
							target = FilesystemPicker.Target.Files
						).apply {
							value = entry.gain
							disabled = !enabled
							// start in this data path's folder, not at the root list (F8)
							memoryKey = "gain_reference"
							startFolders = { listOfNotNull(FileBrowser.folderOf(entry.path)) }
						}
						add(gainPicker)
						if (enabled) {
							gainPicker.onEvent {
								change = {
									updateGain(entry.path, gainPicker.value)
								}
							}
						}
					}
					if (showMdoc) {
						div(classes = setOf("data-paths-mdoc-row")) {
							span("Location of mdoc files", classes = setOf("data-paths-field-label"))
							val mdocPicker = FilesystemPicker.Single(
								target = FilesystemPicker.Target.FilesGlob
							).apply {
								value = entry.mdoc
								disabled = !enabled
								memoryKey = "data_path_mdoc"
								startFolders = { listOfNotNull(FileBrowser.folderOf(entry.path)) }
							}
							add(mdocPicker)
							if (enabled) {
								mdocPicker.onEvent {
									change = {
										updateMdoc(entry.path, mdocPicker.value)
									}
								}
							}
						}
					}
				}
			}
		}

		updateValidation()
		refreshIcons()
	}

	private fun refreshPathCounts() {
		for (entry in value) {
			schedulePathCount(entry)
		}
	}

	private fun schedulePathCount(entry: DataPathEntry) {
		val path = entry.path
		if (path.isBlank() || pathCountPending.contains(path) || pathCountMessages.containsKey(path)) {
			return
		}

		pathCountPending.add(path)
		renderSelected()

		AppScope.launch {
			val recursive = entry.recursive
			val count = try {
				Services.forms.globPickerCount(path, recursive).matched
			} catch (t: Throwable) {
				null
			}
			if (value.firstOrNull { it.path == path }?.recursive != recursive) {
				pathCountPending.remove(path)
				return@launch
			}
			val message = when (count) {
				null -> "Could not count matching files"
				1 -> {
					if (recursive) {
						"1 matching file (recursive)"
					} else {
						"1 matching file"
					}
				}
				else -> {
					if (recursive) {
						"$count matching files (recursive)"
					} else {
						"$count matching files"
					}
				}
			}
			if (count != null) {
				pathMatchedCounts[path] = count
			} else {
				pathMatchedCounts.remove(path)
			}

			pathCountPending.remove(path)
			pathCountMessages[path] = message
			renderSelected()
		}
	}

	private fun updateValidation() {
		validationElem.content = if (value.isEmpty()) {
			"Add at least one path or wildcard pattern."
		} else {
			null
		}
	}

	companion object {

		fun fromDataPathAndGain(
			dataPath: String?,
			dataGain: String?,
			dataPathMdoc: String? = null,
			fileTypeLabel: String = "movies",
			showMdoc: Boolean = false,
			gainRequired: Boolean = false,
			mdocRequired: Boolean = false,
		): DataPathsInput {
			val paths = parseDataPathCommaSeparated(dataPath)
			val gains = parseCommaSeparatedAligned(dataGain)
			val mdocs = parseCommaSeparatedAligned(dataPathMdoc)
			val entries = paths.mapIndexed { index, storedPath ->
				val (displayPath, recursive) = parseDisplayDataPath(storedPath)
				DataPathEntry(
					path = displayPath,
					gain = gains.getOrNull(index)?.takeIf { it.isNotEmpty() },
					mdoc = mdocs.getOrNull(index)?.takeIf { it.isNotEmpty() },
					recursive = recursive
				)
			}
			return DataPathsInput(entries, fileTypeLabel, showMdoc, gainRequired, mdocRequired)
		}
	}

}

fun List<DataPathEntry>.toDataPathCommaSeparated(): String =
	map { entry ->
		if (entry.recursive) {
			applyRecursiveDataPath(entry.path)
		} else {
			entry.path
		}
	}.toDataPathCommaSeparated()

fun List<DataPathEntry>.toDataGainCommaSeparatedOrNull(): String? {
	val gains = map { it.gain }
	return if (gains.any { !it.isNullOrEmpty() }) {
		gains.toDataGainCommaSeparated()
	} else {
		null
	}
}

fun List<DataPathEntry>.toDataPathMdocCommaSeparatedOrNull(): String? {
	val mdocs = map { it.mdoc }
	return if (mdocs.any { !it.isNullOrEmpty() }) {
		mdocs.toDataGainCommaSeparated()
	} else {
		null
	}
}

fun List<DataPathEntry>.applyToArgValues(argValues: ArgValues, pypArgs: Args) {
	argValues[pypArgs.dataPath] = toDataPathCommaSeparated()
	pypArgs.gainReference?.let { argValues[it] = toDataGainCommaSeparatedOrNull() }
	pypArgs.dataPathMdoc?.let { argValues[it] = toDataPathMdocCommaSeparatedOrNull() }
}
