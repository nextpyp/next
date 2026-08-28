package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.onClick
import edu.duke.bartesaghi.micromon.services.MergeSourceOption
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.form.check.RadioGroup
import io.kvision.form.text.TextInput
import io.kvision.html.*
import io.kvision.panel.SimplePanel
import io.kvision.toast.Toast
import kotlinx.coroutines.delay


class MergeSourcesInput<S>(
	private val projectState: String,
	initial: List<S> = emptyList(),
	private val fetchOptions: suspend (search: String?, initial: String?, state: String?, filters: String?) -> List<MergeSourceOption>,
	private val encode: (S) -> String,
	private val decode: (String) -> S,
	private val primaryCountNoun: String = "micrographs",
	/** Names the kind of block being searched for, in the search box placeholder. */
	private val blockSearchNoun: String = "pre-processing blocks",
	/** Sessions are only importable by blocks that read pre-processing results. */
	private val includeSessionsScope: Boolean = true
) : SimplePanel(setOf("merge-sources-input")) {

	private val selectedElem = div(classes = setOf("merge-sources-selected"))
	private val selectedSummaryElem = span(classes = setOf("merge-sources-selected-summary"))
	private val searchInput = TextInput(classes = setOf("merge-sources-search"))
	private val resultsElem = div(classes = setOf("merge-sources-results"))
	private val resultsHintElem = span(classes = setOf("merge-sources-hint"))
	private val validationElem = span(classes = setOf("validation-message"))

	/** One scope: blocks in a project set, or sessions only. */
	private val scopeRadio = RadioGroup(
		options = buildList {
			add("project" to "This project")
			add("myProjects" to "My projects")
			add("sharedProjects" to "Projects shared with me")
			if (includeSessionsScope) {
				add("sessions" to "Sessions")
			}
		},
		inline = true
	).apply {
		value = "project"
	}

	private val optionsInfo = HashMap<String, MergeSourceOption>()
	private var searchGeneration = 0

	var onChange: (() -> Unit)? = null

	var value: List<S> = initial
		set(v) {
			field = v
			onChange?.invoke()
		}

	var enabled: Boolean = true
		set(v) {
			field = v
			searchInput.disabled = !v
			scopeRadio.disabled = !v
			renderSelected()
			renderSearchResults(lastSearchOptions)
		}

	private var lastSearchOptions: List<MergeSourceOption> = emptyList()

	val isValid: Boolean
		get() = value.isNotEmpty()

	private fun activeFilters(): String =
		scopeRadio.value ?: "project"

	private fun syncSearchPlaceholder() {
		searchInput.placeholder = when (scopeRadio.value) {
			"sessions" -> "Search sessions..."
			else -> "Search $blockSearchNoun..."
		}
	}

	init {
		div(classes = setOf("merge-sources-section")) {
			span("Selected sources", classes = setOf("merge-sources-section-label"))
			add(selectedSummaryElem)
			add(selectedElem)
		}
		div(classes = setOf("merge-sources-section")) {
			span("Add sources", classes = setOf("merge-sources-section-label"))

			div(classes = setOf("merge-sources-filters")) {
				div(classes = setOf("merge-sources-filter-group")) {
					span("Search in", classes = setOf("merge-sources-filter-label"))
					add(scopeRadio)
				}
			}

			add(searchInput)
			add(resultsHintElem)
			add(resultsElem)
		}
		add(validationElem)

		resultsHintElem.content = "Type at least 2 characters to search."
		syncSearchPlaceholder()

		searchInput.onEvent {
			input = { scheduleSearch(searchInput.value?.trim() ?: "") }
		}

		scopeRadio.onEvent {
			change = {
				syncSearchPlaceholder()
				rerunCurrentSearch()
			}
		}

		syncLabelsAndRender()
	}

	private fun encodedInitial(): String =
		value.joinToString(",") { encode(it) }

	private fun rememberOption(option: MergeSourceOption) {
		optionsInfo[option.value] = option
	}

	private fun rerunCurrentSearch() {
		val query = searchInput.value?.trim() ?: ""
		if (query.length >= 2) {
			scheduleSearch(query)
		}
	}

	private fun scheduleSearch(query: String) {
		val gen = ++searchGeneration
		AppScope.launch {
			delay(300)
			if (gen != searchGeneration) {
				return@launch
			}
			runSearch(query)
		}
	}

	private fun syncLabelsAndRender() {
		AppScope.launch {
			if (value.isEmpty()) {
				renderSelected()
				updateValidation()
				return@launch
			}
			val options = fetchOptions(null, encodedInitial(), projectState, null)
			for (option in options) {
				rememberOption(option)
			}
			renderSelected()
			updateValidation()
		}
	}

	private suspend fun runSearch(query: String) {
		if (query.length < 2) {
			lastSearchOptions = emptyList()
			resultsHintElem.content = "Type at least 2 characters to search."
			renderSearchResults(emptyList())
			return
		}

		val loadingElem = resultsElem.loading("Searching...")
		try {
			lastSearchOptions = fetchOptions(query, encodedInitial(), projectState, activeFilters())
			for (option in lastSearchOptions) {
				rememberOption(option)
			}
		} catch (e: Throwable) {
			lastSearchOptions = emptyList()
			resultsHintElem.content = "Search failed: ${e.message ?: "unknown error"}"
			renderSearchResults(emptyList())
			return
		} finally {
			resultsElem.remove(loadingElem)
		}

		resultsHintElem.content = when {
			lastSearchOptions.isEmpty() -> "No matching sources."
			lastSearchOptions.size >= MERGE_SOURCE_SEARCH_LIMIT ->
				"Showing first $MERGE_SOURCE_SEARCH_LIMIT matches. Refine your search if needed."
			else -> null
		}
		renderSearchResults(lastSearchOptions)
	}

	private fun formatCounts(option: MergeSourceOption): String? {
		val parts = mutableListOf<String>()
		option.numMicrographs?.let { parts.add("${it.formatWithDigitGroupsSeparator()} micrographs") }
		option.numTiltSeries?.let { parts.add("${it.formatWithDigitGroupsSeparator()} tilt-series") }
		if (option.numMicrographs == null && option.numTiltSeries == null) {
			option.primaryCount(primaryCountNoun)?.let { parts.add(it) }
		}
		option.numParticles?.let { parts.add("${it.formatWithDigitGroupsSeparator()} particles") }
		return parts.takeIf { it.isNotEmpty() }?.joinToString(", ")
	}

	private fun MergeSourceOption.primaryCount(noun: String): String? =
		when (noun) {
			"micrographs" -> numMicrographs?.let { "${it.formatWithDigitGroupsSeparator()} micrographs" }
			"tilt-series" -> numTiltSeries?.let { "${it.formatWithDigitGroupsSeparator()} tilt-series" }
			else -> null
		}

	private fun Container.renderSourceLabel(option: MergeSourceOption) {
		div(classes = setOf("merge-sources-row-label")) {
			span(option.text, classes = setOf("merge-sources-label-name"))
			formatCounts(option)?.let { counts ->
				span(counts, classes = setOf("merge-sources-label-counts"))
			}
		}
	}

	private fun updateSelectedSummary() {
		var totalPrimary = 0L
		var totalParticles = 0L
		var hasPrimary = false
		var hasParticles = false

		for (source in value) {
			val info = optionsInfo[encode(source)] ?: continue
			info.numMicrographs?.let {
				totalPrimary += it
				hasPrimary = true
			}
			info.numTiltSeries?.let {
				totalPrimary += it
				hasPrimary = true
			}
			info.numParticles?.let {
				totalParticles += it
				hasParticles = true
			}
		}

		val summary = buildString {
			append("${value.size} selected (minimum 1)")
			if (hasPrimary || hasParticles) {
				append(" · Total: ")
				val totals = mutableListOf<String>()
				if (hasPrimary) {
					totals.add("${totalPrimary.formatWithDigitGroupsSeparator()} $primaryCountNoun")
				}
				if (hasParticles) {
					totals.add("${totalParticles.formatWithDigitGroupsSeparator()} particles")
				}
				append(totals.joinToString(", "))
			}
		}
		selectedSummaryElem.content = summary
	}

	private fun renderSelected() {
		selectedElem.removeAll()
		updateSelectedSummary()

		if (value.isEmpty()) {
			selectedElem.span("None selected yet.", classes = setOf("merge-sources-empty"))
			return
		}

		for (source in value) {
			val encoded = encode(source)
			val option = optionsInfo[encoded]
				?: MergeSourceOption(encoded, encoded)
			selectedElem.div(classes = setOf("merge-sources-selected-row")) {
				div(classes = setOf("merge-sources-selected-main")) {
					renderSourceLabel(option)
					if (enabled) {
						button("Remove", classes = setOf("merge-sources-remove")).onClick {
							removeSource(encoded)
						}
					}
				}
			}
		}
	}

	private fun renderSearchResults(options: List<MergeSourceOption>) {
		resultsElem.removeAll()
		val selected = value.map { encode(it) }.toSet()

		for (option in options) {
			if (option.value in selected) {
				continue
			}

			resultsElem.div(classes = setOf("merge-sources-result-row")) {
				renderSourceLabel(option)
				if (enabled) {
					button("Add", classes = setOf("merge-sources-add")).onClick {
						addSource(option)
					}
				}
			}
		}
	}

	private fun addSource(option: MergeSourceOption) {
		if (!enabled) {
			return
		}
		try {
			val source = decode(option.value)
			if (value.any { encode(it) == option.value }) {
				return
			}
			rememberOption(option)
			value = value + source
			renderSelected()
			renderSearchResults(lastSearchOptions)
			updateValidation()
		} catch (e: Throwable) {
			Toast.error("Could not add source: ${e.message ?: "invalid source"}")
		}
	}

	private fun removeSource(encoded: String) {
		if (!enabled) {
			return
		}
		value = value.filter { encode(it) != encoded }
		renderSelected()
		renderSearchResults(lastSearchOptions)
		updateValidation()
	}

	private fun updateValidation() {
		validationElem.content = if (value.isEmpty()) {
			"Select at least one source to merge."
		} else {
			null
		}
	}

	companion object {
		private const val MERGE_SOURCE_SEARCH_LIMIT = 50
	}
}
