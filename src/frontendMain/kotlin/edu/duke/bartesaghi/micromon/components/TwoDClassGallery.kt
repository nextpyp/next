package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.batch
import edu.duke.bartesaghi.micromon.components.forms.BodySelectInput
import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.iconStyled
import edu.duke.bartesaghi.micromon.onClick
import edu.duke.bartesaghi.micromon.services.ImageSize
import edu.duke.bartesaghi.micromon.services.TwoDClassData
import io.kvision.core.onEvent
import io.kvision.html.*
import js.getHTMLElement
import org.w3c.dom.HTMLElement
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow


private const val OVERLAY_CLASS = "class"
private const val OVERLAY_PARTICLES = "particles"
private const val OVERLAY_METADATA = "metadata"
private const val OVERLAY_PILL = "include"
private const val OVERLAY_STORE_VERSION = "v2"


enum class TwoDClassTileSize(
	val id: String,
	val cssClass: String,
	val imageSize: ImageSize
) {
	ExtraSmall("xs", "size-xs", ImageSize.Small),
	Small("small", "size-small", ImageSize.Small),
	Medium("medium", "size-medium", ImageSize.Medium),
	Large("large", "size-large", ImageSize.Large);

	companion object {
		fun fromId(id: String?): TwoDClassTileSize? =
			values().find { it.id == id }

		fun fromStorage(): TwoDClassTileSize =
			fromId(Storage.twodClassTileSize)
				?: when (Storage.twodClassesImageSize) {
					ImageSize.Medium -> Medium
					ImageSize.Large, ImageSize.XLarge -> Large
					else -> Small
				}
	}

	fun smaller(): TwoDClassTileSize =
		values().getOrElse(ordinal - 1) { ExtraSmall }

	fun larger(): TwoDClassTileSize =
		values().getOrElse(ordinal + 1) { Large }
}


enum class TwoDClassSort(val id: String, val label: String) {
	ClassNum("class", "By Class number"),
	Particles("particles", "By Particle count"),
	Metadata("metadata", "By Metadata"),
	Included("included", "By Selected"),
	Score("score", "By Class score");

	companion object {
		fun fromId(id: String?): TwoDClassSort =
			values().find { it.id == id } ?: ClassNum
	}

	val defaultAscending: Boolean
		get() = when (this) {
			ClassNum, Metadata, Included -> true
			Particles, Score -> false
		}
}


