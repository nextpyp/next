package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.enableClickIf
import edu.duke.bartesaghi.micromon.components.forms.enabled
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Container
import io.kvision.core.Position
import io.kvision.core.StringPair
import io.kvision.core.onEvent
import io.kvision.form.check.RadioGroup
import io.kvision.form.check.radioGroup
import io.kvision.form.select.SimpleSelect
import io.kvision.form.text.TextInput
import io.kvision.html.*
import io.kvision.modal.Confirm
import io.kvision.modal.Modal
import io.kvision.tabulator.*
import io.kvision.tabulator.js.Tabulator.RowComponent
import io.kvision.toast.Toast
import io.kvision.toast.ToastMethod
import io.kvision.toast.ToastOptions
import io.kvision.toast.ToastPosition
import io.kvision.utils.px
import io.kvision.utils.toKotlinObj
import js.getHTMLElement
import js.ResizeObserver
import js.nouislider.NoUiSlider
import js.nouislider.NoUiSliderElem
import js.nouislider.noUiSlider
import kotlinext.js.jsObject
import kotlinx.browser.document
import kotlinx.browser.window
import kotlin.js.console
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLOptionElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.MouseEvent


class FilterTable<T:PreprocessingData>(
	val datumLabel: String,
	val data: List<T>,
	val dataPropsCols: List<PreprocessingDataProperty>,
	val dataProps: List<PreprocessingDataProperty>,
	val writable: Boolean,
	val showDetail: (Container, Int, T) -> Unit,
	val propValueOverride: ((PreprocessingDataProperty, T) -> Double?)? = null,
	val filterer: Filterer? = null,
	val filtersOnly: Boolean = false,
	/** Kept for API stability; thumbnails column is no longer rendered. */
	@Suppress("UNUSED_PARAMETER")
	val thumbUrl: ((T) -> String)? = null,
	val onOpenDatum: ((Int, T) -> Unit)? = null,
	/**
	 * Optional tomography column: returns 1-based excluded view indexes for a datum.
	 * When non-null, an "Excluded Views" column is shown (and can be toggled in Columns).
	 */
	val excludedViews: ((T) -> List<Int>?)? = null
) : Div(classes = setOf("filter-table") + if (filtersOnly) setOf("filters-only") else emptySet()) {

	companion object {
		object Keys {
			const val include = "c"
			const val exclude = "x"
			const val up = "ArrowUp"
			const val down = "ArrowDown"
		}

		private const val detailWidthDefault = 400
		private const val detailWidthMin = 280
		private const val detailWidthMax = 700
		private const val statusColumnField = "exclude"
		private const val excludedViewsColumnField = "excludedViews"
		/** Avoid Tabulator's reserved index field name `"id"`. */
		private const val idColumnField = "datumId"
		private const val numberColumnField = "rownum"
		private const val defaultPageSize = 20
		private val pageSizeChoices = listOf(10, 20, 50, 100)
	}

	class Filterer(
		val save: suspend (filter: PreprocessingFilter) -> Unit,
		val delete: suspend (name: String) -> Unit,
		val names: suspend () -> List<String>,
		val get: suspend (name: String) -> PreprocessingFilter,
		val export: ((name: String) -> Unit)? = null
	)

	inner class Elems(
		val table: Tabulator<DatumPointer>,
		val includeButton: Button,
		val excludeButton: Button,
		val directionRadio: RadioGroup,
		val viewpane: Div,
		val viewpaneContent: Div,
		val columnsElem: Div,
		val prop: Div,
		val chipsRow: Div,
		val chipsLeft: Div,
		val liveLine: Span,
		val editors: Div,
		val clearAll: Span,
		val unsavedBadge: Span,
		val filterNameText: TextInput,
		val filterDeleteButton: Button,
		val filterExportButton: Button,
		val collapseButton: Button,
		val detailSectionsButton: Button,
		val detailResizeHandle: Div
	)

	class DatumPointer(val i: Int)

	private var elems: Elems? = null
	private var currentFilter: PreprocessingFilter? = null
	private val excludedDatumIds = HashSet<String>()
	private val excludedChecks = HashMap<String, ReverseCheck>()

	/** Fired whenever the set of excluded datum ids changes (include/exclude, bulk actions, filter load).
	 *  [changedId] is set for single-item toggles so Gallery can patch one chip; null for bulk changes. */
	var onExcludedChanged: ((Set<String>, changedId: String?) -> Unit)? = null

	/** Fired when the Table's visible row order changes (filter/sort). */
	var onDisplayOrderChanged: ((List<String>) -> Unit)? = null

	/**
	 * Preferred row order (IDs) restored from Gallery/Live persistence.
	 * Applied in [updateFilter] so Table matches the last-used order.
	 */
	var preferredDisplayOrder: List<String>? = null

	fun isExcluded(id: String): Boolean =
		id in excludedDatumIds

	fun excludedIds(): Set<String> =
		excludedDatumIds

	/** Toggle include/exclude for a datum by id (Gallery/Live status pills). No-op when not writable. */
	fun toggleExcluded(id: String): Boolean {
		if (!writable) return false
		val currentlyExcluded = id in excludedDatumIds
		// Avoid O(n) existence scans and ReverseCheck change cascades (which refresh every filter line).
		if (currentlyExcluded) {
			excludedDatumIds.remove(id)
		} else {
			excludedDatumIds.add(id)
		}
		val newState = if (id in excludedDatumIds) {
			ReverseCheck.State.Rejected
		} else {
			ReverseCheck.State.Ignored
		}
		excludedChecks[id]?.let { check ->
			// Update check UI without re-firing change (set already applied above).
			check.setStateSilent(newState)
			// Keep the adjacent status chip label in sync if the cell is mounted.
			val parent = check.parent
			if (parent is io.kvision.core.Container) {
				parent.getChildren().filterIsInstance<Span>().firstOrNull()?.let { label ->
					label.content = newState.label
					label.removeCssClass("included")
					label.removeCssClass("excluded")
					label.addCssClass(if (newState == ReverseCheck.State.Rejected) "excluded" else "included")
				}
			}
		}
		notifyExcludedChanged(changedId = id)
		refreshDirtyState()
		// Only the excluded count in the live line changes; skip when Table UI isn't mounted.
		if (elems != null) {
			refreshLiveLine()
		}
		return true
	}

	private fun notifyExcludedChanged(changedId: String? = null) {
		onExcludedChanged?.invoke(excludedDatumIds, changedId)
	}
	private var currentRow: RowComponent? = null
	private var advanceDirection = 1
	private var liveFilterTimer: Int? = null
	private var detailOpen = Storage.filterTableDetailOpen != false
	private var detailWidth = (Storage.filterTableDetailWidth ?: detailWidthDefault)
		.coerceIn(detailWidthMin, detailWidthMax)
	private val detailSectionVisible: MutableList<Boolean> = parseDetailSectionVisible(Storage.filterTableDetailVisible)
	private val hiddenColumnIds: MutableSet<String> = Storage.filterTableHiddenColumns.toMutableSet()
	private var idQuery = ""
	private var lastMatchedCount = 0
	private var lastMatchedIds: List<String> = emptyList()
	/** [data].size as of the last table publish, so a live append can add one row. */
	private var lastPublishedSize = 0
	/** First catalog publish. Later opens and live updates must not repeat it. */
	private var rowsPublished = false
	/** setData asks Tabulator to walk every row; skip that walk when the order is already known. */
	private var suppressOrderRead = false
	private val filterElems = mutableListOf<FilterElem>()
	/**
	 * Persistent raw <input> for the ID-column header search. It is NOT a KVision
	 * component on purpose: KVision re-renders (e.g. live count updates) would otherwise
	 * reconcile it out of the Tabulator header we inject it into. See [injectIdColumnSearch].
	 */
	private var idSearchInputEl: HTMLInputElement? = null
	/** Persistent footer controls. Tabulator rebuilds its own paginator; these nodes are re-attached. */
	private var pageNav: PageNavElems? = null
	private var pageLoadedHooked = false
	private var suppressPageCommit = false
	private var suppressRowCommit = false
	/** Last row number successfully jumped to, so Escape can restore the field. */
	private var lastGoToRow: Int? = null

	private fun pageSize(): Int {
		val stored = Storage.filterTableRows ?: defaultPageSize
		return if (stored in pageSizeChoices) stored else defaultPageSize
	}

	private data class ToggleableColumn(val field: String, val label: String)

	private fun toggleableColumns(): List<ToggleableColumn> =
		dataPropsCols.map { ToggleableColumn(it.id, it.label) } +
			listOfNotNull(
				excludedViews?.let { ToggleableColumn(excludedViewsColumnField, "Excluded Views") }
			) +
			ToggleableColumn(statusColumnField, "Status")

	private fun isColumnVisible(field: String): Boolean =
		field !in hiddenColumnIds

	private fun persistHiddenColumns() {
		Storage.filterTableHiddenColumns = hiddenColumnIds.toSet()
	}

	private fun setColumnVisible(field: String, visible: Boolean) {
		if (visible) hiddenColumnIds.remove(field) else hiddenColumnIds.add(field)
		persistHiddenColumns()
		applyColumnVisibility()
	}

	private fun applyColumnVisibility() {
		val tab = elems?.table?.jsTabulator ?: return
		for (col in toggleableColumns()) {
			val column = tab.asDynamic().getColumn(col.field)
			if (column == null || column == undefined) continue
			if (isColumnVisible(col.field)) {
				column.show()
			} else {
				column.hide()
			}
		}
		window.setTimeout({
			reinjectHeaderWidgets(refitColumns = true)
		}, 0)
	}

	private fun openColumnsMenu(anchor: HTMLElement) {
		RowActionsMenu.toggleCheckMenu(anchor) {
			toggleableColumns().map { col ->
				val visible = isColumnVisible(col.field)
				RowActionsMenu.Item(
					label = col.label,
					checked = visible,
					onClick = { setColumnVisible(col.field, !visible) }
				)
			}
		}
	}

	private fun parseDetailSectionVisible(raw: String?): MutableList<Boolean> {
		val parsed = raw
			?.split(',')
			?.mapNotNull { token ->
				when (token.trim()) {
					"1", "true", "yes" -> true
					"0", "false", "no" -> false
					else -> null
				}
			}
			?.toMutableList()
		return if (parsed.isNullOrEmpty()) mutableListOf(true, true, true) else parsed
	}

	private fun persistDetailSectionVisible() {
		Storage.filterTableDetailVisible = detailSectionVisible.joinToString(",") { if (it) "1" else "0" }
	}

	private fun isDetailSectionVisible(index: Int): Boolean =
		detailSectionVisible.getOrElse(index) { true }

	private fun setDetailSectionVisible(index: Int, visible: Boolean) {
		while (detailSectionVisible.size <= index) {
			detailSectionVisible.add(true)
		}
		detailSectionVisible[index] = visible
		persistDetailSectionVisible()
		applyDetailSectionVisibility()
	}

	private fun detailContentChildren(): List<io.kvision.core.Component> {
		val elems = elems ?: return emptyList()
		return elems.viewpaneContent.getChildren().filter { child ->
			!child.hasCssClass("empty") && !child.hasCssClass("hurray")
		}
	}

	private fun detailSectionLabel(child: io.kvision.core.Component, index: Int): String {
		val title = (child as? SizedPanel)?.panelTitle?.trim().orEmpty()
		return when {
			title.isEmpty() -> "Panel ${index + 1}"
			title.startsWith("Estimated Resolution") -> "1D CTF Profile"
			else -> title
		}
	}

	private fun applyDetailSectionVisibility(remeasureHeight: Boolean = true) {
		detailContentChildren().forEachIndexed { index, child ->
			child.visible = isDetailSectionVisible(index)
		}
		refreshDetailSectionsButton()
		if (remeasureHeight) {
			// Section toggles may shrink content — allow remounting the lock downward.
			refreshDetailContentHeightLock(allowShrink = true)
		}
	}

	private fun refreshDetailSectionsButton() {
		val elems = elems ?: return
		val children = detailContentChildren()
		elems.detailSectionsButton.visible = children.size > 1
	}

	private fun openDetailSectionsMenu(anchor: HTMLElement) {
		if (detailContentChildren().size <= 1) return
		RowActionsMenu.toggleCheckMenu(anchor) {
			val children = detailContentChildren()
			children.mapIndexed { index, child ->
				val visible = isDetailSectionVisible(index)
				val visibleCount = children.indices.count { isDetailSectionVisible(it) }
				RowActionsMenu.Item(
					label = detailSectionLabel(child, index),
					checked = visible,
					enabled = !visible || visibleCount > 1,
					onClick = {
						if (visible && visibleCount <= 1) {
							Toast.info("Keep at least one panel visible")
							return@Item
						}
						setDetailSectionVisible(index, !visible)
					}
				)
			}
		}
	}

	private fun selectPropValue(prop: PreprocessingDataProperty, datum: T): Double? =
		propValueOverride?.invoke(prop, datum) ?: prop.formatter.selector(datum)

	private fun formatPropValue(prop: PreprocessingDataProperty, value: Double): String =
		PreprocessingDataPropertyFormatters[prop].formatter(value)

	private fun refreshChipsBar() {
		val elems = elems ?: return
		elems.clearAll.visible = filterElems.isNotEmpty()
		elems.liveLine.visible = filterElems.isNotEmpty() || idQuery.isNotEmpty()
		refreshLiveLine()
	}

	private fun refreshLiveLine() {
		val liveLine = elems?.liveLine ?: return
		val excluded = excludedDatumIds.size
		val n = lastMatchedCount
		val total = data.size
		liveLine.removeAll()
		liveLine.span("Live: ")
		liveLine.span("$n", classes = setOf("ft-live-count"))
		liveLine.span(" of $total match")
		if (excluded > 0) {
			liveLine.span(" ($excluded excluded)")
		}
	}

	private inner class FilterElem(initialRange: PreprocessingPropRange? = null) : Div(classes = setOf("ft-filter-card")) {

		private var syncing = false
		private var propId: String = initialRange?.propId ?: this@FilterTable.dataProps.first().id

		val chip = Div(classes = setOf("ft-chip"))
		val editor: Div get() = this
		private val chipLabel = Span(classes = setOf("ft-chip-label"))
		private var chipMinWidthPx = 0
		private var chipWidthPropId: String? = null

		val prop: PreprocessingDataProperty
			get() = this@FilterTable.dataProps.find { it.id == propId }
				?: throw NoSuchElementException("no datum property with id = $propId")

		private val propSelect = SimpleSelect(
			options = this@FilterTable.dataProps.map { it.id to it.label },
			value = propId
		).apply { addCssClass("ft-control") }

		private val minInput = TextInput(classes = setOf("ft-control", "ft-num")).apply {
			placeholder = "Min"
		}
		private val maxInput = TextInput(classes = setOf("ft-control", "ft-num")).apply {
			placeholder = "Max"
		}

		private lateinit var slider: NoUiSliderElem
		private lateinit var sliderHost: Div
		private val histHost = Div(classes = setOf("ft-hist"))
		private var histBins: IntArray = IntArray(0)
		private var histMin = 0.0
		private var histMax = 1.0
		/** When true, slider + histogram use an IQR-trimmed domain so outliers don't crush the plot. */
		private var hideOutliers = false
		private lateinit var trimOutliersButton: Button

		private fun isTimeProp(prop: PreprocessingDataProperty): Boolean =
			prop.id == MicrographProp.Time.id || prop.id == TiltSeriesProp.Time.id

		private fun applySliderHostClass(prop: PreprocessingDataProperty) {
			if (!::sliderHost.isInitialized) return
			if (isTimeProp(prop)) {
				sliderHost.addCssClass("ft-slider-time")
			} else {
				sliderHost.removeCssClass("ft-slider-time")
			}
		}

		private fun pipOptions(prop: PreprocessingDataProperty): NoUiSlider.Pips = jsObject {
			mode = "count"
			// Time labels are wide — fewer ticks keeps them readable.
			values = if (isTimeProp(prop)) 3 else 7
			density = if (isTimeProp(prop)) 2 else 4
			format = sliderValueFormat(prop)
		}

		init {
			// Attach the card to the live DOM before creating noUiSlider (same pattern as the
			// original FilterElem). Creating the slider off-DOM throws and makes Add filter a no-op.
			val host = this@FilterTable.elems
				?: throw IllegalStateException("FilterTable.load() must finish before adding filters")
			this@FilterTable.filterElems.forEach { it.setExpanded(false) }
			if (!host.chipsLeft.addBefore(chip, host.clearAll)) {
				host.chipsLeft.add(chip)
				host.chipsLeft.remove(host.clearAll)
				host.chipsLeft.add(host.clearAll)
			}
			host.editors.add(this)
			this@FilterTable.filterElems.add(this)
			this@FilterTable.refreshChipsBar()

			chip.add(chipLabel)
			chip.span(classes = setOf("ft-chip-x")) { icon("fas fa-times") }.onClick { e ->
				e.stopPropagation()
				this@FilterElem.remove()
				this@FilterTable.scheduleLiveFilter()
			}
			chip.onClick { this@FilterElem.setExpanded(true) }

			button("", icon = "fas fa-chevron-up", classes = setOf("ft-icon-btn", "ft-collapse-filter")).onClick {
				this@FilterElem.setExpanded(false)
			}

			val (min, max) = getDisplayRange()
			val startMin = initialRange?.min ?: min
			val startMax = initialRange?.max ?: max

			div(classes = setOf("ft-filter-card-body")) {
				div(classes = setOf("ft-range-row")) {
					div(classes = setOf("ft-field", "ft-field-prop")) {
						span("Property", classes = setOf("ft-field-caption"))
						add(this@FilterElem.propSelect)
					}
					div(classes = setOf("ft-field", "ft-field-slider")) {
						div(classes = setOf("ft-range-caption")) {
							span("Range", classes = setOf("ft-field-caption"))
							this@FilterElem.trimOutliersButton = button(
								"",
								icon = "fas fa-compress-alt",
								classes = setOf("ft-icon-btn", "ft-trim-outliers")
							).apply {
								title = "Hide outliers and re-scale the histogram"
								onClick { this@FilterElem.toggleHideOutliers() }
							}
						}
						add(this@FilterElem.histHost)
						val sliderHost = div(classes = setOf("ft-slider"))
						this@FilterElem.sliderHost = sliderHost
						this@FilterElem.applySliderHostClass(this@FilterElem.prop)
						this@FilterElem.slider = sliderHost.noUiSlider(jsObject {
							range = jsObject {
								this.min = min
								this.max = max
							}
							connect = true
							start = arrayOf(startMin, startMax)
							pips = this@FilterElem.pipOptions(this@FilterElem.prop)
						})
					}
					div(classes = setOf("ft-minmax")) {
						div(classes = setOf("ft-field")) {
							span("Min", classes = setOf("ft-field-caption"))
							add(this@FilterElem.minInput)
						}
						div(classes = setOf("ft-field")) {
							span("Max", classes = setOf("ft-field-caption"))
							add(this@FilterElem.maxInput)
						}
					}
					button("", icon = "fas fa-trash", classes = setOf("ft-icon-btn", "ft-filter-delete")).onClick {
						this@FilterElem.remove()
						this@FilterTable.scheduleLiveFilter()
					}
				}
			}

			setInputs(startMin, startMax)
			refreshTrimOutliersButton()
			rebuildHistogram()
			refreshChipLabel()
			this@FilterTable.refreshLiveLine()
			setExpanded(true)

			propSelect.onEvent {
				change = {
					propId = propSelect.value ?: propId
					hideOutliers = false
					val (nmin, nmax) = getDisplayRange()
					syncing = true
					applySliderHostClass(prop)
					slider.updateOptions(jsObject {
						range = jsObject {
							this.min = nmin
							this.max = nmax
						}
						pips = pipOptions(prop)
					})
					slider.setMulti(arrayOf(nmin, nmax))
					setInputs(nmin, nmax)
					syncing = false
					refreshTrimOutliersButton()
					rebuildHistogram()
					refreshChipLabel()
					this@FilterTable.scheduleLiveFilter()
				}
			}

			slider.onChange {
				if (syncing) return@onChange
				val vals = slider.getMulti()
				setInputs(vals[0].toDouble(), vals[1].toDouble())
				updateHistSelection()
				refreshChipLabel()
				this@FilterTable.scheduleLiveFilter()
			}
			slider.onSlide {
				if (syncing) return@onSlide
				val vals = slider.getMulti()
				setInputs(vals[0].toDouble(), vals[1].toDouble())
				updateHistSelection()
				refreshChipLabel()
			}

			fun applyFromInputs() {
				if (syncing) return
				val (rmin, rmax) = getDisplayRange()
				val a = minInput.value?.toDoubleOrNull() ?: return
				val b = maxInput.value?.toDoubleOrNull() ?: return
				val lo = a.coerceIn(rmin, rmax)
				val hi = b.coerceIn(rmin, rmax).coerceAtLeast(lo)
				syncing = true
				slider.setMulti(arrayOf(lo, hi))
				setInputs(lo, hi)
				syncing = false
				updateHistSelection()
				refreshChipLabel()
				this@FilterTable.scheduleLiveFilter()
			}
			minInput.onEvent {
				change = { applyFromInputs() }
				blur = { applyFromInputs() }
			}
			maxInput.onEvent {
				change = { applyFromInputs() }
				blur = { applyFromInputs() }
			}
		}

		private fun propValues(): List<Double> =
			this@FilterTable.data.mapNotNull { datum ->
				this@FilterTable.selectPropValue(prop, datum)
			}

		/** Full min/max of the property over all data (may include extreme outliers). */
		private fun getDataRange(): Pair<Double, Double> {
			val numbers = propValues()
			val min = numbers.minOrNull() ?: 0.0
			val max = (numbers.maxOrNull() ?: min).let { m -> if (m <= min) min + 1 else m }
			return min to max
		}

		/**
		 * Domain for the slider, pips, and histogram. When [hideOutliers] is on, uses Tukey
		 * fences (Q1−1.5·IQR … Q3+1.5·IQR) so a few extremes don't crush the distribution.
		 */
		private fun getDisplayRange(): Pair<Double, Double> {
			val full = getDataRange()
			if (!hideOutliers) return full
			return getTrimmedRange() ?: full
		}

		private fun getTrimmedRange(): Pair<Double, Double>? {
			val numbers = propValues()
			if (numbers.size < 8) return null
			val sorted = numbers.sorted()
			val q1 = percentile(sorted, 0.25)
			val q3 = percentile(sorted, 0.75)
			val iqr = q3 - q1
			if (iqr <= 0.0) return null
			val (dataMin, dataMax) = getDataRange()
			val lo = (q1 - 1.5 * iqr).coerceAtLeast(dataMin)
			val hi = (q3 + 1.5 * iqr).coerceAtMost(dataMax)
			if (hi <= lo) return null
			// Only useful if it actually shrinks the domain.
			if (lo <= dataMin && hi >= dataMax) return null
			return lo to hi
		}

		private fun percentile(sorted: List<Double>, fraction: Double): Double {
			if (sorted.isEmpty()) return 0.0
			if (sorted.size == 1) return sorted[0]
			val pos = fraction.coerceIn(0.0, 1.0) * (sorted.size - 1)
			val i = pos.toInt()
			val f = pos - i
			val a = sorted[i]
			val b = sorted[(i + 1).coerceAtMost(sorted.lastIndex)]
			return a + (b - a) * f
		}

		private fun toggleHideOutliers() {
			val next = !hideOutliers
			if (next && getTrimmedRange() == null) {
				Toast.info("No outliers to hide for this property")
				return
			}
			hideOutliers = next
			applyDisplayRange()
		}

		private fun applyDisplayRange() {
			val (nmin, nmax) = getDisplayRange()
			val vals = try {
				slider.getMulti()
			} catch (_: Throwable) {
				refreshTrimOutliersButton()
				rebuildHistogram()
				return
			}
			val lo = vals[0].toDouble().coerceIn(nmin, nmax)
			val hi = vals[1].toDouble().coerceIn(nmin, nmax).coerceAtLeast(lo)
			syncing = true
			slider.updateOptions(jsObject {
				range = jsObject {
					this.min = nmin
					this.max = nmax
				}
				pips = pipOptions(prop)
			})
			slider.setMulti(arrayOf(lo, hi))
			setInputs(lo, hi)
			syncing = false
			refreshTrimOutliersButton()
			rebuildHistogram()
			refreshChipLabel()
			this@FilterTable.scheduleLiveFilter()
		}

		private fun refreshTrimOutliersButton() {
			if (!::trimOutliersButton.isInitialized) return
			val canTrim = getTrimmedRange() != null
			trimOutliersButton.enabled = canTrim || hideOutliers
			if (hideOutliers) {
				trimOutliersButton.icon = "fas fa-expand-alt"
				trimOutliersButton.title = "Show full data range"
				trimOutliersButton.addCssClass("active")
			} else {
				trimOutliersButton.icon = "fas fa-compress-alt"
				trimOutliersButton.title = "Hide outliers and re-scale the histogram"
				trimOutliersButton.removeCssClass("active")
			}
		}

		private fun rebuildHistogram() {
			val numbers = propValues()
			val (min, max) = getDisplayRange()
			histMin = min
			histMax = max
			val nBins = when {
				numbers.size <= 1 -> 1
				numbers.size < 20 -> 16
				numbers.size < 100 -> 28
				else -> 40
			}
			val bins = IntArray(nBins)
			val span = max - min
			for (v in numbers) {
				// Values outside the display domain are omitted from the drawing (outliers).
				if (v < min || v > max) continue
				val i = if (span <= 0.0) {
					0
				} else {
					(((v - min) / span) * nBins).toInt().coerceIn(0, nBins - 1)
				}
				bins[i]++
			}
			histBins = bins
			histHost.removeAll()
			val peak = bins.maxOrNull()?.coerceAtLeast(1) ?: 1
			for (count in bins) {
				val pct = if (count <= 0) 0 else ((count.toDouble() / peak) * 100.0).coerceAtLeast(6.0)
				histHost.div(classes = setOf("ft-hist-bar", "out")) {
					setStyle("height", "${pct.toInt()}%")
				}
			}
			updateHistSelection()
		}

		private fun updateHistSelection() {
			val nBins = histBins.size
			if (nBins == 0) return
			val vals = try {
				slider.getMulti()
			} catch (_: Throwable) {
				return
			}
			val lo = vals[0].toDouble()
			val hi = vals[1].toDouble()
			val span = histMax - histMin
			val children = histHost.getChildren()
			for (i in 0 until nBins) {
				val child = children.getOrNull(i) ?: continue
				val binLo = histMin + span * i / nBins
				val binHi = histMin + span * (i + 1) / nBins
				val inRange = binHi >= lo && binLo <= hi
				if (inRange) {
					child.addCssClass("in")
					child.removeCssClass("out")
				} else {
					child.addCssClass("out")
					child.removeCssClass("in")
				}
			}
		}

		private fun setInputs(min: Double, max: Double) {
			minInput.value = trimNum(min)
			maxInput.value = trimNum(max)
		}

		private fun trimNum(v: Double): String =
			v.toFixed(2)

		/** Axis labels under the histogram: at most two decimal places. */
		private fun formatPipAxisValue(v: Double): String {
			if (v == 0.0) return "0"
			return v.toFixed(2).trimEnd('0').trimEnd('.')
		}

		private fun sliderValueFormat(prop: PreprocessingDataProperty): NoUiSlider.Format =
			when (prop.id) {
				MicrographProp.Time.id, TiltSeriesProp.Time.id -> datetimePipFormatter()
				MicrographProp.NumParticles.id, TiltSeriesProp.NumParticles.id -> intFormatter()
				else -> jsObject {
					to = { raw: dynamic ->
						val v = when (raw) {
							is Number -> raw.toDouble()
							else -> raw.toString().toDoubleOrNull() ?: 0.0
						}
						formatPipAxisValue(v)
					}
					from = { s: String -> s.toDoubleOrNull() ?: 0.0 }
				}
			}

		fun setExpanded(value: Boolean) {
			if (value) {
				this@FilterTable.filterElems.forEach { other ->
					if (other !== this) other.setExpanded(false)
				}
			}
			visible = value
			if (value) chip.addCssClass("active") else chip.removeCssClass("active")
		}

		fun refreshChipLabel() {
			val vals = try {
				slider.getMulti()
			} catch (_: Throwable) {
				return
			}
			val lo = vals[0].toDouble()
			val hi = vals[1].toDouble()
			val propChanged = chipWidthPropId != prop.id
			if (propChanged) {
				chipWidthPropId = prop.id
				chipMinWidthPx = 0
				chip.getHTMLElement()?.style?.minWidth = ""
			}
			val format = { v: Double -> this@FilterTable.formatPropValue(prop, v) }
			chipLabel.content = "${prop.label}: ${format(lo)} – ${format(hi)}"
			// Grow-only min-width so slider text updates don't shrink/expand the pill.
			// When the property changes, seed from the full domain so the starting size is stable.
			window.requestAnimationFrame {
				val el = chip.getHTMLElement() ?: return@requestAnimationFrame
				if (propChanged && chipMinWidthPx == 0) {
					val (rmin, rmax) = getDataRange()
					val seed = "${prop.label}: ${format(rmin)} – ${format(rmax)}"
					val prev = chipLabel.content
					chipLabel.content = seed
					chipMinWidthPx = el.scrollWidth
					el.style.minWidth = "${chipMinWidthPx}px"
					chipLabel.content = prev ?: ""
				}
				val w = el.scrollWidth
				if (w > chipMinWidthPx) {
					chipMinWidthPx = w
					el.style.minWidth = "${w}px"
				}
			}
		}

		fun makeFilter(): (Pair<T, Int>) -> Boolean {
			val min = slider.getMulti()[0].toDouble()
			val max = slider.getMulti()[1].toDouble()
			return filter@{ (datum, _) ->
				val value = this@FilterTable.selectPropValue(prop, datum) ?: return@filter false
				value in min..max
			}
		}

		fun makePropRange() = PreprocessingPropRange(
			propId = prop.id,
			min = slider.getMulti()[0].toDouble(),
			max = slider.getMulti()[1].toDouble()
		)

		fun remove() {
			val host = this@FilterTable.elems ?: return
			host.chipsLeft.remove(chip)
			host.editors.remove(this)
			this@FilterTable.filterElems.remove(this)
			this@FilterTable.refreshChipsBar()
		}
	}

	private fun scheduleLiveFilter() {
		liveFilterTimer?.let { window.clearTimeout(it) }
		liveFilterTimer = window.setTimeout({
			liveFilterTimer = null
			update()
			refreshDirtyState()
		}, 120)
	}

	private fun refreshDirtyState() {
		elems?.unsavedBadge?.visible = isDirty()
	}

	private fun isDirty(): Boolean {
		val ranges = filterElems.map { it.makePropRange() }
		val saved = currentFilter
		if (saved == null) return ranges.isNotEmpty() || excludedDatumIds.isNotEmpty()
		if (saved.excludedIds.size != excludedDatumIds.size) return true
		if (saved.excludedIds.any { it !in excludedDatumIds }) return true
		if (saved.ranges.size != ranges.size) return true
		return saved.ranges.zip(ranges).any { (a, b) ->
			a.propId != b.propId || a.min != b.min || a.max != b.max
		}
	}

	private fun applyDetailOpenState() {
		val elems = elems ?: return
		if (detailOpen) {
			elems.columnsElem.removeCssClass("detail-collapsed")
			elems.collapseButton.title = "Collapse detail"
			elems.collapseButton.icon = "fas fa-chevron-right"
		} else {
			elems.columnsElem.addCssClass("detail-collapsed")
			elems.collapseButton.title = "Expand detail"
			elems.collapseButton.icon = "fas fa-chevron-left"
		}
		Storage.filterTableDetailOpen = detailOpen
	}

	private fun applyDetailWidth(width: Int = detailWidth) {
		val elems = elems ?: return
		val w = width.coerceIn(detailWidthMin, detailWidthMax)
		detailWidth = w
		val widthPx = "${w}px"
		elems.viewpane.getHTMLElement()?.style?.let { style ->
			style.setProperty("flex", "0 0 $widthPx")
			style.width = widthPx
			style.minWidth = widthPx
			style.maxWidth = widthPx
		}
		// Keep CSS var in sync so layout stays stable even before/without the DOM node.
		elems.columnsElem.getHTMLElement()?.style?.setProperty("--ft-detail-width", widthPx)
	}

	private var detailContentLockHeight = 0

	private fun lockDetailContentHeight() {
		val el = elems?.viewpaneContent?.getHTMLElement() ?: return
		val h = el.offsetHeight
		if (h > detailContentLockHeight) {
			detailContentLockHeight = h
		}
		if (detailContentLockHeight > 0) {
			el.style.minHeight = "${detailContentLockHeight}px"
		}
	}

	/**
	 * Remeasure detail content and lock min-height.
	 * By default this is grow-only so switching table rows does not resize the Detail panel.
	 * Pass [allowShrink] when hiding Detail sections so the lock can drop to the new contents.
	 */
	private fun refreshDetailContentHeightLock(allowShrink: Boolean = false) {
		val el = elems?.viewpaneContent?.getHTMLElement() ?: return
		if (allowShrink) {
			el.style.minHeight = ""
			detailContentLockHeight = 0
		}
		window.requestAnimationFrame {
			// Second frame: wait for layout after visibility/display changes.
			window.requestAnimationFrame {
				val h = el.scrollHeight
				if (h > detailContentLockHeight) {
					detailContentLockHeight = h
				}
				if (detailContentLockHeight > 0) {
					el.style.minHeight = "${detailContentLockHeight}px"
				}
			}
		}
	}

	private fun setupDetailResize(handle: Div, viewpane: Div) {
		var dragging = false
		var startX = 0.0
		var startWidth = 0

		lateinit var onMove: (Event) -> Unit
		lateinit var onUp: (Event) -> Unit

		onMove = onMove@{ ev ->
			if (!dragging) return@onMove
			val me = ev as MouseEvent
			val dx = me.clientX - startX
			// Detail panel is on the right: drag left grows it, drag right shrinks it.
			applyDetailWidth((startWidth - dx).toInt())
		}

		onUp = onUp@{ _ ->
			if (!dragging) return@onUp
			dragging = false
			document.removeEventListener("mousemove", onMove)
			document.removeEventListener("mouseup", onUp)
			document.body?.style?.removeProperty("user-select")
			Storage.filterTableDetailWidth = detailWidth
		}

		handle.onEvent {
			mousedown = { me ->
				me.preventDefault()
				me.stopPropagation()
				dragging = true
				startX = me.clientX.toDouble()
				startWidth = viewpane.getHTMLElement()?.offsetWidth ?: detailWidth
				document.addEventListener("mousemove", onMove)
				document.addEventListener("mouseup", onUp)
				document.body?.style?.setProperty("user-select", "none")
			}
		}
	}

	private fun ftButton(text: String, icon: String? = null, vararg extra: String, onClick: (() -> Unit)? = null): Button =
		Button(text, icon = icon, classes = setOf("ft-btn") + extra.toSet()).apply {
			if (onClick != null) this.onClick { onClick() }
		}

	fun load() {
		val filterNameText = TextInput(classes = setOf("ft-control", "name")).apply {
			placeholder = "Filter name"
			onEvent {
				focus = { elems?.filterNameText?.removeCssClass("filter-name-error") }
				input = { refreshDirtyState() }
			}
		}

		val saveButton = ftButton("Save", "fas fa-cloud-upload-alt", "btn-primary-chip").apply {
			title = "Save the current filter preset"
		}
		saveButton.enableClickIf(writable) { saveFilter() }

		val deleteButton = ftButton("Delete", "fas fa-trash", "btn-primary-chip").apply {
			title = "Delete the loaded filter preset"
			enabled = false
			if (writable) onClick { deleteFilter() }
		}
		val loadButton = ftButton("Load", "fas fa-cloud-download-alt", "btn-primary-chip").apply {
			title = "Load a saved filter preset"
			onClick { showFilters() }
		}
		val exportButton = ftButton("Export", "fas fa-file-export", "btn-primary-chip").apply {
			title = "Export the loaded filter"
			enabled = false
			if (writable) onClick { exportFilter() }
		}

		val unsavedBadge = Span(classes = setOf("unsaved-badge")).apply {
			span(classes = setOf("unsaved-dot"))
			span("Unsaved changes")
			visible = false
		}

		val addButton = ftButton("Add filter", "fas fa-plus", "ft-btn-accent").apply {
			title = "Add a property range filter"
			onClick {
				try {
					FilterElem()
					this@FilterTable.scheduleLiveFilter()
				} catch (t: Throwable) {
					console.error("Failed to add filter", t)
					Toast.error(t.message ?: "Unknown error", "Could not add filter")
				}
			}
		}
		val columnsButton = ftButton("Columns", "fas fa-columns", "btn-primary-chip").apply {
			title = "Show / hide table columns"
			onClick { e ->
				e.stopPropagation()
				val anchor = e.currentTarget as? HTMLElement ?: return@onClick
				openColumnsMenu(anchor)
			}
		}

		val activeFilterer = filterer
		div(classes = setOf("ft-filters-section")) {
			div("Filters", classes = setOf("ft-section-title"))
			div(classes = setOf("filter-toolbar")) {
				if (activeFilterer != null) {
					div(classes = setOf("filters-load-save")) {
						add(filterNameText)
						add(loadButton)
						add(saveButton)
						add(deleteButton)
						if (activeFilterer.export != null) add(exportButton)
					}
				}
				add(addButton)
				add(unsavedBadge)
			}
		}

		val clearAll = Span("Clear all", classes = setOf("ft-clear-all")).apply {
			visible = false
			onClick {
				this@FilterTable.clearFilters()
				this@FilterTable.scheduleLiveFilter()
			}
		}
		val liveLine = Span(classes = setOf("ft-live-line")).apply {
			visible = false
		}
		val chipsRow = div(classes = setOf("ft-chips-row"))
		val chipsLeft = chipsRow.div(classes = setOf("ft-chips-left"))
		chipsLeft.add(clearAll)
		chipsRow.add(liveLine)
		chipsRow.div(classes = setOf("ft-chips-right")) {
			add(columnsButton)
		}
		val editors = div(classes = setOf("ft-editors"))

		val tableSectionDiv = div(classes = setOf("table-section"))
		val tableCard = tableSectionDiv.div(classes = setOf("ft-table-card"))
		val tableContainer = tableCard.div(classes = setOf("table-container")).apply {
			position = Position.RELATIVE
			tabindex = 0
			onEvent {
				// The row scroller is focusable. Arrow keydown would scroll it, then
				// keyup would also step the selection and redraw, so the two fought.
				keydown = { event ->
					when (event.key) {
						Keys.up, Keys.down -> if (!this@FilterTable.isTypingTarget(event)) {
							event.preventDefault()
							event.stopPropagation()
						}
					}
				}
				keyup = { event ->
					if (!this@FilterTable.isTypingTarget(event)) {
						when (event.key) {
							Keys.include -> this@FilterTable.processCurrent(ReverseCheck.State.Ignored)
							Keys.exclude -> this@FilterTable.processCurrent(ReverseCheck.State.Rejected)
							Keys.up -> {
								this@FilterTable.advanceDirection = -1
								this@FilterTable.advance(-1, clamp = true)
							}
							Keys.down -> {
								this@FilterTable.advanceDirection = 1
								this@FilterTable.advance(1, clamp = true)
							}
						}
						event.stopPropagation()
						event.preventDefault()
					}
				}
			}
		}

		val columns = mutableListOf<ColumnDefinition<DatumPointer>>()

		// Row number (reflects the current sort/filter order). Sorting on it uses the
		// natural (load) order, so ascending restores the original order and descending reverses it.
		columns.add(ColumnDefinition(
			"Number",
			formatter = Formatter.ROWNUM,
			field = numberColumnField,
			// Wide enough for the "Number" header (uppercase + sort arrow) to fit on one line.
			width = "120",
			headerSort = true,
			sorterFunction = { _, _, aRow, bRow, _, _, _ ->
				aRow.index.compareTo(bRow.index)
			}
		))

		columns.add(ColumnDefinition(
			datumLabel,
			formatterComponentFunction = { _, _, p ->
				val open = onOpenDatum
				val datum = this@FilterTable.data[p.i]
				if (open != null) {
					// Use the Link constructor (not the `link()` DSL): the DSL would append the
					// widget to `this@FilterTable`, so every formatter re-run (sort, tab re-show)
					// leaks another copy of the first cell below the table.
					Link(datum.id, classes = setOf("link", "datum-id")).apply {
						onClick { e ->
							e.stopPropagation()
							open(p.i, datum)
						}
					}
				} else {
					Span(datum.id, classes = setOf("datum-id"))
				}
			},
			field = idColumnField,
			minWidth = 220,
			headerSort = true,
			sorterFunction = { _, _, aRow, bRow, _, _, _ ->
				aRow.datum.id.compareTo(bRow.datum.id)
			}
		))

		for (propCol in dataPropsCols) {
			val formatter = PreprocessingDataPropertyFormatters[propCol]
			columns.add(ColumnDefinition(
				propCol.label,
				field = propCol.id,
				visible = isColumnVisible(propCol.id),
				formatterComponentFunction = { _, _, p ->
					Span(
						selectPropValue(propCol, data[p.i])?.let { formatter.formatter(it) } ?: "",
						classes = setOf("tabular-num")
					)
				},
				sorterFunction = { _, _, aRow, bRow, _, _, _ ->
					val aval = selectPropValue(propCol, aRow.datum)
					val bval = selectPropValue(propCol, bRow.datum)
					when {
						aval != null && bval != null -> aval.compareTo(bval)
						aval != null -> -1
						bval != null -> 1
						else -> 0
					}
				}
			))
		}

		if (excludedViews != null) {
			columns.add(ColumnDefinition(
				"Excluded Views",
				field = excludedViewsColumnField,
				visible = isColumnVisible(excludedViewsColumnField),
				minWidth = 120,
				formatterComponentFunction = { _, _, p ->
					val views = excludedViews.invoke(data[p.i]).orEmpty()
					Span(
						if (views.isEmpty()) "—" else views.joinToString(", "),
						classes = setOf("tabular-num", "ft-excluded-views") +
							if (views.isEmpty()) setOf("empty") else emptySet()
					)
				},
				sorterFunction = { _, _, aRow, bRow, _, _, _ ->
					val a = excludedViews.invoke(aRow.datum).orEmpty()
					val b = excludedViews.invoke(bRow.datum).orEmpty()
					when {
						a.size != b.size -> a.size.compareTo(b.size)
						else -> a.joinToString(",").compareTo(b.joinToString(","))
					}
				}
			))
		}

		columns.add(ColumnDefinition(
			"Status",
			formatterComponentFunction = { _, _, p ->
				val datum = data[p.i]
				val initialState = if (datum.id in excludedDatumIds) {
					ReverseCheck.State.Rejected
				} else {
					ReverseCheck.State.Ignored
				}
				Div(classes = setOf("status-cell")).apply {
					val label = Span(
						initialState.label,
						classes = setOf("status-chip") + if (initialState == ReverseCheck.State.Rejected) {
							setOf("excluded")
						} else {
							setOf("included")
						}
					)
					val check = ReverseCheck(initialState).apply {
						addCssClass("ft-status-check")
						this@FilterTable.excludedChecks[datum.id] = this
						onEvent {
							change = {
								this@FilterTable.updateExcluded(datum, state)
								label.content = state.label
								if (state == ReverseCheck.State.Rejected) {
									label.addCssClass("excluded")
									label.removeCssClass("included")
								} else {
									label.addCssClass("included")
									label.removeCssClass("excluded")
								}
								this@FilterTable.refreshDirtyState()
								this@FilterTable.refreshLiveLine()
							}
						}
					}
					add(check)
					add(label)
					label.onClick {
						check.state = if (check.state == ReverseCheck.State.Rejected) {
							ReverseCheck.State.Ignored
						} else {
							ReverseCheck.State.Rejected
						}
					}
				}
			},
			field = statusColumnField,
			visible = isColumnVisible(statusColumnField),
			headerSort = true,
			sorterFunction = { _, _, aRow, bRow, _, _, _ ->
				// Included (0) sorts before Excluded (1).
				val a = if (aRow.datum.id in excludedDatumIds) 1 else 0
				val b = if (bRow.datum.id in excludedDatumIds) 1 else 0
				a.compareTo(b)
			}
		))

		val columnsElem = tableContainer.div(classes = setOf("columns"))
		if (!detailOpen) columnsElem.addCssClass("detail-collapsed")

		// Table column: grid + footer (page size). Height is independent of the Detail panel.
		val tableMain = columnsElem.div(classes = setOf("ft-table-main"))

		val table = tableMain.tabulator(
			options = TabulatorOptions(
				layout = Layout.FITDATAFILL,
				columns = columns,
				pagination = PaginationMode.LOCAL,
				paginationSize = pageSize(),
				rowClick = { _, row ->
					if (!detailOpen) {
						detailOpen = true
						applyDetailOpenState()
					}
					rowClick(row)
				},
				dataSorted = { _, _ ->
					// Column sorts re-run formatters; KVision can park those nodes
					// as siblings of the real Tabulator chrome.
					scheduleOrphanScrub()
					// Tabulator builds a component for every row before this callback.
					// The initial publish already knows the order, so don't walk them again.
					if (!suppressOrderRead) {
						publishDisplayOrder()
					}
					// The ID column uses a custom header, so update its sort arrow too.
					updateIdSortIndicator()
				},
				renderComplete = {
					// Tabulator (re)built its DOM: initial build, redraw, or — crucially —
					// when the Table tab becomes visible again after a switch. Our custom
					// header search box + status-column menu live outside Tabulator's model,
					// so Tabulator wipes them on every rebuild. Re-inject them here so they
					// always come back. injectIdColumnSearch() is idempotent (it no-ops when
					// the input is already mounted), so this is cheap on repeated renders.
					// Only refit when the ID header was wiped — constant refits on setData/sort
					// are expensive and can chase layout. Missing search widget is a reliable
					// signal that Tabulator rebuilt the header DOM.
					val missingIdHeader = elems?.table?.getHTMLElement()
						?.querySelector(".ft-id-header") == null
					reinjectHeaderWidgets(refitColumns = missingIdHeader)
					scheduleOrphanScrub()
				}
			)
		)
		hookPageLoaded(table)

		val viewpaneContent = Div(classes = setOf("viewpane-content"))
		val includeButton = Button("Include", icon = "fas fa-check", classes = setOf("status-chip", "included", "ft-status-action")).apply {
			enabled = false
			title = "Include this row (${Keys.include})"
			if (writable) onClick { processCurrent(ReverseCheck.State.Ignored) }
		}
		val excludeButton = Button("Exclude", icon = "fas fa-times", classes = setOf("status-chip", "excluded", "ft-status-action")).apply {
			enabled = false
			title = "Exclude this row (${Keys.exclude})"
			if (writable) onClick { processCurrent(ReverseCheck.State.Rejected) }
		}
		val prevButton = ftButton("", "fas fa-chevron-up", "ft-icon-btn").apply {
			title = "Previous row (${Keys.up})"
			onClick { advanceDirection = -1; advance(-1) }
		}
		val nextButton = ftButton("", "fas fa-chevron-down", "ft-icon-btn").apply {
			title = "Next row (${Keys.down})"
			onClick { advanceDirection = 1; advance(1) }
		}
		val directionRadio = RadioGroup(options = listOf("next" to "Next", "prev" to "Previous")).apply {
			value = "next"
			visible = false
		}
		val detailSectionsButton = ftButton("", "fas fa-layer-group", "ft-icon-btn").apply {
			title = "Show / hide detail panels"
			visible = false
			onClick { e ->
				e.stopPropagation()
				val anchor = e.currentTarget as? HTMLElement ?: return@onClick
				openDetailSectionsMenu(anchor)
			}
		}
		val collapseButton = Button(
			"",
			icon = if (detailOpen) "fas fa-chevron-right" else "fas fa-chevron-left",
			classes = setOf("ft-icon-btn", "detail-collapse-btn")
		).apply {
			title = if (detailOpen) "Collapse detail" else "Expand detail"
			onClick {
				detailOpen = !detailOpen
				applyDetailOpenState()
			}
		}

		val detailResizeHandle = columnsElem.div(classes = setOf("ft-detail-resize-handle"))

		val viewpane = columnsElem.div(classes = setOf("viewpane")) {
			div(classes = setOf("viewpane-header")) {
				span("Detail", classes = setOf("viewpane-title"))
				div(classes = setOf("viewpane-header-actions")) {
					add(detailSectionsButton)
					add(collapseButton)
				}
			}
			if (this@FilterTable.filterer != null) {
				div(classes = setOf("controls")) {
					add(includeButton)
					add(excludeButton)
					div(classes = setOf("nav-buttons")) {
						add(prevButton)
						add(nextButton)
					}
				}
			}
			add(viewpaneContent)
		}
		setupDetailResize(detailResizeHandle, viewpane)

		columnsElem.div(classes = setOf("ft-detail-collapsed-bar")) {
			title = "Expand detail"
			button("", icon = "fas fa-chevron-left", classes = setOf("ft-icon-btn")).onClick {
				this@FilterTable.detailOpen = true
				this@FilterTable.applyDetailOpenState()
			}
			span("Detail", classes = setOf("ft-detail-collapsed-label"))
			onClick {
				this@FilterTable.detailOpen = true
				this@FilterTable.applyDetailOpenState()
			}
		}

		val prop = tableContainer.div().apply { position = Position.ABSOLUTE }

		elems = Elems(
			table, includeButton, excludeButton, directionRadio, viewpane, viewpaneContent,
			columnsElem, prop, chipsRow, chipsLeft, liveLine, editors, clearAll, unsavedBadge,
			filterNameText, deleteButton, exportButton, collapseButton, detailSectionsButton, detailResizeHandle
		)
		applyDetailWidth()
		injectPageNav()
		installShowScrubber()
		HyperGallery.scrubOrphanedDom()
		setViewNone()
		// One publish, after InclusionPropagation can supply a saved row order.
		// A second setData here used to build a Row for every micrograph, then throw it away.
		window.setTimeout({
			if (!rowsPublished) {
				update()
			}
			val host = getHTMLElement()
			val hidden = host == null || (host.clientWidth == 0 && host.clientHeight == 0)
			if (hidden) return@setTimeout
			// Already on screen: one layout pass. A hidden tab waits for the resize observer.
			pinTableBodyScroll()
			elems?.table?.jsTabulator?.let { tab ->
				tab.asDynamic().redraw(true)
			}
			reinjectHeaderWidgets(refitColumns = true)
			scheduleOrphanScrub()
		}, 0)
	}

	private fun tableBodyNeedsPin(): Boolean {
		if (filtersOnly) return false
		val js = elems?.table?.jsTabulator ?: return false
		return js.asDynamic().options.height != "100%"
	}

	/**
	 * Give Tabulator a real height so the column header and page bar stay put
	 * and only the row area scrolls. Skipped until the Table tab has a laid-out
	 * height; a percentage height with no parent size collapses the body.
	 * Block views and session pages supply that height; other hosts keep the old layout.
	 */
	private fun pinTableBodyScroll(): Boolean {
		if (filtersOnly) return false
		val host = getHTMLElement() ?: return false
		if (host.closest(".block-page-view") == null) return false
		val el = elems?.table?.getHTMLElement() ?: return false
		if (el.clientHeight <= 0) return false
		val js = elems?.table?.jsTabulator ?: return false
		val options = js.asDynamic().options
		if (options.height != "100%") {
			// setHeight redraws and wipes custom header widgets; callers re-inject.
			js.asDynamic().setHeight("100%")
			return true
		}
		js.asDynamic().rowManager?.adjustTableSize()
		return false
	}

	/**
	 * When the Table tab is hidden then shown again, KVision can re-insert cell
	 * formatters outside the grid — scrub once the host has a non-zero size again.
	 */
	private fun installShowScrubber() {
		val host = getHTMLElement() ?: return
		var wasHidden = host.clientWidth == 0 && host.clientHeight == 0
		ResizeObserver { entries ->
			val entry = entries.firstOrNull() ?: return@ResizeObserver
			val hidden = entry.contentRect.width == 0.0 && entry.contentRect.height == 0.0
			if (hidden) {
				wasHidden = true
			} else if (wasHidden) {
				wasHidden = false
				// Realign header vs. body columns: when the table is first built while
				// hidden (e.g. inside a lazy tab) Tabulator sizes columns against a
				// zero-width container, so once shown the header and rows can be out of
				// sync. One redraw after layout. redraw(true) reinitializes every row,
				// so a second pass is not worth the wait on a large catalog.
				window.requestAnimationFrame {
					pinTableBodyScroll()
					elems?.table?.jsTabulator?.let { it.asDynamic().redraw(true) }
					reinjectHeaderWidgets(refitColumns = true)
					scheduleOrphanScrub()
				}
			} else if (tableBodyNeedsPin()) {
				// First layout after the tab pane gets a height. setHeight redraws.
				if (pinTableBodyScroll()) {
					reinjectHeaderWidgets(refitColumns = true)
					scheduleOrphanScrub()
				}
			}
		}.observe(host)
	}

	fun update(changed: T? = null) {
		if (!rowsPublished) {
			rowsPublished = true
			updateFilter(filterElems.map { it.makeFilter() })
			return
		}
		if (changed != null && tryIncrementalLiveUpdate(changed)) {
			return
		}
		updateFilter(filterElems.map { it.makeFilter() })
	}

	/**
	 * One new or replaced preprocessing item. Avoid [updateFilter]'s full sort + Tabulator
	 * setData, which is O(n log n) on catalogs the backend already warned can be huge.
	 */
	private fun tryIncrementalLiveUpdate(changed: T): Boolean {
		val elems = elems ?: return false
		val jsTab = elems.table.jsTabulator ?: return false
		val index = data.indexOfFirst { it.id == changed.id }
		if (index < 0) {
			return false
		}

		val size = data.size
		val isAppend = size == lastPublishedSize + 1 && index == data.lastIndex
		val isReplace = size == lastPublishedSize
		if (!isAppend && !isReplace) {
			return false
		}

		if (isReplace) {
			val rows = jsTab.asDynamic().getRows("visible")
			val n = rows.length as Int
			for (i in 0 until n) {
				val row = rows[i]
				val ptr = try {
					toKotlinObj(row.getData(), DatumPointer::class)
				} catch (_: Throwable) {
					continue
				}
				if (ptr.i == index) {
					row.reformat()
					break
				}
			}
			return true
		}

		val pair = changed to index
		if (filterElems.any { !it.makeFilter()(pair) }) {
			lastPublishedSize = size
			return true
		}
		if (idQuery.isNotEmpty() && idQuery !in changed.id) {
			lastPublishedSize = size
			return true
		}

		val sorters = jsTab.asDynamic().getSorters()
		val sorterCount = (sorters?.length as? Int) ?: 0
		if (sorterCount > 0) {
			return false
		}

		val addToTop = preferredDisplayOrder.isNullOrEmpty()
		jsTab.asDynamic().addData(arrayOf(DatumPointer(index)), addToTop)
		lastPublishedSize = size
		lastMatchedCount += 1
		lastMatchedIds = if (addToTop) {
			listOf(changed.id) + lastMatchedIds
		} else {
			lastMatchedIds + changed.id
		}
		refreshChipsBar()
		publishDisplayOrder(lastMatchedIds)
		refreshPageNav()
		return true
	}

	private fun setViewNone() {
		val elems = elems ?: return
		detailContentLockHeight = 0
		elems.viewpaneContent.getHTMLElement()?.style?.minHeight = ""
		elems.viewpaneContent.removeAll()
		elems.viewpaneContent.div(classes = setOf("empty")) {
			content = "Select a row to preview"
		}
		refreshDetailSectionsButton()
	}

	private val RowComponent.index: Int
		get() = toKotlinObj(getData(), DatumPointer::class).i

	private val RowComponent.datum: T
		get() = data[index]

	private fun rowClick(row: RowComponent) {
		val elems = elems ?: return
		if (currentRow === row) return
		currentRow?.let { elems.table.deselectRow(it) }
		row.select()
		currentRow = row
		setView(row.index)
	}

	private fun setView(index: Int) {
		val elems = elems ?: return
		lockDetailContentHeight()
		elems.viewpaneContent.removeAll()
		showDetail(elems.viewpaneContent, index, data[index])
		// Don't remeasure/shrink here — grow-only lock keeps Detail size stable across rows.
		applyDetailSectionVisibility(remeasureHeight = false)
		applyDetailWidth()
		refreshDetailContentHeightLock(allowShrink = false)
		elems.includeButton.enabled = writable
		elems.excludeButton.enabled = writable
	}

	private fun processCurrent(state: ReverseCheck.State) {
		val currentRow = currentRow ?: return
		excludedChecks[currentRow.datum.id]?.state = state
		advance(advanceDirection)
	}

	/** Arrow keys in the page bar and the ID search move the caret, not the selection. */
	private fun isTypingTarget(event: KeyboardEvent): Boolean {
		val el = event.target as? HTMLElement ?: return false
		val tag = el.tagName
		return tag == "INPUT" || tag == "TEXTAREA" || tag == "SELECT" || el.isContentEditable
	}

	private fun advance(deltaIndex: Int, clamp: Boolean = false) {
		val elems = elems ?: return
		val currentRow = currentRow ?: return
		val nextIndex = currentRow.getPosition(true).toInt() + deltaIndex
		val nextRow = elems.table.jsTabulator?.getRowFromPosition(nextIndex, true).falseToNull()
			?: run {
				// Arrow keys stop on the first and last row so the selection
				// stays put and the opposite arrow still has a row to move.
				if (clamp) return
				this.currentRow = null
				elems.table.deselectRow(currentRow)
				setViewHurray()
				return
			}
		val state = pagingState()
		val nextPage = if (state.pageSize <= 0) state.page else (nextIndex / state.pageSize) + 1
		if (state.pageSize > 0 && nextPage != state.page) {
			// Changing page has to redraw. Same-page pageTo() also redraws and
			// resets the row scroll to the top, which fought the arrow keys.
			nextRow.pageTo().then {
				rowClick(nextRow)
				if (deltaIndex < 0) scrollRowToEdge(nextRow, "bottom")
			}
		} else {
			rowClick(nextRow)
			keepRowInView(nextRow, deltaIndex)
		}
	}

	/** Nudge the row scroller so the selection stays on screen, without a redraw. */
	private fun keepRowInView(row: RowComponent, delta: Int) {
		val holder = rowHolder() ?: return
		val rowEl = row.getElement() as? HTMLElement
		if (rowEl != null && holder.contains(rowEl) && rowEl.offsetHeight > 0) {
			val rowRect = rowEl.getBoundingClientRect()
			val holderRect = holder.getBoundingClientRect()
			if (rowRect.top < holderRect.top) {
				holder.scrollTop -= holderRect.top - rowRect.top
			} else if (rowRect.bottom > holderRect.bottom) {
				holder.scrollTop += rowRect.bottom - holderRect.bottom
			}
			return
		}
		scrollRowToEdge(row, if (delta < 0) "top" else "bottom")
	}

	private fun scrollRowToEdge(row: RowComponent, position: String) {
		val js = elems?.table?.jsTabulator ?: return
		val internal = row.asDynamic()._row
		if (internal == null || internal == undefined) return
		js.asDynamic().rowManager.scrollToRow(internal, position, false)
	}

	private fun rowHolder(): HTMLElement? =
		elems?.table?.getHTMLElement()?.querySelector(".tabulator-tableHolder") as? HTMLElement

	private fun updateExcluded(datum: T, state: ReverseCheck.State) {
		when (state) {
			ReverseCheck.State.Ignored -> excludedDatumIds.remove(datum.id)
			ReverseCheck.State.Rejected -> excludedDatumIds.add(datum.id)
		}
		notifyExcludedChanged(changedId = datum.id)
	}

	private fun setMatchingStatus(state: ReverseCheck.State) {
		for (id in lastMatchedIds) {
			when (state) {
				ReverseCheck.State.Ignored -> excludedDatumIds.remove(id)
				ReverseCheck.State.Rejected -> excludedDatumIds.add(id)
			}
			excludedChecks[id]?.state = state
		}
		notifyExcludedChanged()
		refreshDirtyState()
		update()
	}

	private fun invertMatchingStatus() {
		for (id in lastMatchedIds) {
			val newState = if (id in excludedDatumIds) ReverseCheck.State.Ignored else ReverseCheck.State.Rejected
			when (newState) {
				ReverseCheck.State.Ignored -> excludedDatumIds.remove(id)
				ReverseCheck.State.Rejected -> excludedDatumIds.add(id)
			}
			excludedChecks[id]?.state = newState
		}
		notifyExcludedChanged()
		refreshDirtyState()
		update()
	}

	/**
	 * Page X of N, the row range on that page, and a jump-to-row field.
	 * Nodes are created once and moved back into `.tabulator-footer` after redraws
	 * so a half-typed page number keeps focus.
	 */
	private data class PageNavElems(
		val root: HTMLElement,
		val pageInput: HTMLInputElement,
		val pageMax: HTMLElement,
		val rowRange: HTMLElement,
		val rowInput: HTMLInputElement,
		val first: HTMLButtonElement,
		val prev: HTMLButtonElement,
		val next: HTMLButtonElement,
		val last: HTMLButtonElement,
	)

	/** What the table is paging right now. Empty catalogs report zeros, not Tabulator's max of 1. */
	private data class PagingState(
		val page: Int,
		val max: Int,
		val pageSize: Int,
		val count: Int,
	)

	private fun hookPageLoaded(table: Tabulator<DatumPointer>) {
		if (pageLoadedHooked) return
		val js = table.jsTabulator ?: return
		pageLoadedHooked = true
		js.asDynamic().options.pageLoaded = { _: dynamic ->
			refreshPageNav()
		}
	}

	private fun pagingState(): PagingState {
		val js = elems?.table?.jsTabulator ?: return PagingState(0, 0, 0, 0)
		val count = dynInt(js.asDynamic().getDataCount("active")) ?: 0
		if (count <= 0) return PagingState(0, 0, 0, 0)
		val page = dynInt(js.asDynamic().getPage()) ?: 1
		val max = dynInt(js.asDynamic().getPageMax()) ?: 1
		val pageSize = dynInt(js.asDynamic().getPageSize()) ?: 0
		if (pageSize <= 0) return PagingState(0, 0, 0, 0)
		return PagingState(page.coerceAtLeast(1), max.coerceAtLeast(1), pageSize, count)
	}

	private fun dynInt(value: dynamic): Int? {
		if (value == null || value == undefined || value == false) return null
		val n = value as? Number ?: return null
		return n.toInt()
	}

	private fun hasActiveQuery(): Boolean =
		filterElems.isNotEmpty() || idQuery.isNotEmpty()

	/** Thousands separators so "2400" reads as "2,400" in the footer labels. */
	private fun formatGrouped(n: Int): String {
		val digits = kotlin.math.abs(n).toString()
		val grouped = digits.reversed().chunked(3).joinToString(",").reversed()
		return if (n < 0) "-$grouped" else grouped
	}

	private fun showPage(page: Int) {
		val state = pagingState()
		if (state.count <= 0) {
			refreshPageNav()
			return
		}
		val target = page.coerceIn(1, state.max)
		if (target == state.page) {
			refreshPageNav()
			return
		}
		elems?.table?.jsTabulator?.asDynamic()?.setPage(target)
	}

	/**
	 * [rowNumber] is the 1-based Number column (position in the current sort and filter).
	 * Tabulator's position API is 0-based over those same active rows.
	 */
	private fun goToDisplayRow(rowNumber: Int) {
		val elems = elems ?: return
		val js = elems.table.jsTabulator ?: return
		val row = js.getRowFromPosition(rowNumber - 1, true).falseToNull() ?: return
		if (!detailOpen) {
			detailOpen = true
			applyDetailOpenState()
		}
		row.pageTo().then { rowClick(row) }
	}

	private fun commitPageInput() {
		val input = pageNav?.pageInput ?: return
		val state = pagingState()
		if (state.count <= 0) {
			input.value = "0"
			return
		}
		val parsed = input.value.trim().replace(",", "").toIntOrNull()
		if (parsed == null) {
			input.value = state.page.toString()
			return
		}
		val target = parsed.coerceIn(1, state.max)
		input.value = target.toString()
		showPage(target)
	}

	private fun syncPageInput() {
		val input = pageNav?.pageInput ?: return
		val state = pagingState()
		input.value = if (state.count <= 0) "0" else state.page.toString()
	}

	private fun commitRowInput() {
		val input = pageNav?.rowInput ?: return
		val state = pagingState()
		val raw = input.value.trim().replace(",", "")
		if (raw.isEmpty()) return
		val parsed = raw.toIntOrNull()
		if (parsed == null || state.count <= 0) {
			input.value = lastGoToRow?.toString().orEmpty()
			return
		}
		val target = parsed.coerceIn(1, state.count)
		val snapshot = (input.getAttribute("data-nav-snapshot") ?: "")
			.trim()
			.replace(",", "")
			.toIntOrNull()
			?.coerceIn(1, state.count)
		input.value = target.toString()
		input.setAttribute("data-nav-snapshot", input.value)
		lastGoToRow = target
		// Blur after a jump would otherwise call pageTo again and redraw the grid.
		if (snapshot == target) return
		goToDisplayRow(target)
	}

	private fun navInput(ariaLabel: String, extraClass: String, commit: () -> Unit, revert: () -> Unit, suppress: () -> Boolean, setSuppress: (Boolean) -> Unit): HTMLInputElement {
		val input = document.createElement("input") as HTMLInputElement
		input.type = "text"
		input.className = "ft-control $extraClass"
		input.setAttribute("inputmode", "numeric")
		input.setAttribute("autocomplete", "off")
		input.setAttribute("aria-label", ariaLabel)
		input.addEventListener("focus", {
			input.setAttribute("data-nav-snapshot", input.value)
		})
		input.addEventListener("keydown", { e ->
			val ke = e as KeyboardEvent
			when (ke.key) {
				"Enter" -> {
					ke.preventDefault()
					commit()
				}
				"Escape" -> {
					ke.preventDefault()
					setSuppress(true)
					revert()
					input.blur()
				}
			}
		})
		input.addEventListener("blur", {
			if (suppress()) {
				setSuppress(false)
				return@addEventListener
			}
			commit()
		})
		return input
	}

	private fun pageButton(icon: String, label: String, onClick: () -> Unit): HTMLButtonElement {
		val btn = document.createElement("button") as HTMLButtonElement
		btn.type = "button"
		btn.className = "ft-page-btn"
		btn.title = label
		btn.setAttribute("aria-label", label)
		btn.innerHTML = "<i class=\"fas $icon\" aria-hidden=\"true\"></i>"
		btn.addEventListener("click", { e ->
			e.preventDefault()
			onClick()
		})
		return btn
	}

	private fun createPageNav(): PageNavElems {
		val root = document.createElement("div") as HTMLElement
		root.className = "ft-page-nav"
		val stop: (Event) -> Unit = { e -> e.stopPropagation() }
		root.addEventListener("click", stop)
		root.addEventListener("mousedown", stop)
		root.addEventListener("keydown", stop)
		root.addEventListener("keyup", stop)

		val pages = document.createElement("div") as HTMLElement
		pages.className = "ft-page-cluster"
		val first = pageButton("fa-step-backward", "First page") { showPage(1) }
		val prev = pageButton("fa-angle-left", "Previous page") {
			val state = pagingState()
			if (state.count > 0) showPage(state.page - 1)
		}
		val pageInput = navInput(
			ariaLabel = "Page number",
			extraClass = "ft-page-input",
			commit = { commitPageInput() },
			revert = { syncPageInput() },
			suppress = { suppressPageCommit },
			setSuppress = { suppressPageCommit = it },
		)
		val ofLabel = document.createElement("span") as HTMLElement
		ofLabel.className = "ft-page-of"
		ofLabel.textContent = "of"
		val pageMax = document.createElement("span") as HTMLElement
		pageMax.className = "ft-page-max"
		val next = pageButton("fa-angle-right", "Next page") {
			val state = pagingState()
			if (state.count > 0) showPage(state.page + 1)
		}
		val last = pageButton("fa-step-forward", "Last page") {
			val state = pagingState()
			if (state.count > 0) showPage(state.max)
		}
		val pageWord = document.createElement("span") as HTMLElement
		pageWord.textContent = "Page"
		pages.appendChild(first)
		pages.appendChild(prev)
		pages.appendChild(pageWord)
		pages.appendChild(pageInput)
		pages.appendChild(ofLabel)
		pages.appendChild(pageMax)
		pages.appendChild(next)
		pages.appendChild(last)

		val rowRange = document.createElement("span") as HTMLElement
		rowRange.className = "ft-page-range"
		rowRange.setAttribute("aria-live", "polite")

		val goto = document.createElement("label") as HTMLElement
		goto.className = "ft-page-goto"
		val gotoWord = document.createElement("span") as HTMLElement
		gotoWord.textContent = "Go to row"
		val rowInput = navInput(
			ariaLabel = "Row number",
			extraClass = "ft-row-input",
			commit = { commitRowInput() },
			revert = { pageNav?.rowInput?.let { field -> field.value = lastGoToRow?.toString().orEmpty() } },
			suppress = { suppressRowCommit },
			setSuppress = { suppressRowCommit = it },
		)
		goto.appendChild(gotoWord)
		goto.appendChild(rowInput)

		val sizeWrap = document.createElement("label") as HTMLElement
		sizeWrap.className = "ft-page-size-wrap"
		val sizeLabel = document.createElement("span") as HTMLElement
		sizeLabel.className = "ft-page-size-label"
		sizeLabel.textContent = "Show"
		val sizeSelect = document.createElement("select") as HTMLSelectElement
		sizeSelect.className = "ft-control ft-page-size"
		sizeSelect.setAttribute("aria-label", "Rows per page")
		val selectedSize = pageSize()
		for (n in pageSizeChoices) {
			val opt = document.createElement("option") as HTMLOptionElement
			opt.value = n.toString()
			opt.textContent = "$n / page"
			opt.selected = n == selectedSize
			sizeSelect.appendChild(opt)
		}
		sizeSelect.addEventListener("change", {
			val n = sizeSelect.value.toIntOrNull() ?: return@addEventListener
			if (n !in pageSizeChoices) return@addEventListener
			Storage.filterTableRows = n
			elems?.table?.setPageSize(n)
		})
		sizeWrap.appendChild(sizeLabel)
		sizeWrap.appendChild(sizeSelect)

		root.appendChild(pages)
		root.appendChild(rowRange)
		root.appendChild(goto)
		root.appendChild(sizeWrap)
		return PageNavElems(root, pageInput, pageMax, rowRange, rowInput, first, prev, next, last)
	}

	private fun injectPageNav() {
		elems?.table?.let { hookPageLoaded(it) }
		val footer = elems?.table?.getHTMLElement()
			?.querySelector(".tabulator-footer") as? HTMLElement ?: return
		val nav = pageNav ?: createPageNav().also { pageNav = it }
		if (nav.root.parentElement !== footer) {
			footer.appendChild(nav.root)
		}
		refreshPageNav()
	}

	private fun refreshPageNav() {
		val nav = pageNav ?: return
		val state = pagingState()
		val empty = state.count <= 0
		val filtered = hasActiveQuery()
		if (document.activeElement !== nav.pageInput) {
			nav.pageInput.value = if (empty) "0" else state.page.toString()
		}
		nav.pageMax.textContent = formatGrouped(if (empty) 0 else state.max)
		nav.rowRange.textContent = if (empty) {
			if (filtered) "Rows 0 of 0 matching" else "Rows 0 of 0"
		} else {
			val start = (state.page - 1) * state.pageSize + 1
			val end = minOf(state.page * state.pageSize, state.count)
			val suffix = if (filtered) " matching" else ""
			"Rows ${formatGrouped(start)}–${formatGrouped(end)} of ${formatGrouped(state.count)}$suffix"
		}
		val atStart = empty || state.page <= 1
		val atEnd = empty || state.page >= state.max
		nav.first.disabled = atStart
		nav.prev.disabled = atStart
		nav.next.disabled = atEnd
		nav.last.disabled = atEnd
		nav.pageInput.disabled = empty
		nav.rowInput.disabled = empty
	}

	/**
	 * Custom header widgets are not part of Tabulator's column model, so every
	 * redraw wipes them. Re-inject, then optionally re-fit column widths so the
	 * header boxes (now containing search / menus) stay locked to body cells.
	 */
	private fun reinjectHeaderWidgets(refitColumns: Boolean = false) {
		injectStatusColumnMenu()
		injectIdColumnSearch()
		// Footer is rebuilt with the header on redraw / setData / page-size changes.
		injectPageNav()
		if (refitColumns) scheduleColumnRefit()
	}

	private var columnRefitScheduled = false
	private var columnRefitRunning = false

	private fun scheduleColumnRefit() {
		if (columnRefitScheduled || columnRefitRunning) return
		columnRefitScheduled = true
		window.requestAnimationFrame {
			columnRefitScheduled = false
			refitColumnWidths()
		}
	}

	/**
	 * Recompute column widths from the current header + cell content without a
	 * full redraw (which would wipe custom header widgets again).
	 */
	private fun refitColumnWidths() {
		if (columnRefitRunning) return
		val tab = elems?.table?.jsTabulator ?: return
		val cols = tab.asDynamic().columnManager?.columnsByIndex ?: return
		val length = cols.length as? Int ?: return
		columnRefitRunning = true
		try {
			for (i in 0 until length) {
				val col = cols[i] ?: continue
				// Skip hidden columns — reinitializeWidth on them is wasted work.
				if (col.visible == false) continue
				col.reinitializeWidth()
			}
		} finally {
			columnRefitRunning = false
		}
	}

	private fun injectStatusColumnMenu() {
		val jsTab = elems?.table?.jsTabulator ?: return
		val col = jsTab.asDynamic().getColumn(statusColumnField) ?: return
		val headerEl = col.getElement()
		if (headerEl == null || headerEl == undefined) return
		val el = headerEl.unsafeCast<HTMLElement>()
		el.querySelector(".exclude-column-toggle-wrap")?.let { it.parentNode?.removeChild(it) }
		// Inject into the content holder (not the bare col) so the button stays inside the
		// visible header: the tall (72px) header + `.tabulator-col-content { min-height: 100% }`
		// would otherwise push a col-level sibling below the header, hiding it.
		val host = (el.querySelector(".tabulator-col-content") as? HTMLElement) ?: el
		val wrap = document.createElement("span") as HTMLElement
		wrap.className = "exclude-column-toggle-wrap"
		val btn = document.createElement("button") as HTMLElement
		btn.setAttribute("type", "button")
		btn.className = "exclude-column-toggle-btn"
		btn.setAttribute("title", "Status actions")
		btn.innerHTML = "<i class=\"fas fa-ellipsis-v\" aria-hidden=\"true\"></i>"
		btn.addEventListener("click", { event ->
			event.stopPropagation()
			val matched = lastMatchedIds.size
			RowActionsMenu.toggle(btn, listOf(
				RowActionsMenu.Item(
					"Exclude all matching ($matched)", "fas fa-ban",
					enabled = writable && matched > 0,
					onClick = { setMatchingStatus(ReverseCheck.State.Rejected) }
				),
				RowActionsMenu.Item(
					"Include all matching ($matched)", "fas fa-check-circle",
					enabled = writable && matched > 0,
					onClick = { setMatchingStatus(ReverseCheck.State.Ignored) }
				),
				RowActionsMenu.Item(
					"Invert selection ($matched)", "fas fa-exchange-alt",
					enabled = writable && matched > 0,
					onClick = { invertMatchingStatus() }
				)
			))
		})
		wrap.appendChild(btn)
		host.appendChild(wrap)
	}

	/** Lazily create the persistent raw search input (kept across header rebuilds). */
	private fun idSearchInput(): HTMLInputElement {
		idSearchInputEl?.let { return it }
		val input = document.createElement("input") as HTMLInputElement
		input.type = "text"
		input.className = "ft-control ft-id-header-search"
		input.placeholder = "Search ${datumLabel.lowercase()} ID…"
		input.value = idQuery
		val stop: (Event) -> Unit = { e -> e.stopPropagation() }
		input.addEventListener("click", stop)
		input.addEventListener("mousedown", stop)
		input.addEventListener("input", {
			idQuery = input.value.trim()
			scheduleLiveFilter()
		})
		idSearchInputEl = input
		return input
	}

	private fun injectIdColumnSearch() {
		elems ?: return
		val jsTab = elems?.table?.jsTabulator ?: return
		var col = jsTab.asDynamic().getColumn(idColumnField)
		if (col == null || col == undefined) {
			val cols = jsTab.asDynamic().getColumns()
			col = cols?.get(0)
		}
		if (col == null || col == undefined) return
		val headerEl = col.getElement()
		if (headerEl == null || headerEl == undefined) return
		val el = headerEl.unsafeCast<HTMLElement>()

		// Prefer injecting into the content holder so Tabulator sizes the header correctly.
		val host = (el.querySelector(".tabulator-col-content") as? HTMLElement) ?: el

		val input = idSearchInput()

		// If our wrap is already present in this header and holds our input, leave it be.
		// Rebuilding on every filter/render pass would drop focus/caret mid-search, and
		// resetting input.value would strip a trailing space the user just typed.
		val existing = el.querySelector(".ft-id-header") as? HTMLElement
		if (existing != null && existing.contains(input)) {
			return
		}
		existing?.parentNode?.removeChild(existing)

		// (Re)mounting a fresh wrap: sync the input to the current query.
		input.value = idQuery

		val wrap = document.createElement("div") as HTMLElement
		wrap.className = "ft-id-header"
		// NOTE: don't stop propagation on the whole wrap — the title must let clicks reach
		// Tabulator's header so the column stays sortable. Only the search box swallows clicks.
		val stop: (Event) -> Unit = { e -> e.stopPropagation() }

		val title = document.createElement("div") as HTMLElement
		title.className = "ft-id-header-title"
		val titleText = document.createElement("span") as HTMLElement
		titleText.className = "ft-id-header-title-text"
		titleText.textContent = datumLabel
		val sortArrow = document.createElement("span") as HTMLElement
		sortArrow.className = "ft-id-header-sort"
		sortArrow.setAttribute("aria-hidden", "true")
		title.appendChild(titleText)
		title.appendChild(sortArrow)

		val searchBox = document.createElement("div") as HTMLElement
		searchBox.className = "ft-id-header-search-box"
		searchBox.addEventListener("click", stop)
		searchBox.addEventListener("mousedown", stop)

		val icon = document.createElement("span") as HTMLElement
		icon.className = "search-icon"
		icon.innerHTML = "<i class=\"fas fa-search\" aria-hidden=\"true\"></i>"

		searchBox.appendChild(icon)
		searchBox.appendChild(input)
		wrap.appendChild(title)
		wrap.appendChild(searchBox)

		(host.querySelector(".tabulator-col-title") as? HTMLElement)?.style?.display = "none"
		(host.querySelector(".tabulator-col-title-holder") as? HTMLElement)?.style?.display = "none"
		host.appendChild(wrap)
		updateIdSortIndicator()
	}

	/** Current sort direction for the ID column ("asc"/"desc"), or null when unsorted. */
	private fun currentIdSortDir(): String? {
		val tab = elems?.table?.jsTabulator ?: return null
		val sorters = tab.asDynamic().getSorters() ?: return null
		val length = sorters.length as? Int ?: return null
		for (i in 0 until length) {
			val sorter = sorters[i] ?: continue
			val field = sorter.field as? String
			if (field == idColumnField) {
				return sorter.dir as? String
			}
		}
		return null
	}

	/**
	 * The ID column hides Tabulator's native title/sorter (we inject our own header), so
	 * reflect the current sort direction with a custom arrow in the injected title.
	 */
	private fun updateIdSortIndicator() {
		val headerWrap = elems?.table?.getHTMLElement()
			?.querySelector(".ft-id-header") as? HTMLElement ?: return
		val arrow = headerWrap.querySelector(".ft-id-header-sort") as? HTMLElement ?: return
		when (currentIdSortDir()) {
			"asc" -> {
				arrow.innerHTML = "<i class=\"fas fa-sort-up\"></i>"
				arrow.classList.add("active")
			}
			"desc" -> {
				arrow.innerHTML = "<i class=\"fas fa-sort-down\"></i>"
				arrow.classList.add("active")
			}
			else -> {
				// Unsorted: faint dual-arrow hint that the column is sortable.
				arrow.innerHTML = "<i class=\"fas fa-sort\"></i>"
				arrow.classList.remove("active")
			}
		}
	}

	private fun setViewHurray() {
		val elems = elems ?: return
		elems.includeButton.enabled = false
		elems.excludeButton.enabled = false
		elems.viewpaneContent.removeAll()
		elems.viewpaneContent.div(classes = setOf("hurray")) {
			div(classes = setOf("empty")) { content = "You've reached the end of the list." }
			div(classes = setOf("empty", "hurray-cta")) { content = "Don't forget to save your filter." }
		}
		refreshDetailSectionsButton()
	}

	private fun updateFilter(filters: List<(Pair<T, Int>) -> Boolean>) {
		val elems = elems ?: return
		var filtered = data.zip(data.indices)
		for (filter in filters) filtered = filtered.filter(filter)
		if (idQuery.isNotEmpty()) {
			filtered = filtered.filter { (datum, _) -> idQuery in datum.id }
		}
		val preferred = preferredDisplayOrder
		filtered = if (preferred != null && preferred.isNotEmpty()) {
			val rank = preferred.withIndex().associate { (i, id) -> id to i }
			filtered.sortedWith(
				compareBy<Pair<T, Int>> { rank[it.first.id] ?: Int.MAX_VALUE }
					.thenByDescending { it.first.timestamp }
			)
		} else {
			filtered.sortedByDescending { (datum, _) -> datum.timestamp }
		}
		val pointers = Array(filtered.size) { DatumPointer(0) }
		val ids = ArrayList<String>(filtered.size)
		filtered.forEachIndexed { index, (datum, dataIndex) ->
			pointers[index] = DatumPointer(dataIndex)
			ids.add(datum.id)
		}
		lastMatchedCount = ids.size
		lastMatchedIds = ids
		lastPublishedSize = data.size
		suppressOrderRead = true
		try {
			elems.table.setData(pointers)
		} finally {
			suppressOrderRead = false
		}
		scheduleOrphanScrub()
		refreshDirtyState()
		refreshChipsBar()
		elems.prop.top = (elems.table.getHTMLElement()?.clientHeight ?: 100).px
		window.setTimeout({
			reinjectHeaderWidgets(refitColumns = true)
			HyperGallery.scrubOrphanedDom()
			scheduleOrphanScrub()
			publishDisplayOrder(ids)
		}, 0)
	}

	/** Publish the current Table row order (Tabulator active rows, or [knownIds]). */
	private fun publishDisplayOrder(knownIds: List<String>? = null) {
		val ids = knownIds ?: readActiveDisplayOrder() ?: return
		if (ids == preferredDisplayOrder) return
		preferredDisplayOrder = ids
		onDisplayOrderChanged?.invoke(ids)
		// Sorting / setData can leave formatter DOM outside cells; scrub after publish.
		scheduleOrphanScrub()
	}

	private fun readActiveDisplayOrder(): List<String>? {
		val tab = elems?.table?.jsTabulator ?: return null
		val rowsDyn = tab.asDynamic().getRows("active") ?: return null
		val length = rowsDyn.length as? Int ?: return null
		val ids = ArrayList<String>(length)
		for (i in 0 until length) {
			val row = rowsDyn[i] as? RowComponent ?: continue
			val id = data.getOrNull(row.index)?.id ?: continue
			ids.add(id)
		}
		return ids.takeIf { it.isNotEmpty() }
	}

	private var orphanScrubPending = false

	/**
	 * KVision Tabulator can leave formatter components (e.g. datum ID links) as direct
	 * children of the table root or beside it — they show up as a line of IDs under the grid.
	 * Scrub immediately and again after the browser paints (formatters often insert async).
	 */
	private fun scheduleOrphanScrub() {
		scrubOrphanedTabulatorNodes()
		if (orphanScrubPending) return
		orphanScrubPending = true
		window.requestAnimationFrame {
			window.setTimeout({
				orphanScrubPending = false
				scrubOrphanedTabulatorNodes()
			}, 0)
		}
	}

	/** KVision Tabulator can leave formatter components as direct children of the table root. */
	private fun scrubOrphanedTabulatorNodes() {
		val tableEl = elems?.table?.getHTMLElement() ?: return
		fun scrubChildren(parent: HTMLElement, keepIf: (HTMLElement) -> Boolean) {
			val toRemove = mutableListOf<HTMLElement>()
			val children = parent.children
			for (i in 0 until children.length) {
				val el = children.item(i) as? HTMLElement ?: continue
				if (!keepIf(el)) toRemove.add(el)
			}
			toRemove.forEach { it.remove() }
		}
		scrubChildren(tableEl) { el ->
			el.classList.contains("tabulator-header") ||
				el.classList.contains("tabulator-tableHolder") ||
				el.classList.contains("tabulator-footer") ||
				el.classList.contains("tabulator-alert") ||
				el.classList.contains("tabulator-loader")
		}
		// Formatters sometimes land as siblings of the `.tabulator` root under `.ft-table-main`.
		val main = tableEl.parentElement as? HTMLElement
		if (main != null && main.classList.contains("ft-table-main")) {
			scrubChildren(main) { el ->
				el === tableEl || el.classList.contains("tabulator")
			}
		}
	}

	private fun clearFilters() {
		filterElems.toList().forEach { it.remove() }
	}

	private val toastOptions = ToastOptions(
		positionClass = ToastPosition.TOPLEFT,
		showMethod = ToastMethod.SLIDEDOWN,
		hideMethod = ToastMethod.SLIDEUP
	)

	private fun makeFilter(): PreprocessingFilter? {
		val elems = elems ?: return null
		val name = elems.filterNameText.value ?: ""
		if (name.isBlank() || name == NoneFilterOption) return null
		return PreprocessingFilter(name, ranges = filterElems.map { it.makePropRange() }, excludedIds = excludedDatumIds.toList())
	}

	private fun saveFilter() {
		val filterer = filterer ?: return
		val elems = elems ?: return
		val filter = makeFilter()
		if (filter == null) {
			elems.filterNameText.addCssClass("filter-name-error")
			return
		}
		currentFilter = filter
		elems.filterDeleteButton.enabled = writable
		elems.filterExportButton.enabled = writable
		refreshDirtyState()
		AppScope.launch {
			try {
				filterer.save(filter)
				Toast.success("Filters saved!", options = toastOptions)
				refreshDirtyState()
			} catch (t: Throwable) {
				Toast.error(t.message ?: "(unknown reason)", "Filter save failed", options = toastOptions)
			}
		}
	}

	private fun deleteFilter() {
		val filterer = filterer ?: return
		val elems = elems ?: return
		val name = currentFilter?.name ?: return
		Confirm.show(text = "Really delete the filter: $name?") {
			AppScope.launch {
				try {
					filterer.delete(name)
					Toast.success("Filters deleted!", options = toastOptions)
					currentFilter = null
					elems.filterNameText.value = null
					elems.filterDeleteButton.enabled = false
					elems.filterExportButton.enabled = false
					refreshDirtyState()
				} catch (t: Throwable) {
					Toast.error(t.message ?: "(unknown reason)", "Filter deletion failed", options = toastOptions)
				}
			}
		}
	}

	private fun showFilters() {
		val filterer = filterer ?: return
		val win = Modal(
			caption = "Load table filters",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup")
		)
		val okButton = Button("Load").apply { enabled = false }
		win.addButton(okButton)
		win.show()
		AppScope.launch {
			val loading = win.loading("Loading filters ...")
			try {
				val names = filterer.names()
				if (names.isEmpty()) {
					win.div("No filters to show", classes = setOf("empty"))
					return@launch
				}
				val radio = win.radioGroup(options = names.map { StringPair(it, it) })
				radio.value = currentFilter?.name ?: names.first()
				okButton.enabled = true
				okButton.onClick {
					radio.value?.let {
						win.hide()
						loadFilter(it)
					}
				}
			} catch (t: Throwable) {
				win.errorMessage(t)
			} finally {
				win.remove(loading)
			}
		}
	}

	private fun loadFilter(name: String) {
		val filterer = filterer ?: return
		val elems = elems ?: return
		AppScope.launch {
			val filter = try {
				filterer.get(name)
			} catch (t: Throwable) {
				Toast.error(t.message ?: "(unknown reason)", "Filter load failed", options = toastOptions)
				return@launch
			}
			clearFilters()
			excludedDatumIds.clear()
			setViewNone()
			currentFilter = filter
			elems.filterNameText.value = filter.name
			elems.filterDeleteButton.enabled = writable
			elems.filterExportButton.enabled = writable
			val validPropIds = dataPropsCols.mapTo(HashSet()) { it.id }
			for (range in filter.ranges) {
				if (range.propId in validPropIds) FilterElem(range)
			}
			excludedDatumIds.addAll(filter.excludedIds)
			notifyExcludedChanged()
			update()
			refreshDirtyState()
		}
	}

	private fun exportFilter() {
		val export = filterer?.export ?: return
		val name = currentFilter?.name ?: return
		export(name)
	}
}
