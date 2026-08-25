package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.iconStyled
import edu.duke.bartesaghi.micromon.onClick
import io.kvision.core.onEvent
import io.kvision.form.text.TextInput
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.html.span
import js.getHTMLElement
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.EventListener
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.MouseEvent


/**
 * Typeahead to find a project block by number or name, then zoom the graph to it.
 */
class BlockFindSearch(
	private val nodes: () -> Iterable<Node>,
) : Div(classes = setOf("block-find-search")) {

	var onPick: ((Node) -> Unit)? = null

	private data class Match(
		val node: Node,
		val rank: Int,
		val label: String,
	)

	private var highlightIndex = 0
	private var resultsOpen = false
	private var shownMatches: List<Match> = emptyList()

	private val input = TextInput(classes = setOf("search-box")).apply {
		placeholder = "Find block"
		onEvent {
			input = {
				this@BlockFindSearch.highlightIndex = 0
				this@BlockFindSearch.openResults()
				this@BlockFindSearch.renderResults()
			}
			focus = {
				this@BlockFindSearch.openResults()
				this@BlockFindSearch.renderResults()
			}
			keydown = { event ->
				this@BlockFindSearch.onInputKey(event)
			}
		}
	}

	private val resultsElem = Div(classes = setOf("block-find-results"))

	private val docClickListener = EventListener { e ->
		val target = (e as? MouseEvent)?.target as? HTMLElement ?: return@EventListener
		val root = getHTMLElement()
		if (root != null && root.contains(target)) {
			return@EventListener
		}
		closeResults()
	}

	init {
		title = "Find a block by name or number (press /)"
		div(classes = setOf("search-box-container")) {
			add(this@BlockFindSearch.input)
			iconStyled("fas fa-search", classes = setOf("search-box-icon"))
		}
		add(resultsElem)
		resultsElem.visible = false
	}

	fun focusInput() {
		openResults()
		renderResults()
		window.setTimeout({ this@BlockFindSearch.input.focus() }, 0)
	}

	fun closeSearch() {
		closeResults()
	}

	private fun openResults() {
		if (resultsOpen) {
			return
		}
		resultsOpen = true
		resultsElem.visible = true
		addCssClass("open")
		document.addEventListener("mousedown", docClickListener)
	}

	private fun closeResults() {
		if (!resultsOpen) {
			return
		}
		resultsOpen = false
		resultsElem.visible = false
		removeCssClass("open")
		document.removeEventListener("mousedown", docClickListener)
	}

	private fun onInputKey(event: KeyboardEvent) {
		when (event.key) {
			"ArrowDown" -> {
				event.preventDefault()
				openResults()
				if (shownMatches.isNotEmpty()) {
					val lastShown = minOf(shownMatches.lastIndex, maxResults - 1)
					highlightIndex = (highlightIndex + 1).coerceAtMost(lastShown)
					renderResults()
				}
			}
			"ArrowUp" -> {
				event.preventDefault()
				if (shownMatches.isNotEmpty()) {
					highlightIndex = (highlightIndex - 1).coerceAtLeast(0)
					renderResults()
				}
			}
			"Enter" -> {
				event.preventDefault()
				pickHighlighted()
			}
			"Escape" -> {
				event.preventDefault()
				closeResults()
				input.blur()
			}
		}
	}

	private fun renderResults() {
		resultsElem.removeAll()
		val query = input.value?.trim().orEmpty()
		if (query.isEmpty()) {
			shownMatches = emptyList()
			highlightIndex = 0
			resultsElem.add(hint("Type a block name or number"))
			return
		}

		shownMatches = find(query, nodes())
		if (shownMatches.isEmpty()) {
			highlightIndex = 0
			resultsElem.add(hint("Nothing matches \"$query\""))
			return
		}

		highlightIndex = highlightIndex.coerceIn(0, minOf(shownMatches.lastIndex, maxResults - 1))
		val extra = shownMatches.size - maxResults
		for ((index, match) in shownMatches.take(maxResults).withIndex()) {
			val row = Div(classes = setOf("block-find-result")).apply {
				if (index == this@BlockFindSearch.highlightIndex) {
					addCssClass("active")
				}
				iconStyled(match.node.type.iconClass, classes = setOf("block-find-result-icon"))
				span(match.label, classes = setOf("block-find-result-label"))
				onClick {
					this@BlockFindSearch.pick(match.node)
				}
			}
			resultsElem.add(row)
		}
		if (extra > 0) {
			resultsElem.add(hint("and $extra more"))
		}
	}

	private fun pickHighlighted() {
		val match = shownMatches.getOrNull(highlightIndex)
			?: shownMatches.firstOrNull()
			?: return
		pick(match.node)
	}

	private fun pick(node: Node) {
		closeResults()
		input.value = ""
		shownMatches = emptyList()
		highlightIndex = 0
		onPick?.invoke(node)
	}

	private fun hint(text: String) =
		Div(text, classes = setOf("block-find-hint"))

	companion object {
		private const val maxResults = 12

		private fun parseBlockNumber(query: String): Int? {
			val trimmed = query.trim()
			trimmed.toIntOrNull()?.let { return it }
			val stripped = when {
				trimmed.startsWith("B") || trimmed.startsWith("b") -> trimmed.substring(1)
				else -> return null
			}
			stripped.toIntOrNull()?.let { return it }
			val beforeDash = stripped.substringBefore("-")
			return beforeDash.toIntOrNull()
				?.takeIf { stripped == beforeDash || stripped.startsWith("$beforeDash-") }
		}

		private fun find(query: String, nodes: Iterable<Node>): List<Match> {
			val q = query.trim()
			if (q.isEmpty()) {
				return emptyList()
			}
			val qLower = q.lowercase()
			val qNumber = parseBlockNumber(q)

			return nodes.mapNotNull { node ->
				val job = node.baseJob
				val numbered = job.numberedName.lowercase()
				val name = job.name.lowercase()
				val type = node.config.name.lowercase()
				val number = job.common.jobNumber
				val rank = when {
					qNumber != null && number == qNumber -> 0
					numbered.startsWith(qLower) || name.startsWith(qLower) -> 1
					numbered.contains(qLower) || name.contains(qLower) || type.contains(qLower) -> 2
					else -> return@mapNotNull null
				}
				Match(node, rank, labelFor(node))
			}.sortedWith(
				compareBy<Match> { it.rank }
					.thenBy { it.node.baseJob.common.jobNumber ?: Int.MAX_VALUE }
					.thenBy { it.node.baseJob.name.lowercase() }
			)
		}

		private fun labelFor(node: Node): String {
			val number = node.baseJob.common.jobNumber
			return if (number != null) {
				"B$number · ${node.baseJob.name}"
			} else {
				node.baseJob.name
			}
		}
	}
}
