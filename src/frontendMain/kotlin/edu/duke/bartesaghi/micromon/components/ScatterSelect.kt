package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.components.forms.enabled
import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Component
import io.kvision.core.Container
import io.kvision.core.StringPair
import io.kvision.core.onEvent
import io.kvision.form.check.CheckBox
import io.kvision.form.check.radioGroup
import io.kvision.form.select.SimpleSelect
import io.kvision.form.text.TextInput
import io.kvision.html.Button
import io.kvision.html.Div
import io.kvision.html.Span
import io.kvision.html.button
import io.kvision.html.div
import io.kvision.html.span
import io.kvision.modal.Confirm
import io.kvision.modal.Modal
import io.kvision.toast.Toast
import js.awaitHTMLElement
import js.plotly.Config
import js.plotly.Data
import js.plotly.Layout
import js.plotly.Plot
import js.plotly.PlotMarker
import js.plotly.Plots
import js.plotly.plot
import kotlinext.js.jsObject
import kotlinx.browser.window
import org.w3c.dom.HTMLElement


/**
 * Scatter of any two table columns, with a lasso selection and a named combination
 * of saved table filters and lasso filters.
 */
class ScatterSelect<T : PreprocessingData>(
	val data: List<T>,
	val props: List<PreprocessingDataProperty>,
	val writable: Boolean,
	val lassoFilterer: FilterTable.Filterer,
	val tableFilterer: FilterTable.Filterer,
	val comboFilterer: FilterTable.Filterer,
	val valueOverride: ((PreprocessingDataProperty, T) -> Double?)? = null,
	val showDetail: ((Container, Int, T) -> Unit)? = null,
	/** Table include/exclude status, so that column can be used as an axis. */
	val inclusion: InclusionPropagation? = null,
) : Div(classes = setOf("scatter-select")) {

	private var mounted = false
	private var plot: Plot? = null
	private var plotted: List<T> = emptyList()
	private var dataIds: Set<String> = emptySet()
	private var lassoIds: Set<String> = emptySet()
	private var comboPass: Set<String>? = null
	private var comboError: String? = null
	private var previewGen = 0
	private val checkedTables = LinkedHashSet<String>()
	private val checkedPlots = LinkedHashSet<String>()
	private var savedLassoName: String? = null
	private var savedComboName: String? = null
	private var focusedId: String? = null

	private lateinit var xSelect: SimpleSelect
	private lateinit var ySelect: SimpleSelect
	private lateinit var statusLine: Span
	private lateinit var lassoName: TextInput
	private lateinit var comboName: TextInput
	private lateinit var tableChecks: Div
	private lateinit var plotChecks: Div
	private lateinit var detailContent: Div
	private lateinit var detailTitle: Span
	private lateinit var detailSectionsButton: Button
	private lateinit var collapseButton: Button
	private lateinit var stage: Div
	private lateinit var detailPane: Div
	private var detailOpen = Storage.filterTableDetailOpen != false
	private val detailSectionVisible: MutableList<Boolean> =
		parseDetailSectionVisible(Storage.filterTableDetailVisible)
	private val plotHost = Div(classes = setOf("scatter-plot-host"))

	fun load() {
		val generation = ++previewGen
		AppScope.launch {
			awaitHTMLElement()
			if (generation != previewGen) return@launch
			if (mounted) return@launch
			mounted = true
			dataIds = data.map { it.id }.toHashSet()
			build()
			if (props.size < 2) return@launch
			rebuildChecks()
			redraw()
			inclusion?.onChange { kind ->
				if (kind == InclusionChangeKind.ExcludedIds &&
					(xSelect.value == INCLUDE_EXCLUDE || ySelect.value == INCLUDE_EXCLUDE)
				) {
					redraw()
				}
			}
		}
	}

	fun update(@Suppress("UNUSED_PARAMETER") changed: T? = null) {
		if (!mounted) return
		dataIds = data.map { it.id }.toHashSet()
		redraw()
		schedulePreview()
	}

	private fun build() {
		removeAll()
		if (props.size < 2) {
			div("This table needs two numeric columns before a scatter plot can be drawn.", classes = setOf("empty", "spaced"))
			return
		}
		val controls = Div(classes = setOf("scatter-controls"))
		xSelect = axisSelect(controls, "X", props[0].id)
		ySelect = axisSelect(controls, "Y", props[1].id)
		xSelect.onEvent { change = { onAxisChange() } }
		ySelect.onEvent { change = { onAxisChange() } }
		controls.add(Button("Clear lasso", classes = setOf("btn-primary-chip", "scatter-clear")).apply {
			onClick { clearLasso() }
		})
		add(controls)

		statusLine = Span(classes = setOf("scatter-status"))
		add(statusLine)

		stage = Div(classes = setOf("scatter-stage")).apply {
			// Inline grid so a later stylesheet cannot drop the detail pane under the plot.
			setStyle("display", "grid")
			setStyle("grid-template-columns", "minmax(0, 1fr) 420px")
			setStyle("align-items", "stretch")
			setStyle("width", "100%")
		}
		val plotColumn = Div(classes = setOf("scatter-plot-column")).apply {
			setStyle("grid-column", "1")
			setStyle("grid-row", "1")
			setStyle("min-width", "0")
		}
		plotColumn.add(plotHost)
		detailContent = Div(classes = setOf("viewpane-content"))
		detailTitle = Span("Detail", classes = setOf("viewpane-title"))
		detailSectionsButton = Button("", icon = "fas fa-layer-group", classes = setOf("ft-icon-btn")).apply {
			title = "Show / hide detail panels"
			visible = false
			onClick { e ->
				e.stopPropagation()
				val anchor = e.currentTarget as? HTMLElement ?: return@onClick
				this@ScatterSelect.openDetailSectionsMenu(anchor)
			}
		}
		collapseButton = Button(
			"",
			icon = if (detailOpen) "fas fa-chevron-right" else "fas fa-chevron-left",
			classes = setOf("ft-icon-btn", "detail-collapse-btn")
		).apply {
			title = if (detailOpen) "Collapse detail" else "Expand detail"
			onClick {
				this@ScatterSelect.detailOpen = !this@ScatterSelect.detailOpen
				this@ScatterSelect.applyDetailOpenState()
			}
		}
		detailPane = Div(classes = setOf("filter-table", "scatter-detail")).apply {
			setStyle("grid-column", "2")
			setStyle("grid-row", "1")
			setStyle("width", "420px")
			setStyle("max-width", "420px")
			setStyle("min-width", "0")
			div(classes = setOf("viewpane")) {
				div(classes = setOf("viewpane-header")) {
					add(this@ScatterSelect.detailTitle)
					div(classes = setOf("viewpane-header-actions")) {
						add(this@ScatterSelect.detailSectionsButton)
						add(this@ScatterSelect.collapseButton)
					}
				}
				div(classes = setOf("controls")) {
					div(classes = setOf("nav-buttons")) {
						add(Button("", icon = "fas fa-chevron-up", classes = setOf("ft-icon-btn")).apply {
							title = "Previous point"
							onClick { this@ScatterSelect.stepFocus(-1) }
						})
						add(Button("", icon = "fas fa-chevron-down", classes = setOf("ft-icon-btn")).apply {
							title = "Next point"
							onClick { this@ScatterSelect.stepFocus(1) }
						})
					}
				}
				add(this@ScatterSelect.detailContent)
			}
			div(classes = setOf("ft-detail-collapsed-bar")) {
				title = "Expand detail"
				button("", icon = "fas fa-chevron-left", classes = setOf("ft-icon-btn")).onClick {
					this@ScatterSelect.detailOpen = true
					this@ScatterSelect.applyDetailOpenState()
				}
				span("Detail", classes = setOf("ft-detail-collapsed-label"))
				onEvent {
					click = {
						this@ScatterSelect.detailOpen = true
						this@ScatterSelect.applyDetailOpenState()
					}
				}
			}
		}
		detailContent.div("Select a point to preview", classes = setOf("empty"))
		applyDetailOpenState()
		stage.add(plotColumn)
		stage.add(detailPane)
		add(stage)

		val categories = Div(classes = setOf("scatter-categories"))
		val lassoCol = Div(classes = setOf("scatter-category"))
		lassoCol.span("Lasso", classes = setOf("scatter-category-title"))
		lassoName = TextInput(classes = setOf("ft-control", "name")).apply { placeholder = "Lasso filter name" }
		lassoCol.add(nameRow(
			lassoName,
			onSave = { saveLasso() },
			onLoad = { showLoad("Load lasso filter", lassoFilterer) { loadLasso(it) } },
			onDelete = { deleteNamed(savedLassoName, lassoFilterer) { savedLassoName = null; lassoName.value = null; rebuildChecks() } },
		))
		val comboCol = Div(classes = setOf("scatter-category"))
		comboCol.span("Combination", classes = setOf("scatter-category-title"))
		val columns = Div(classes = setOf("scatter-combo-columns"))
		tableChecks = Div(classes = setOf("scatter-combo-column"))
		plotChecks = Div(classes = setOf("scatter-combo-column"))
		tableChecks.span("Table filters", classes = setOf("scatter-subsection"))
		plotChecks.span("Lasso filters", classes = setOf("scatter-subsection"))
		columns.add(tableChecks)
		columns.add(plotChecks)
		comboCol.add(columns)
		comboName = TextInput(classes = setOf("ft-control", "name")).apply { placeholder = "Combination name" }
		comboCol.add(nameRow(
			comboName,
			onSave = { saveCombo() },
			onLoad = { showLoad("Load combination", comboFilterer) { loadCombo(it) } },
			onDelete = { deleteNamed(savedComboName, comboFilterer) { savedComboName = null; comboName.value = null } },
			onExport = comboFilterer.export?.let { export ->
				{ savedComboName?.let(export) }
			},
		))
		categories.add(lassoCol)
		categories.add(comboCol)
		plotColumn.add(categories)
		updateStatus()
	}

	private fun axisSelect(host: Div, caption: String, initial: String): SimpleSelect {
		val wrap = Div(classes = setOf("scatter-axis"))
		wrap.span(caption, classes = setOf("scatter-axis-label"))
		val select = SimpleSelect(
			options = props.map { it.id to it.label } + (INCLUDE_EXCLUDE to "Include/Exclude"),
			value = initial,
		).apply {
			addCssClass("scatter-axis-select")
		}
		wrap.add(select)
		host.add(wrap)
		return select
	}

	private fun nameRow(
		input: TextInput,
		onSave: () -> Unit,
		onLoad: () -> Unit,
		onDelete: () -> Unit,
		onExport: (() -> Unit)? = null,
	): Div {
		val row = Div(classes = setOf("scatter-name-row"))
		row.add(input)
		row.add(Button("Save", classes = setOf("btn-primary-chip")).apply {
			enabled = writable
			onClick { if (writable) onSave() }
		})
		row.add(Button("Load", classes = setOf("btn-primary-chip")).apply { onClick { onLoad() } })
		row.add(Button("Delete", classes = setOf("btn-primary-chip")).apply {
			enabled = writable
			onClick { if (writable) onDelete() }
		})
		if (onExport != null) {
			row.add(Button("Export", classes = setOf("btn-primary-chip")).apply {
				enabled = writable
				onClick { if (writable) onExport() }
			})
		}
		return row
	}

	private fun onAxisChange() {
		val x = xSelect.value
		val y = ySelect.value
		if (x != null && x == y && props.size > 1) {
			val other = props.first { it.id != x }.id
			ySelect.value = other
		}
		redraw()
	}

	private fun clearLasso() {
		lassoIds = emptySet()
		updateStatus()
		applyStyle()
	}

	private fun propertyById(id: String): PreprocessingDataProperty? =
		props.find { it.id == id }
			?: MicrographProp.values().find { it.id == id }
			?: TiltSeriesProp.values().find { it.id == id }

	private fun valueOf(datum: T, prop: PreprocessingDataProperty): Double? {
		valueOverride?.invoke(prop, datum)?.let { return it }
		return try {
			prop.formatter.selector(datum)
		} catch (_: Throwable) {
			null
		}
	}

	private fun valueOf(datum: T, propId: String): Double? {
		if (propId == INCLUDE_EXCLUDE) {
			val excluded = inclusion?.isExcluded(datum.id) ?: false
			return if (excluded) 1.0 else 0.0
		}
		val prop = propertyById(propId) ?: return null
		return valueOf(datum, prop)
	}

	private fun axisLabel(id: String?): String =
		if (id == INCLUDE_EXCLUDE) "Include/Exclude" else props.find { it.id == id }?.label ?: ""

	private fun redraw() {
		val xId = xSelect.value ?: return
		val yId = ySelect.value ?: return
		val rows = ArrayList<T>()
		val xs = ArrayList<Double>()
		val ys = ArrayList<Double>()
		for (datum in data) {
			val x = valueOf(datum, xId) ?: continue
			val y = valueOf(datum, yId) ?: continue
			rows.add(datum)
			xs.add(x)
			ys.add(y)
		}
		plotted = rows
		val host = plotHost
		val trace = jsObject<Data> {
			x = xs.toTypedArray()
			y = ys.toTypedArray()
			asDynamic().customdata = rows.map { it.id }.toTypedArray()
			type = "scattergl"
			mode = "markers"
			hoverinfo = "x+y+text"
			text = rows.map { it.id }.toTypedArray()
			marker = markerStyle(rows)
		}
		val layout = jsObject<Layout> {
			height = 520
			dragmode = "lasso"
			margin = jsObject { l = 50; r = 20; t = 30; b = 50 }
			xaxis = axisLayout(xId)
			yaxis = axisLayout(yId)
			// A plain click in lasso mode still selects the point and emits plotly_click.
			asDynamic().clickmode = "event+select"
		}
		val config = jsObject<Config> { responsive = true }
		val existing = plot
		if (existing == null) {
			plot = host.plot(trace, layout = layout, config = config)
		} else {
		existing.elem.removeAllListeners("plotly_selected")
		existing.elem.removeAllListeners("plotly_deselect")
		existing.elem.removeAllListeners("plotly_click")
			existing.react(trace, layout = layout, config = config)
		}
		bindSelection(plot ?: return)
		updateStatus()
	}

	private fun axisLayout(id: String?) = jsObject<js.plotly.LayoutAxis> {
		title = axisLabel(id)
		if (id == INCLUDE_EXCLUDE) {
			tickmode = "array"
			tickvals = arrayOf<Any>(0, 1)
			ticktext = arrayOf("Include", "Exclude")
			range = arrayOf<Any>(-0.4, 1.4)
			autorange = false
		}
	}

	private fun bindSelection(plot: Plot) {
		// Lasso mode emits plotly_selected(undefined) on a plain click before plotly_click.
		// Reading .points on that empty event throws and cancels the click, so the detail stays blank.
		plot.elem.on<dynamic>("plotly_selected") { event ->
			val points = event?.points ?: return@on
			val shift = event.event?.shiftKey == true
			val picked = LinkedHashSet<T>()
			val n = (points.length as Number).toInt()
			for (i in 0 until n) {
				datumFromPoint(points[i])?.let { picked.add(it) }
			}
			val ids = picked.map { it.id }.toSet()
			lassoIds = if (shift) lassoIds + ids else ids
			updateStatus()
			if (picked.size == 1) {
				focusPoint(picked.first())
			} else {
				applyStyle()
			}
		}
		plot.elem.on<Any?>("plotly_deselect") {
			lassoIds = emptySet()
			updateStatus()
			applyStyle()
		}
		plot.elem.on<dynamic>("plotly_click") { event ->
			val points = event?.points ?: return@on
			val n = (points.length as Number).toInt()
			if (n <= 0) return@on
			datumFromPoint(points[0])?.let { focusPoint(it) }
		}
	}

	/** Plotly hover/select events use pointNumber; pointIndex is absent unless the trace was transformed. */
	private fun datumFromPoint(point: dynamic): T? {
		val custom = point?.customdata
		if (custom != null) {
			val id = custom.toString()
			plotted.find { it.id == id }?.let { return it }
		}
		for (raw in arrayOf(point?.pointNumber, point?.pointIndex)) {
			val index = (raw as? Number)?.toInt() ?: continue
			plotted.getOrNull(index)?.let { return it }
		}
		return null
	}

	private fun stepFocus(delta: Int) {
		if (plotted.isEmpty()) return
		val current = plotted.indexOfFirst { it.id == focusedId }
		val next = if (current < 0) {
			if (delta < 0) plotted.lastIndex else 0
		} else {
			(current + delta + plotted.size) % plotted.size
		}
		focusPoint(plotted[next])
	}

	private fun applyDetailOpenState() {
		if (!::stage.isInitialized || !::detailPane.isInitialized || !::collapseButton.isInitialized) return
		val width = if (detailOpen) "420px" else "40px"
		stage.setStyle("grid-template-columns", "minmax(0, 1fr) $width")
		detailPane.setStyle("width", width)
		detailPane.setStyle("max-width", width)
		detailPane.setStyle("min-width", if (detailOpen) "0" else "40px")
		if (detailOpen) {
			detailPane.removeCssClass("detail-collapsed")
			collapseButton.title = "Collapse detail"
			collapseButton.icon = "fas fa-chevron-right"
		} else {
			detailPane.addCssClass("detail-collapsed")
			collapseButton.title = "Expand detail"
			collapseButton.icon = "fas fa-chevron-left"
		}
		Storage.filterTableDetailOpen = detailOpen
		window.setTimeout({
			plot?.elem?.let { Plots.resize(it) }
		}, 0)
	}

	private fun focusPoint(datum: T) {
		if (!detailOpen) {
			detailOpen = true
			applyDetailOpenState()
		}
		focusedId = datum.id
		if (::detailContent.isInitialized) {
			detailContent.removeAll()
			val index = data.indexOfFirst { it.id == datum.id }
			val show = showDetail
			if (show != null && index >= 0) {
				try {
					show(detailContent, index, datum)
				} catch (t: Throwable) {
					detailContent.div(t.message ?: "Could not show this point", classes = setOf("empty"))
				}
				applyDetailSectionVisibility()
			} else {
				detailContent.div(datum.id, classes = setOf("scatter-detail-id"))
				for (prop in props) {
					val value = valueOf(datum, prop)
					val text = value?.let { prop.formatter.formatter(it) } ?: "—"
					detailContent.div("${prop.label}: $text")
				}
				refreshDetailSectionsButton()
			}
		}
		applyStyle()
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

	private fun detailContentChildren(): List<Component> {
		if (!::detailContent.isInitialized) return emptyList()
		return detailContent.getChildren().filter { child ->
			!child.hasCssClass("empty") && !child.hasCssClass("hurray")
		}
	}

	private fun detailSectionLabel(child: Component, index: Int): String {
		val title = (child as? SizedPanel)?.panelTitle?.trim().orEmpty()
		return when {
			title.isEmpty() -> "Panel ${index + 1}"
			title.startsWith("Estimated Resolution") -> "1D CTF Profile"
			else -> title
		}
	}

	private fun isDetailSectionVisible(index: Int): Boolean =
		detailSectionVisible.getOrElse(index) { true }

	private fun setDetailSectionVisible(index: Int, visible: Boolean) {
		while (detailSectionVisible.size <= index) {
			detailSectionVisible.add(true)
		}
		detailSectionVisible[index] = visible
		Storage.filterTableDetailVisible = detailSectionVisible.joinToString(",") { if (it) "1" else "0" }
		applyDetailSectionVisibility()
	}

	private fun applyDetailSectionVisibility() {
		detailContentChildren().forEachIndexed { index, child ->
			child.visible = isDetailSectionVisible(index)
		}
		refreshDetailSectionsButton()
	}

	private fun refreshDetailSectionsButton() {
		if (!::detailSectionsButton.isInitialized) return
		detailSectionsButton.visible = detailContentChildren().size > 1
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

	private fun applyStyle() {
		val plot = plot ?: return
		plot.restyle(jsObject<Data> {
			asDynamic().selectedpoints = arrayOf<Any?>(null)
			marker = markerStyle(plotted)
		}, arrayOf(0))
	}

	private fun markerStyle(rows: List<T>): PlotMarker {
		val colors = ArrayList<String>(rows.size)
		val opacity = ArrayList<Double>(rows.size)
		val widths = ArrayList<Int>(rows.size)
		val sizes = ArrayList<Int>(rows.size)
		val lineColors = ArrayList<String>(rows.size)
		val combo = comboPass
		for (datum in rows) {
			val inLasso = datum.id in lassoIds
			val focused = datum.id == focusedId
			val passes = combo?.let { datum.id in it }
			when {
				passes == true -> {
					colors.add(PASS_COLOR)
					opacity.add(1.0)
				}
				passes == false -> {
					colors.add(DIM_COLOR)
					opacity.add(0.15)
				}
				inLasso -> {
					colors.add(LASSO_COLOR)
					opacity.add(1.0)
				}
				else -> {
					colors.add(DIM_COLOR)
					opacity.add(0.45)
				}
			}
			sizes.add(if (focused) 14 else 7)
			widths.add(if (focused) 2 else if (inLasso && combo != null) 2 else 0)
			lineColors.add(if (focused) FOCUS_COLOR else LASSO_COLOR)
		}
		return jsObject {
			size = sizes.toTypedArray()
			color = colors.toTypedArray()
			this.opacity = opacity.toTypedArray()
			line = jsObject {
				width = widths.toTypedArray()
				color = lineColors.toTypedArray()
			}
		}
	}

	private fun updateStatus() {
		if (!::statusLine.isInitialized) return
		val present = lassoIds.count { it in dataIds }
		val missing = lassoIds.size - present
		val lassoText = if (missing == 0) {
			"Lasso: $present selected"
		} else {
			"Lasso: $present selected ($missing missing)"
		}
		val comboText = when {
			comboError != null -> comboError
			comboPass == null -> "Combination: none"
			else -> "Combination: ${comboPass!!.size} of ${data.size} pass"
		}
		statusLine.content = "$lassoText. $comboText"
	}

	private fun idsPassing(filter: PreprocessingFilter): Set<String> {
		val gate = FilterIdGate(filter)
		return data.mapNotNull { datum ->
			val inRanges = filter.ranges.all { range ->
				val value = valueOf(datum, range.propId) ?: return@all false
				value in range.min .. range.max
			}
			if (gate.accepts(datum.id, inRanges)) datum.id else null
		}.toSet()
	}

	private fun schedulePreview() {
		val gen = ++previewGen
		val tables = checkedTables.toList()
		val plots = checkedPlots.toList()
		if (tables.isEmpty() && plots.isEmpty()) {
			comboPass = null
			comboError = null
			updateStatus()
			applyStyle()
			return
		}
		AppScope.launch {
			try {
				val lists = ArrayList<Set<String>>()
				for (name in tables) lists += idsPassing(tableFilterer.get(name))
				for (name in plots) lists += idsPassing(lassoFilterer.get(name))
				if (gen != previewGen) return@launch
				comboPass = intersectIdLists(lists)
				comboError = null
			} catch (t: Throwable) {
				if (gen != previewGen) return@launch
				comboPass = emptySet()
				comboError = t.message ?: "Could not resolve combination"
			}
			updateStatus()
			applyStyle()
		}
	}

	private suspend fun rebuildChecks(preview: Boolean = true) {
		if (!::tableChecks.isInitialized) return
		val tables = try {
			tableFilterer.names()
		} catch (_: Throwable) {
			emptyList()
		}
		val lassos = try {
			lassoFilterer.names()
		} catch (_: Throwable) {
			emptyList()
		}
		fillChecks(tableChecks, "Table filters", tables, checkedTables)
		fillChecks(plotChecks, "Lasso filters", lassos, checkedPlots)
		if (preview) schedulePreview()
	}

	private fun fillChecks(host: Div, title: String, names: List<String>, checked: MutableSet<String>) {
		host.removeAll()
		host.add(Span(title, classes = setOf("scatter-subsection")))
		if (names.isEmpty()) {
			host.add(Div("None saved", classes = setOf("empty")))
			return
		}
		for (name in names) {
			val box = CheckBox(value = name in checked, label = name)
			box.onEvent {
				change = {
					if (box.value) checked.add(name) else checked.remove(name)
					schedulePreview()
				}
			}
			host.add(box)
		}
	}

	private fun saveLasso() {
		val name = lassoName.value?.trim().orEmpty()
		if (name.isEmpty() || name == NoneFilterOption) {
			Toast.error("Enter a lasso filter name")
			return
		}
		if (lassoIds.isEmpty()) {
			Toast.error("Draw a lasso before saving")
			return
		}
		val filter = PreprocessingFilter(
			name = name,
			ranges = emptyList(),
			excludedIds = emptyList(),
			includedIds = lassoIds.toList(),
			xPropId = xSelect.value,
			yPropId = ySelect.value,
		)
		AppScope.launch {
			try {
				lassoFilterer.save(filter)
				savedLassoName = name
				Toast.success("Lasso filter saved")
				rebuildChecks()
			} catch (t: Throwable) {
				Toast.error(t.message ?: "Lasso filter save failed")
			}
		}
	}

	private fun saveCombo() {
		val name = comboName.value?.trim().orEmpty()
		if (name.isEmpty() || name == NoneFilterOption) {
			Toast.error("Enter a combination name")
			return
		}
		if (checkedTables.isEmpty() && checkedPlots.isEmpty()) {
			Toast.error("Check at least one table or lasso filter")
			return
		}
		val filter = PreprocessingFilter(
			name = name,
			ranges = emptyList(),
			excludedIds = emptyList(),
			tableFilterNames = checkedTables.toList(),
			plotFilterNames = checkedPlots.toList(),
		)
		AppScope.launch {
			try {
				comboFilterer.save(filter)
				savedComboName = name
				Toast.success("Combination saved")
			} catch (t: Throwable) {
				Toast.error(t.message ?: "Combination save failed")
			}
		}
	}

	private fun loadLasso(name: String) {
		AppScope.launch {
			val filter = try {
				lassoFilterer.get(name)
			} catch (t: Throwable) {
				Toast.error(t.message ?: "Lasso filter load failed")
				return@launch
			}
			savedLassoName = filter.name
			lassoName.value = filter.name
			val x = filter.xPropId
			val y = filter.yPropId
			if (x != null && (x == INCLUDE_EXCLUDE || props.any { it.id == x })) xSelect.value = x
			if (y != null && (y == INCLUDE_EXCLUDE || props.any { it.id == y }) && y != xSelect.value) ySelect.value = y
			lassoIds = filter.includedIds?.toSet() ?: emptySet()
			redraw()
		}
	}

	private fun loadCombo(name: String) {
		AppScope.launch {
			val filter = try {
				comboFilterer.get(name)
			} catch (t: Throwable) {
				Toast.error(t.message ?: "Combination load failed")
				return@launch
			}
			val tables = try { tableFilterer.names().toSet() } catch (_: Throwable) { emptySet() }
			val plots = try { lassoFilterer.names().toSet() } catch (_: Throwable) { emptySet() }
			val missing = missingFilterMembers(
				filter.tableFilterNames.orEmpty(),
				filter.plotFilterNames.orEmpty(),
				tables,
				plots,
			)
			savedComboName = filter.name
			comboName.value = filter.name
			checkedTables.clear()
			checkedPlots.clear()
			filter.tableFilterNames.orEmpty().filter { it in tables }.forEach { checkedTables.add(it) }
			filter.plotFilterNames.orEmpty().filter { it in plots }.forEach { checkedPlots.add(it) }
			rebuildChecks(preview = missing.isEmpty())
			if (missing.isNotEmpty()) {
				comboError = missingFilterMessage(filter.name, missing)
				comboPass = emptySet()
				updateStatus()
				applyStyle()
			}
		}
	}

	private fun deleteNamed(name: String?, filterer: FilterTable.Filterer, after: suspend () -> Unit) {
		val current = name ?: return
		Confirm.show(text = "Really delete the filter: $current?") {
			AppScope.launch {
				try {
					filterer.delete(current)
					Toast.success("Filter deleted")
					after()
				} catch (t: Throwable) {
					Toast.error(t.message ?: "Filter deletion failed")
				}
			}
		}
	}

	private fun showLoad(caption: String, filterer: FilterTable.Filterer, onPick: (String) -> Unit) {
		val win = Modal(caption = caption, escape = true, closeButton = true, classes = setOf("dashboard-popup"))
		val ok = Button("Load").apply { enabled = false }
		win.addButton(ok)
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
				radio.value = names.first()
				ok.enabled = true
				ok.onClick {
					radio.value?.let {
						win.hide()
						onPick(it)
					}
				}
			} catch (t: Throwable) {
				win.errorMessage(t)
			} finally {
				win.remove(loading)
			}
		}
	}

	companion object {
		private const val PASS_COLOR = "#1b9e77"
		private const val LASSO_COLOR = "#d62728"
		private const val DIM_COLOR = "#8a93a0"
		private const val FOCUS_COLOR = "#111827"
		const val INCLUDE_EXCLUDE = "include-exclude"
	}
}