class TwoDClassGallery(
	private val showPills: Boolean = false,
	private val showReference: Boolean = false,
	/** Used for overlay/sort when [metadataLabels] is empty (STA class galleries). */
	private val metadataFallbackLabel: String? = null
) : Div(classes = setOf("two-d-class-gallery") + if (showPills) setOf("selectable") else emptySet()) {

	var classes: List<TwoDClassData> = emptyList()
		set(value) {
			field = value
			if (metadataLabel !in metadataLabels && metadataLabels.isNotEmpty()) {
				metadataLabel = defaultMetadataLabel()
			}
			renderTiles()
		}

	var metadataLabels: List<String> = emptyList()
		set(value) {
			field = value
			if (metadataLabel !in value && value.isNotEmpty()) {
				metadataLabel = defaultMetadataLabel()
			}
			syncLabelSelect()
			renderTiles()
		}

	var imageUrl: (classNum: Int, size: ImageSize) -> String = { _, _ -> "" }

	var classDownload: ((classNum: Int) -> FileDownloadBadge?)? = null
		set(value) {
			field = value
			if (classes.isNotEmpty()) {
				renderTiles()
			}
		}

	var excludedClassNums: Set<Int> = emptySet()
		set(value) {
			if (value == field) {
				return
			}
			val previous = field
			field = value
			if (tilesByClass.isNotEmpty()) {
				batch {
					applyExclusionStyles(previous)
					applyReferenceStyles()
				}
				if (sort == TwoDClassSort.Included) {
					applySortOrder()
				}
			} else {
				renderTiles()
			}
		}

	var referenceClassNum: Int? = null
		set(value) {
			field = value
			if (tilesByClass.isNotEmpty()) {
				batch { applyReferenceStyles() }
			} else {
				renderTiles()
			}
		}

	var onToggle: ((TwoDClassData) -> Unit)? = null
	var onSetReference: ((TwoDClassData) -> Unit)? = null
	var onIncludeAll: (() -> Unit)? = null
	var onExcludeAll: (() -> Unit)? = null
	var onInvertSelection: (() -> Unit)? = null
	var onRestoreAuto: (() -> Unit)? = null
	/** Opens the class map. A "3D" badge is shown on each tile when this is set. */
	var onInspect: ((TwoDClassData) -> Unit)? = null
	var emptyMessage: String = "No 2D classes available yet"
	var onSelectRange: ((List<Int>) -> Unit)? = null
	var onDeselectRange: ((List<Int>) -> Unit)? = null
	var onSelectOnly: ((TwoDClassData) -> Unit)? = null

	var statusLines: List<String> = emptyList()
		set(value) {
			field = value
			batch {
				statusElem.removeAll()
				for (line in value.filter { it.isNotBlank() }) {
					statusElem.div(line)
				}
				statusElem.visible = value.any { it.isNotBlank() }
			}
		}

	private var metadataLabel: String = Storage.twodClassMetadataLabel ?: TwoDClassData.DEFAULT_METADATA_LABEL
	private var sort: TwoDClassSort = TwoDClassSort.fromId(Storage.twodClassSort)
	private var sortAscending: Boolean = Storage.twodClassSortAscending ?: sort.defaultAscending
	private var tileSize: TwoDClassTileSize = TwoDClassTileSize.fromStorage()
	private val visibleOverlayIds: MutableSet<String> = loadVisibleOverlays()
	private var showIncludedOnly: Boolean = Storage.twodClassShowIncludedOnly == true

	private val toolbar = Div(classes = setOf("gallery-toolbar", "selection"))
	private val statusElem = Div(classes = setOf("search-results", "selection-status"))
	private val tilesElem = Div(classes = setOf("tiles"))
	private val emptyIncludedElem = Div("No selected classes", classes = setOf("empty"))
	private val tilesByClass = HashMap<Int, TileWidgets>()
	private val minusButton = Button("", icon = "fas fa-minus", classes = setOf("btn-primary-chip", "panel-control-btn")).apply {
		title = "Smaller class images"
	}
	private val plusButton = Button("", icon = "fas fa-plus", classes = setOf("btn-primary-chip", "panel-control-btn")).apply {
		title = "Larger class images"
	}
	private val overlaysButton = Button("", icon = "fas fa-layer-group", classes = setOf("toolbar-action", "toolbar-icon-action", "overlay-picker")).apply {
		title = "Overlays"
	}
	private val selectionButton = Button("", icon = "fas fa-check-square", classes = setOf("toolbar-action", "toolbar-icon-action", "selection-picker")).apply {
		title = "Class selection"
	}
	private val sortSelect = BodySelectInput(
		options = TwoDClassSort.values()
			.filter { showPills || it != TwoDClassSort.Included }
			.filter { it != TwoDClassSort.Score }
			.map { it.id to it.label },
		value = sort.id,
		classes = setOf("sort-order", "form-control")
	).apply {
		title = "Sort classes"
	}
	private val sortDirectionButton = Div(classes = setOf("sort-direction")).apply {
		title = this@TwoDClassGallery.sortDirectionTitle()
		setAttribute("role", "button")
		iconStyled(this@TwoDClassGallery.sortDirectionIcon())
	}
	private val labelSelect = BodySelectInput(
		options = emptyList(),
		value = metadataLabel,
		classes = setOf("metadata-label", "form-control")
	).apply {
		title = "Metadata field shown on tiles and used when sorting by metadata"
		visible = false
	}
	private val histElem = Div(classes = setOf("metadata-hist"))

	init {
		sortSelect.onEvent {
			change = {
				val next = TwoDClassSort.fromId(sortSelect.value)
				if (next != sort) {
					sort = next
					sortAscending = next.defaultAscending
					Storage.twodClassSort = next.id
					Storage.twodClassSortAscending = sortAscending
					syncSortDirectionToggle()
				}
				renderTiles()
			}
		}
		sortDirectionButton.onClick { event ->
			event.preventDefault()
			event.stopPropagation()
			event.stopImmediatePropagation()
			sortAscending = !sortAscending
			Storage.twodClassSortAscending = sortAscending
			syncSortDirectionToggle()
			applySortOrder()
		}
		labelSelect.onEvent {
			change = { event ->
				val selected = (event.target as? org.w3c.dom.HTMLSelectElement)?.value?.takeIf { it.isNotBlank() }
					?: labelSelect.value
				if (!selected.isNullOrBlank()) {
					selectMetadataLabel(selected)
				}
			}
		}
		labelSelect.subscribe { value ->
			if (!value.isNullOrBlank()) {
				selectMetadataLabel(value)
			}
		}
		minusButton.onClick { setTileSize(tileSize.smaller()) }
		plusButton.onClick { setTileSize(tileSize.larger()) }
		overlaysButton.onClick { event ->
			event.stopPropagation()
			val anchor = overlaysButton.getHTMLElement() ?: return@onClick
			openOverlaysMenu(anchor)
		}
		selectionButton.onClick { event ->
			event.stopPropagation()
			val anchor = selectionButton.getHTMLElement() ?: return@onClick
			openSelectionMenu(anchor)
		}

		toolbar.div(classes = setOf("dashboard-filters")) {
			div(classes = setOf("search-second-container")) {
				div(classes = setOf("sort-controls")) {
					add(this@TwoDClassGallery.sortSelect)
					add(this@TwoDClassGallery.sortDirectionButton)
				}
				add(this@TwoDClassGallery.labelSelect)
				add(this@TwoDClassGallery.histElem)
				add(this@TwoDClassGallery.overlaysButton)
				if (this@TwoDClassGallery.showPills) {
					add(this@TwoDClassGallery.selectionButton)
				}
				div(classes = setOf("resize-stepper")) {
					add(this@TwoDClassGallery.minusButton)
					add(this@TwoDClassGallery.plusButton)
				}
			}
		}

		add(toolbar)
		statusElem.visible = false
		add(statusElem)
		add(tilesElem)
		emptyIncludedElem.visible = false
		add(emptyIncludedElem)
		syncSizeButtons()
		syncIncludedOnly()
		syncLabelSelect()
		renderTiles()
	}

	private fun sortDirectionIcon(): String =
		if (sortAscending) "fas fa-sort-amount-up" else "fas fa-sort-amount-down"

	private fun sortDirectionTitle(): String =
		if (sortAscending) {
			"Sort ascending. Click for descending."
		} else {
			"Sort descending. Click for ascending."
		}

	private fun syncSortDirectionToggle() {
		sortDirectionButton.removeAll()
		sortDirectionButton.iconStyled(sortDirectionIcon())
		sortDirectionButton.title = sortDirectionTitle()
	}

	private fun applySortOrder() {
		val host = tilesElem.getHTMLElement()
		if (host == null || tilesByClass.isEmpty()) {
			renderTiles()
			return
		}
		for (cls in sortedClasses()) {
			val el = tilesByClass[cls.classNum]?.tile?.getHTMLElement() ?: continue
			host.appendChild(el)
		}
	}

	private fun setTileSize(size: TwoDClassTileSize) {
		if (size == tileSize) {
			syncSizeButtons()
			return
		}
		tileSize = size
		Storage.twodClassTileSize = size.id
		Storage.twodClassesImageSize = size.imageSize
		syncSizeButtons()
		renderTiles()
	}

	private fun syncSizeButtons() {
		minusButton.disabled = tileSize == TwoDClassTileSize.ExtraSmall
		plusButton.disabled = tileSize == TwoDClassTileSize.Large
	}

	private fun loadVisibleOverlays(): MutableSet<String> {
		val raw = Storage.twodClassVisibleOverlays
		if (raw != null) {
			val tokens = raw.lineSequence()
				.map { it.trim() }
				.filter { it.isNotEmpty() }
				.toList()
			val versioned = OVERLAY_STORE_VERSION in tokens
			val ids = tokens.filter { it != OVERLAY_STORE_VERSION }.toMutableSet()
			val hadMeta = OVERLAY_METADATA in ids || ids.any { it.startsWith("meta:") }
			ids.removeAll { it.startsWith("meta:") || it == "score" }
			if (hadMeta) {
				ids.add(OVERLAY_METADATA)
			}
			if (!versioned) {
				ids.add(OVERLAY_PILL)
			}
			return ids
		}
		if (Storage.twodClassShowOverlays == false) {
			return mutableSetOf()
		}
		return defaultVisibleOverlayIds()
	}

	private fun defaultVisibleOverlayIds(): MutableSet<String> =
		mutableSetOf(OVERLAY_CLASS, OVERLAY_PARTICLES, OVERLAY_METADATA, OVERLAY_PILL)

	private fun persistVisibleOverlays() {
		Storage.twodClassVisibleOverlays =
			(listOf(OVERLAY_STORE_VERSION) + visibleOverlayIds.sorted()).joinToString("\n")
	}

	private fun isOverlayVisible(id: String): Boolean =
		id in visibleOverlayIds

	private fun setOverlayVisible(id: String, visible: Boolean) {
		if (visible) {
			visibleOverlayIds.add(id)
		} else {
			visibleOverlayIds.remove(id)
		}
		persistVisibleOverlays()
		renderTiles()
	}

	private fun openOverlaysMenu(anchor: HTMLElement) {
		RowActionsMenu.toggleCheckMenu(anchor) { overlayMenuItems() }
	}

	private fun openSelectionMenu(anchor: HTMLElement) {
		RowActionsMenu.toggleCheckMenu(anchor) { selectionMenuItems() }
	}

	private fun selectionMenuItems(): List<RowActionsMenu.Item> {
		val items = mutableListOf(
			RowActionsMenu.Item(
				label = "Selected only",
				checked = showIncludedOnly,
				onClick = {
					showIncludedOnly = !showIncludedOnly
					Storage.twodClassShowIncludedOnly = showIncludedOnly
					syncIncludedOnly()
				}
			),
			RowActionsMenu.Item(label = "", isSeparator = true),
			RowActionsMenu.Item(
				label = "Select all",
				iconClass = "fas fa-check",
				onClick = { onIncludeAll?.invoke() }
			),
			RowActionsMenu.Item(
				label = "Deselect all",
				iconClass = "fas fa-times",
				onClick = { onExcludeAll?.invoke() }
			),
			RowActionsMenu.Item(
				label = "Invert",
				iconClass = "fas fa-exchange-alt",
				onClick = { onInvertSelection?.invoke() }
			)
		)
		if (onRestoreAuto != null) {
			items += RowActionsMenu.Item(
				label = "Restore auto",
				iconClass = "fas fa-undo",
				onClick = { onRestoreAuto?.invoke() }
			)
		}
		return items
	}

	private fun overlayMenuItems(): List<RowActionsMenu.Item> {
		val items = mutableListOf(
			overlayCheckItem(OVERLAY_CLASS, "Class number"),
			overlayCheckItem(OVERLAY_PARTICLES, "Particles"),
			overlayCheckItem(OVERLAY_METADATA, metadataUiLabel())
		)
		if (showPills) {
			items += overlayCheckItem(OVERLAY_PILL, "Selected")
		}
		return items
	}

	private fun overlayCheckItem(id: String, label: String): RowActionsMenu.Item {
		val visible = isOverlayVisible(id)
		return RowActionsMenu.Item(
			label = label,
			checked = visible,
			onClick = { setOverlayVisible(id, !visible) }
		)
	}

	private fun syncIncludedOnly() {
		if (showIncludedOnly) {
			addCssClass("show-included-only")
		} else {
			removeCssClass("show-included-only")
		}
		val anyIncluded = classes.any { it.classNum !in excludedClassNums }
		emptyIncludedElem.visible = showPills && showIncludedOnly && classes.isNotEmpty() && !anyIncluded
	}

	private fun applyExclusionStyles(previous: Set<Int>? = null) {
		val changed = if (previous == null) {
			tilesByClass.keys
		} else {
			(previous - excludedClassNums) + (excludedClassNums - previous)
		}
		for (classNum in changed) {
			val widgets = tilesByClass[classNum] ?: continue
			val excluded = classNum in excludedClassNums
			if (widgets.excluded == excluded) {
				continue
			}
			widgets.excluded = excluded
			if (excluded) {
				widgets.tile.addCssClass("excluded")
			} else {
				widgets.tile.removeCssClass("excluded")
			}
			widgets.frame.title = tileTitle(excluded)
			widgets.status?.let { syncInclusion(it, excluded) }
		}
		syncIncludedOnly()
		rebuildHistogram()
	}

	private fun defaultMetadataLabel(): String =
		when {
			TwoDClassData.DEFAULT_METADATA_LABEL in metadataLabels -> TwoDClassData.DEFAULT_METADATA_LABEL
			metadataLabels.isNotEmpty() -> metadataLabels.first()
			metadataFallbackLabel != null -> metadataFallbackLabel
			else -> TwoDClassData.DEFAULT_METADATA_LABEL
		}

	private fun selectMetadataLabel(label: String) {
		if (label == metadataLabel && OVERLAY_METADATA in visibleOverlayIds) {
			return
		}
		metadataLabel = label
		Storage.twodClassMetadataLabel = metadataLabel
		if (OVERLAY_METADATA !in visibleOverlayIds) {
			visibleOverlayIds.add(OVERLAY_METADATA)
			persistVisibleOverlays()
		}
		renderTiles()
	}

	private fun syncLabelSelect() {
		val labelOptions = metadataLabels.map { it to prettyLabel(it) }
		if (labelSelect.options != labelOptions) {
			labelSelect.options = labelOptions
		}
		val selected = when {
			metadataLabel in metadataLabels -> metadataLabel
			metadataLabels.isNotEmpty() -> defaultMetadataLabel()
			else -> null
		}
		if (selected != null && labelSelect.value != selected) {
			labelSelect.value = selected
		}
		labelSelect.visible = metadataLabels.size > 1
		val hasScores = classes.any { it.classScore != null }
		val metadataSort = "By ${metadataUiLabel()}"
		val sortOptions = TwoDClassSort.values()
			.filter { showPills || it != TwoDClassSort.Included }
			.filter { hasScores || it != TwoDClassSort.Score }
			.map { option ->
				option.id to if (option == TwoDClassSort.Metadata) metadataSort else option.label
			}
		if (sortSelect.options != sortOptions) {
			sortSelect.options = sortOptions
		}
		if (sortSelect.value != sort.id) {
			sortSelect.value = sort.id
		}
	}

	private fun prettyLabel(label: String): String =
		when (label) {
			"3-foldedness", "3-fold symmetry score" -> "3-fold symmetry score"
			"Distance to reference" -> "Distance to reference"
			else -> label.removePrefix("rln").replace(Regex("([a-z])([A-Z])"), "$1 $2")
		}

	private fun metadataUiLabel(): String {
		val names = metadataLabels.map { prettyLabel(it) }.distinct()
		return when {
			names.size == 1 -> names.first()
			names.isEmpty() && metadataFallbackLabel != null -> prettyLabel(metadataFallbackLabel)
			else -> "Metadata"
		}
	}

	private fun metadataValue(cls: TwoDClassData, label: String): Double? {
		val direct = cls.metadata[label]
		if (label == "Occupancy") {
			val percent = cls.metadata["Occupancy percent"]
			// Older iterations stored the unused OCC column, which refine2d leaves at 0.
			if ((direct == null || direct == 0.0) && percent != null) {
				return percent
			}
		}
		return direct
	}

	private fun formatMetadata(value: Double?): String {
		if (value == null) return "—"
		val abs = abs(value)
		return when {
			abs >= 100 -> value.toInt().toString()
			abs >= 10 -> ((value * 10).toInt() / 10.0).toString()
			abs >= 1 -> ((value * 100).toInt() / 100.0).toString()
			abs >= 0.0001 -> ((value * 10000).toInt() / 10000.0).toString()
			abs == 0.0 -> "0"
			else -> {
				val exp = floor(log10(abs)).toInt()
				val mant = value / 10.0.pow(exp.toDouble())
				"${((mant * 100).toInt() / 100.0)}e$exp"
			}
		}
	}

	private fun formatMetadata(label: String, value: Double?): String {
		val number = formatMetadata(value)
		if (value == null) return number
		return when {
			label.contains("EstimatedResolution", ignoreCase = true) -> "$number Å"
			label.contains("Occupancy percent", ignoreCase = true) -> "$number%"
			label.contains("AccuracyRotations", ignoreCase = true) -> "$number°"
			label.contains("AccuracyTranslationsAngst", ignoreCase = true) ||
				label.contains("AccuracyTranslationAngst", ignoreCase = true) -> "$number Å"
			else -> number
		}
	}

	private fun sortedClasses(): List<TwoDClassData> {
		val missing = Double.POSITIVE_INFINITY
		val ascending = when (sort) {
			TwoDClassSort.ClassNum -> classes.sortedBy { it.classNum }
			TwoDClassSort.Particles -> classes.sortedBy { it.numParticles }
			TwoDClassSort.Metadata -> classes.sortedBy { metadataValue(it, metadataLabel) ?: missing }
			TwoDClassSort.Included -> classes.sortedWith(
				compareBy<TwoDClassData> { it.classNum in excludedClassNums }.thenBy { it.classNum }
			)
			TwoDClassSort.Score -> classes.sortedBy { it.classScore ?: missing }
		}
		return if (sortAscending) ascending else ascending.reversed()
	}

	private fun rebuildHistogram() {
		histElem.removeAll()
		val allValues = classes.mapNotNull { metadataValue(it, metadataLabel) }
		if (allValues.isEmpty()) {
			histElem.visible = false
			return
		}
		histElem.visible = true
		val values = if (showPills) {
			classes.filter { it.classNum !in excludedClassNums }
				.mapNotNull { metadataValue(it, metadataLabel) }
		} else {
			allValues
		}
		val min = allValues.minOrNull() ?: 0.0
		val max = allValues.maxOrNull() ?: min
		val nBins = when {
			allValues.size <= 1 -> 1
			allValues.size < 20 -> 16
			allValues.size < 100 -> 28
			else -> 40
		}
		val bins = IntArray(nBins)
		val span = if (max <= min) 1.0 else max - min
		for (v in values) {
			val i = if (max <= min) {
				0
			} else {
				(((v - min) / span) * nBins).toInt().coerceIn(0, nBins - 1)
			}
			bins[i]++
		}
		val allBins = IntArray(nBins)
		for (v in allValues) {
			val i = if (max <= min) 0 else (((v - min) / span) * nBins).toInt().coerceIn(0, nBins - 1)
			allBins[i]++
		}
		val peak = allBins.maxOrNull()?.coerceAtLeast(1) ?: 1
		val label = metadataLabel
		histElem.title = if (showPills) {
			"${prettyLabel(label)}: ${formatMetadata(label, min)} – ${formatMetadata(label, max)} (${values.size} of ${allValues.size} selected)"
		} else {
			"${prettyLabel(label)}: ${formatMetadata(label, min)} – ${formatMetadata(label, max)}"
		}
		val bars = bins.mapIndexed { i, count ->
			val pct = if (count <= 0) 0 else ((count.toDouble() / peak) * 100.0).coerceAtLeast(6.0).toInt()
			val binLo = min + (if (max <= min) 0.0 else span) * i / nBins
			val binHi = min + (if (max <= min) 0.0 else span) * (i + 1) / nBins
			pct to "${formatMetadata(label, binLo)} – ${formatMetadata(label, binHi)}: $count"
		}
		for ((pct, tip) in bars) {
			histElem.div(classes = setOf("hist-bar")) {
				setStyle("height", "$pct%")
				title = tip
			}
		}
	}

	fun renderTiles() = batch { renderTilesNow() }

	private fun renderTilesNow() {
		syncLabelSelect()
		syncSizeButtons()
		rebuildHistogram()
		tilesByClass.clear()
		tilesElem.removeAll()
		tilesElem.setSizeClass()
		if (classes.isEmpty()) {
			tilesElem.div(emptyMessage, classes = setOf("empty"))
			syncIncludedOnly()
			return
		}
		val urlOf = imageUrl
		val size = tileSize.imageSize
		val pills = showPills
		val toggle = onToggle
		val inspect = onInspect
		val showClass = isOverlayVisible(OVERLAY_CLASS)
		val showParticles = isOverlayVisible(OVERLAY_PARTICLES)
		val showMetadata = isOverlayVisible(OVERLAY_METADATA)
		val showPill = pills && isOverlayVisible(OVERLAY_PILL)
		val selectedMeta = metadataLabel
		for (cls in sortedClasses()) {
			val excluded = cls.classNum in excludedClassNums
			val particleLabel = if (cls.numParticles == 1) {
				"1 particle"
			} else {
				"${cls.numParticles.formatWithDigitGroupsSeparator()} particles"
			}
			val tile = Div(classes = setOf("class-tile") + if (excluded) setOf("excluded") else emptySet())
			val frame = Div(classes = setOf("frame"))
			if (pills) {
				frame.title = tileTitle(excluded)
				frame.onClick { toggle?.invoke(cls) }
				frame.onEvent {
					contextmenu = { event ->
						event.preventDefault()
						event.stopPropagation()
						frame.getHTMLElement()?.let { openRangeMenu(it, cls) }
					}
				}
			}
			val image = frame.image(urlOf(cls.classNum, size))
			image.setAttribute("loading", "lazy")
			image.setAttribute("decoding", "async")
			image.keepImageOnTransientError(size)
			val status = if (showPill) {
				Span(classes = setOf("class-status")).also { syncInclusion(it, excluded) }
			} else {
				null
			}
			if (status != null) {
				frame.add(status)
			}
			if (inspect != null) {
				val mapBadge = Span("3D", classes = setOf("ref-badge"))
				mapBadge.title = "Open this class map"
				mapBadge.onClick { event ->
					event.stopPropagation()
					inspect.invoke(cls)
				}
				frame.add(mapBadge)
			}
			val refBadge = if (showReference) {
				Span("Ref", classes = setOf("ref-badge")).also { badge ->
					badge.title = "Reference class. Click another included class to move the reference."
					badge.onClick { event ->
						event.stopPropagation()
						if (cls.classNum !in excludedClassNums) {
							onSetReference?.invoke(cls)
						}
					}
					frame.add(badge)
				}
			} else {
				null
			}
			if (showClass) {
				frame.span("Class ${cls.classNum}", classes = setOf("thumbnail-overlay"))
			}
			if (showMetadata || showParticles) {
				val metaText = formatMetadata(selectedMeta, metadataValue(cls, selectedMeta))
				frame.div(classes = setOf("label")) {
					if (showMetadata) {
						span(metaText, classes = setOf("metadata"))
					}
					if (showParticles) {
						span(particleLabel, classes = setOf("particles"))
					}
				}
			}
			tile.add(frame)
			classDownload?.invoke(cls.classNum)?.let { badge ->
				badge.addCssClass("class-mrc-download")
				tile.add(badge)
				badge.load()
			}
			tilesElem.add(tile)
			tilesByClass[cls.classNum] = TileWidgets(tile, frame, status, refBadge, excluded)
		}
		applyReferenceStyles()
		syncIncludedOnly()
	}

	private fun Div.setSizeClass() {
		TwoDClassTileSize.values().forEach { removeCssClass(it.cssClass) }
		addCssClass(this@TwoDClassGallery.tileSize.cssClass)
	}

	private fun Image.keepImageOnTransientError(imageSize: ImageSize) {
		var loaded = false
		onEvent {
			load = { loaded = true }
			error = {
				if (!loaded) {
					src = "/img/placeholder/${imageSize.id}"
				}
			}
		}
	}

	private fun tileTitle(excluded: Boolean): String =
		if (excluded) {
			"Click to select. Right-click for more selection options."
		} else {
			"Click to deselect. Right-click for more selection options."
		}

	private fun visibleSortedClasses(): List<TwoDClassData> {
		val ordered = sortedClasses()
		return if (showIncludedOnly) {
			ordered.filter { it.classNum !in excludedClassNums }
		} else {
			ordered
		}
	}

	private fun selectOnly(cls: TwoDClassData) {
		onSelectOnly?.invoke(cls) ?: run {
			val others = classes.map { it.classNum }.filter { it != cls.classNum }
			onDeselectRange?.invoke(others)
			if (cls.classNum in excludedClassNums) {
				onSelectRange?.invoke(listOf(cls.classNum))
			}
		}
	}

	private fun openRangeMenu(anchor: HTMLElement, cls: TwoDClassData) {
		val ordered = visibleSortedClasses()
		val index = ordered.indexOfFirst { it.classNum == cls.classNum }
		if (index < 0) {
			return
		}
		val before = ordered.take(index).map { it.classNum }
		val after = ordered.drop(index + 1).map { it.classNum }
		RowActionsMenu.closeOpen()
		val items = mutableListOf<RowActionsMenu.Item>()
		if (showReference && cls.classNum !in excludedClassNums) {
			items += RowActionsMenu.Item(
				label = "Set as reference",
				iconClass = "fas fa-star",
				onClick = { onSetReference?.invoke(cls) }
			)
			items += RowActionsMenu.Item(label = "", isSeparator = true)
		}
		val othersSelected = classes.any { it.classNum != cls.classNum && it.classNum !in excludedClassNums }
		items += RowActionsMenu.Item(
			label = "Select only this class",
			iconClass = "fas fa-dot-circle",
			enabled = othersSelected || cls.classNum in excludedClassNums,
			onClick = { selectOnly(cls) }
		)
		items += RowActionsMenu.Item(label = "", isSeparator = true)
		items += listOf(
				RowActionsMenu.Item(
					label = "Select all before",
					iconClass = "fas fa-arrow-up",
					enabled = before.isNotEmpty(),
					onClick = { onSelectRange?.invoke(before) }
				),
				RowActionsMenu.Item(
					label = "Deselect all before",
					iconClass = "fas fa-arrow-up",
					enabled = before.isNotEmpty(),
					onClick = { onDeselectRange?.invoke(before) }
				),
				RowActionsMenu.Item(label = "", isSeparator = true),
				RowActionsMenu.Item(
					label = "Select all after",
					iconClass = "fas fa-arrow-down",
					enabled = after.isNotEmpty(),
					onClick = { onSelectRange?.invoke(after) }
				),
				RowActionsMenu.Item(
					label = "Deselect all after",
					iconClass = "fas fa-arrow-down",
					enabled = after.isNotEmpty(),
					onClick = { onDeselectRange?.invoke(after) }
				)
		)
		RowActionsMenu.toggle(anchor, items)
	}

	private fun applyReferenceStyles() {
		if (!showReference) return
		val ref = referenceClassNum
		for ((classNum, widgets) in tilesByClass) {
			val isRef = ref != null && classNum == ref && classNum !in excludedClassNums
			if (isRef) {
				widgets.tile.addCssClass("is-reference")
			} else {
				widgets.tile.removeCssClass("is-reference")
			}
			widgets.refBadge?.visible = isRef
		}
	}

	private fun syncInclusion(status: Span, excluded: Boolean) {
		val alreadyExcluded = status.hasCssClass("excluded")
		val alreadyIncluded = status.hasCssClass("included")
		status.title = tileTitle(excluded)
		status.setAttribute("aria-label", if (excluded) "Deselected" else "Selected")
		if (excluded && alreadyExcluded && !alreadyIncluded) {
			return
		}
		if (!excluded && alreadyIncluded && !alreadyExcluded) {
			return
		}
		if (excluded) {
			status.addCssClass("excluded")
			status.removeCssClass("included")
		} else {
			status.addCssClass("included")
			status.removeCssClass("excluded")
		}
		status.removeAll()
		status.iconStyled(if (excluded) "fas fa-times" else "fas fa-check")
	}

	private class TileWidgets(
		val tile: Div,
		val frame: Div,
		val status: Span?,
		val refBadge: Span? = null,
		var excluded: Boolean = false
	)
}
