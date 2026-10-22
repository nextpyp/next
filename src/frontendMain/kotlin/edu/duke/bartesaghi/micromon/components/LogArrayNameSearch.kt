package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.onClick
import io.kvision.core.onEvent
import io.kvision.form.text.TextInput
import io.kvision.html.Button
import io.kvision.html.Div
import io.kvision.html.Span
import io.kvision.html.span
import kotlinx.browser.window
import kotlinx.coroutines.launch


/**
 * Finds the element of an array job that worked on a given micrograph or tilt-series.
 *
 * A magnifier that opens a search box, rather than a box that is always there: the controls row is
 * crowded already, and looking for one file among hundreds is something you do now and then, not
 * something you need in view the whole time.
 *
 * The box takes an element number too, since the arrows only walk to a neighbour and an array can be
 * thousands of elements long.
 *
 * Names are fetched on the first open and then kept, so nobody pays for them by merely opening a log.
 */
class LogArrayNameSearch(
	private val arraySize: Int,
	private val loadNames: suspend () -> List<List<String>>,
) : Span(classes = setOf("array-name-search")) {

	/** Fired with the element to show. */
	var onPick: ((Int) -> Unit)? = null

	private class Match(
		val arrayId: Int,
		val label: String,
	)

	/** Element 1's names first, or null until they have been fetched. */
	private var names: List<List<String>>? = null
	private var fetching = false
	private var failure: String? = null

	private val toggleButton = Button(
		"",
		classes = setOf("array-name-search-btn", "btn-primary-chip"),
	).apply {
		title = "Find the element for a micrograph or tilt-series"
		span(classes = setOf("fas", "fa-search")) {}
		onClick {
			this@LogArrayNameSearch.toggle()
		}
	}

	private val input = TextInput(classes = setOf("array-name-search-input")).apply {
		placeholder = "Name or number"
		onEvent {
			input = {
				this@LogArrayNameSearch.renderResults()
			}
			keydown = { event ->
				when (event.key) {
					"Enter" -> this@LogArrayNameSearch.pickFirst()
					"Escape" -> this@LogArrayNameSearch.close()
					else -> Unit
				}
			}
		}
	}

	private val resultsElem = Div(classes = setOf("array-name-search-results"))

	private val panel = Div(classes = setOf("array-name-search-panel")).apply {
		add(this@LogArrayNameSearch.input)
		add(this@LogArrayNameSearch.resultsElem)
		visible = false
	}

	init {
		add(toggleButton)
		add(panel)
	}

	private fun toggle() {
		if (panel.visible) {
			close()
		} else {
			open()
		}
	}

	private fun open() {
		panel.visible = true
		toggleButton.addCssClass("active")
		fetchNamesIfNeeded()
		renderResults()
		// after the panel has actually been laid out, since a hidden input cannot take focus
		window.setTimeout({ this@LogArrayNameSearch.input.focus() }, 0)
	}

	private fun close() {
		panel.visible = false
		toggleButton.removeCssClass("active")
	}

	private fun fetchNamesIfNeeded() {
		if (names != null || fetching) {
			return
		}
		fetching = true
		failure = null
		AppScope.launch {
			try {
				names = loadNames()
			} catch (t: Throwable) {
				// left unfetched rather than remembered as empty, so opening the box again tries again
				failure = t.message ?: "Could not load names"
			}
			fetching = false
			renderResults()
		}
	}

	private fun renderResults() {

		resultsElem.removeAll()

		val names = names
		if (names == null) {
			failure
				?.let { resultsElem.add(hint(it)) }
				?: resultsElem.loading("Loading names ...")
			return
		}

		if (names.isEmpty()) {
			resultsElem.add(hint("This job's elements have no names"))
			return
		}

		val query = input.value
			?.trim()
			?: ""
		if (query.isEmpty()) {
			resultsElem.add(hint("Type part of a name, or an element number"))
			return
		}

		val matches = find(query, names)
		if (matches.isEmpty()) {
			resultsElem.add(hint("Nothing matches \"$query\""))
			return
		}

		for (match in matches.take(maxResults)) {
			resultsElem.add(Button(match.label, classes = setOf("array-name-search-result")).apply {
				onClick {
					this@LogArrayNameSearch.pick(match.arrayId)
				}
			})
		}
		if (matches.size > maxResults) {
			resultsElem.add(hint("and ${matches.size - maxResults} more"))
		}
	}

	private fun find(query: String, names: List<List<String>>): List<Match> =
		buildList {

			// an element number, offered first, since someone who types one means exactly it
			query.toIntOrNull()
				?.takeIf { it in 1 .. arraySize }
				?.let { add(Match(it, label(it, names))) }

			names.forEachIndexed { index, elementNames ->
				val arrayId = index + 1
				val hit = elementNames.firstOrNull { it.contains(query, ignoreCase = true) }
				if (hit != null && none { it.arrayId == arrayId }) {
					// one matching file, not every file in the bundle: a bundle of a thousand would
					// otherwise put a thousand names on one button
					add(Match(arrayId, "#$arrayId · $hit"))
				}
			}
		}

	private fun label(arrayId: Int, names: List<List<String>>): String {
		val elementNames = names.getOrNull(arrayId - 1).orEmpty()
		return when (elementNames.size) {
			0 -> "#$arrayId"
			1 -> "#$arrayId · ${elementNames[0]}"
			else -> "#$arrayId · ${elementNames.size} files"
		}
	}

	private fun hint(text: String) =
		Div(text, classes = setOf("array-name-search-hint"))

	private fun pickFirst() {
		val names = names
			?: return
		val query = input.value
			?.trim()
			?.takeIf { it.isNotEmpty() }
			?: return
		find(query, names)
			.firstOrNull()
			?.let { pick(it.arrayId) }
	}

	private fun pick(arrayId: Int) {
		close()
		onPick?.invoke(arrayId)
	}

	companion object {
		/** Enough to choose from without turning the panel into a scrolling list of everything. */
		private const val maxResults = 12
	}
}