fun blockFilterer(
	jobId: String,
	type: PreprocessingFilterType,
	export: ((String) -> Unit)? = null,
) = FilterTable.Filterer(
	save = { filter -> Services.blocks.saveFilter(jobId, filter, type) },
	delete = { name -> Services.blocks.deleteFilter(jobId, name, type) },
	names = { Services.blocks.listFilters(jobId, type) },
	get = { name -> Services.blocks.getFilter(jobId, name, type) },
	export = export,
)


fun sessionFilterer(
	sessionId: String,
	type: PreprocessingFilterType,
	export: ((String) -> Unit)? = null,
) = FilterTable.Filterer(
	save = { filter -> Services.sessions.saveFilter(sessionId, filter, type) },
	delete = { name -> Services.sessions.deleteFilter(sessionId, name, type) },
	names = { Services.sessions.listFilters(sessionId, type) },
	get = { name -> Services.sessions.getFilter(sessionId, name, type) },
	export = export,
)


fun <T : PreprocessingData> jobScatterSelect(
	data: List<T>,
	props: List<PreprocessingDataProperty>,
	writable: Boolean,
	jobId: String,
	valueOverride: ((PreprocessingDataProperty, T) -> Double?)? = null,
	showDetail: ((Container, Int, T) -> Unit)? = null,
	inclusion: InclusionPropagation? = null,
): ScatterSelect<T> = ScatterSelect(
	data = data,
	props = props,
	writable = writable,
	lassoFilterer = blockFilterer(jobId, PreprocessingFilterType.PLOT),
	tableFilterer = blockFilterer(jobId, PreprocessingFilterType.TABLE),
	comboFilterer = blockFilterer(jobId, PreprocessingFilterType.COMBO),
	valueOverride = valueOverride,
	showDetail = showDetail,
	inclusion = inclusion,
)


fun <T : PreprocessingData> sessionScatterSelect(
	data: List<T>,
	props: List<PreprocessingDataProperty>,
	writable: Boolean,
	sessionId: String,
	exportCombination: ((String) -> Unit)? = null,
	showDetail: ((Container, Int, T) -> Unit)? = null,
	inclusion: InclusionPropagation? = null,
): ScatterSelect<T> = ScatterSelect(
	data = data,
	props = props,
	writable = writable,
	lassoFilterer = sessionFilterer(sessionId, PreprocessingFilterType.PLOT),
	tableFilterer = sessionFilterer(sessionId, PreprocessingFilterType.TABLE),
	comboFilterer = sessionFilterer(sessionId, PreprocessingFilterType.COMBO, exportCombination),
	showDetail = showDetail,
	inclusion = inclusion,
)
