package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.batch
import edu.duke.bartesaghi.micromon.iconStyled
import edu.duke.bartesaghi.micromon.onClick
import io.kvision.core.onEvent
import io.kvision.form.text.TextInput
import io.kvision.html.Button
import io.kvision.html.Div
import io.kvision.html.Span
import io.kvision.html.span
import kotlinx.browser.window


/**
 * Chooses which tilt series or micrograph of a bundled array element to show.
 *
 * One element runs several files in sequence. While it is still running, the first entry is the
 * combined live log; each name opens that series' own file, including one that has already finished.
 * Once the element has ended there is no live log, and the menu is only the files.
 *
 * A short bundle lists every file. A long one, such as a bundle of a thousand micrographs, asks for
 * part of a name and draws only the matches. Building a button per file is what made that menu slow.
 */
class LogSeriesPicker(
	names: List<String>,
	selected: String?,
	includeLive: Boolean,
) : Span(classes = setOf("array-id-picker", "array-series-picker")) {

	/** Fired when the user picks a different entry, never when [show] updates the selection. Null is the live bundle. */
	var onChange: ((String?) -> Unit)? = null

	/** Fired when the menu opens, so the series files can be read before a name is chosen. */
	var onOpen: (() -> Unit)? = null

	/** The series whose file is on screen, or null for the combined live log. */
	var seriesName: String? = selected
		private set

	private var names: List<String> = names
	private var includeLive: Boolean = includeLive
	private var liveItem: Button? = null

	private val valueLabel = Span(classes = setOf("array-id-dropdown-value"))
	private val menu = Div(classes = setOf("array-id-dropdown-menu"))
	private val dropdown = Div(classes = setOf("array-id-dropdown"))
	private val items = ArrayList<Button>()

	/** Set when the bundle is too long to list, and the menu filters instead. */
	private var filterInput: TextInput? = null
	private var resultsElem: Div? = null

	init {
		title = "Tilt series or micrograph in this bundle"
		val toggle = Div(classes = setOf("array-id-dropdown-toggle"))
		toggle.add(valueLabel)
		toggle.iconStyled("fas fa-caret-down", classes = setOf("array-id-dropdown-caret"))
		toggle.onClick {
			if (dropdown.hasCssClass("open")) {
				closeMenu()
			} else {
				openMenu()
			}
		}
		dropdown.add(toggle)
		dropdown.add(menu)
		menu.visible = false
		add(dropdown)
		rebuildMenu()
	}

	/** Points the menu at [names], selecting [selected], without firing [onChange]. */
	fun show(names: List<String>, selected: String?, includeLive: Boolean) {
		val sameList = names == this.names && includeLive == this.includeLive
		seriesName = selected
		this.includeLive = includeLive
		if (sameList) {
			syncUi()
			return
		}
		this.names = names
		rebuildMenu()
	}

	private fun rebuildMenu() {
		menu.removeAll()
		items.clear()
		liveItem = null
		filterInput = null
		resultsElem = null
		if (includeLive) {
			val live = Button("Live bundle", classes = setOf("array-id-dropdown-item")).apply {
				title = "Show this bundle's combined log as it runs"
				onClick { this@LogSeriesPicker.choose(null) }
			}
			liveItem = live
			menu.add(live)
		}
		if (names.isEmpty()) {
			menu.removeCssClass("array-series-filter")
			menu.add(Div("No files with errors", classes = setOf("array-series-filter-hint")))
		} else if (names.size <= plainMenuMax) {
			menu.removeCssClass("array-series-filter")
			for (name in names) {
				menu.add(nameButton(name))
			}
		} else {
			menu.addCssClass("array-series-filter")
			val input = TextInput(classes = setOf("array-series-filter-input")).apply {
				placeholder = "Filter ${names.size} files"
				onEvent {
					input = {
						this@LogSeriesPicker.renderFiltered()
					}
					keydown = { event ->
						when (event.key) {
							"Enter" -> this@LogSeriesPicker.pickFirstMatch()
							"Escape" -> this@LogSeriesPicker.closeMenu()
							else -> Unit
						}
					}
				}
			}
			val results = Div(classes = setOf("array-series-filter-results"))
			filterInput = input
			resultsElem = results
			menu.add(input)
			menu.add(results)
		}
		syncUi()
	}

	private fun nameButton(name: String): Button =
		Button(name, classes = setOf("array-id-dropdown-item")).apply {
			title = name
			onClick {
				this@LogSeriesPicker.choose(name)
			}
		}.also {
			items.add(it)
		}

	private fun renderFiltered() {
		val results = resultsElem ?: return
		// One paint for the whole list. Each add on its own rebuilds the page, and a live bundle's
		// log is already on that page, so a keystroke was doing that once per match.
		val query = filterInput?.value?.trim().orEmpty()
		val matches = ArrayList<String>(filterResultsMax + 1)
		if (query.isNotEmpty()) {
			for (name in names) {
				if (name.contains(query, ignoreCase = true)) {
					matches.add(name)
					if (matches.size > filterResultsMax) {
						break
					}
				}
			}
		}
		results.batch {
			results.removeAll()
			if (query.isEmpty()) {
				results.add(Div(
					"${names.size} files. Type part of a name.",
					classes = setOf("array-series-filter-hint"),
				))
			} else if (matches.isEmpty()) {
				results.add(Div("Nothing matches.", classes = setOf("array-series-filter-hint")))
			} else {
				val more = matches.size > filterResultsMax
				for (name in matches.take(filterResultsMax)) {
					val item = Button(name, classes = setOf("array-id-dropdown-item")).apply {
						title = name
						if (name == seriesName) {
							addCssClass("active")
						}
						onClick {
							this@LogSeriesPicker.choose(name)
						}
					}
					results.add(item)
				}
				if (more) {
					results.add(Div("Keep typing to narrow this down.", classes = setOf("array-series-filter-hint")))
				}
			}
		}
	}

	private fun pickFirstMatch() {
		val query = filterInput?.value?.trim()?.takeIf { it.isNotEmpty() } ?: return
		val name = names.firstOrNull { it.contains(query, ignoreCase = true) } ?: return
		choose(name)
	}

	private fun choose(name: String?) {
		closeMenu()
		if (name == seriesName) {
			return
		}
		seriesName = name
		syncUi()
		onChange?.invoke(name)
	}

	private fun openMenu() {
		menu.visible = true
		dropdown.addCssClass("open")
		onOpen?.invoke()
		filterInput?.let { input ->
			window.setTimeout({ input.focus() }, 0)
		}
	}

	private fun closeMenu() {
		menu.visible = false
		dropdown.removeCssClass("open")
	}

	private fun syncUi() {
		valueLabel.content = seriesName ?: "Live bundle"
		liveItem?.let { item ->
			if (seriesName == null) {
				item.addCssClass("active")
			} else {
				item.removeCssClass("active")
			}
		}
		if (resultsElem != null) {
			renderFiltered()
			return
		}
		for ((index, name) in names.withIndex()) {
			val item = items.getOrNull(index) ?: continue
			if (name == seriesName) {
				item.addCssClass("active")
			} else {
				item.removeCssClass("active")
			}
		}
	}

	companion object {
		/** Past this, a button per file costs more than reading the list. */
		private const val plainMenuMax = 40
		private const val filterResultsMax = 30
	}
}
