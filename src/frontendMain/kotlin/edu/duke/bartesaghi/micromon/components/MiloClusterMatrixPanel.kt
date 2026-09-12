package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.components.forms.BodySelectInput
import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.iconStyled
import edu.duke.bartesaghi.micromon.ifNonExistentUsePlaceholder
import edu.duke.bartesaghi.micromon.onClick
import edu.duke.bartesaghi.micromon.reportError
import edu.duke.bartesaghi.micromon.services.ITomographyMiloEvalService
import edu.duke.bartesaghi.micromon.services.ImageSize
import edu.duke.bartesaghi.micromon.services.MiloClusterInfo
import edu.duke.bartesaghi.micromon.services.MiloClusterSelection
import edu.duke.bartesaghi.micromon.services.Services
import io.kvision.core.onEvent
import io.kvision.html.Button
import io.kvision.html.Div
import io.kvision.html.Span
import io.kvision.html.div
import io.kvision.html.image
import io.kvision.html.span
import js.getHTMLElement
import org.w3c.dom.HTMLElement


private enum class MiloClusterSort(val id: String, val label: String) {
	ClusterNum("cluster", "By cluster number"),
	Particles("particles", "By particle count");

	companion object {
		fun fromId(id: String?): MiloClusterSort =
			values().find { it.id == id } ?: ClusterNum
	}

	val defaultAscending: Boolean
		get() = this == ClusterNum
}

private const val OVERLAY_CLUSTER = "cluster"
private const val OVERLAY_PARTICLES = "particles"
private const val OVERLAY_PILL = "include"

private enum class MiloClusterRowSize(
	val id: String,
	val cssClass: String,
	val imageSize: ImageSize
) {
	ExtraSmall("xs", "size-xs", ImageSize.Medium),
	Small("small", "size-small", ImageSize.Medium),
	Medium("medium", "size-medium", ImageSize.Large),
	Large("large", "size-large", ImageSize.XLarge);

	companion object {
		fun fromId(id: String?): MiloClusterRowSize? =
			values().find { it.id == id }

		fun fromStorage(): MiloClusterRowSize =
			fromId(Storage.miloClusterRowSize) ?: Small
	}

	fun smaller(): MiloClusterRowSize =
		values().getOrElse(ordinal - 1) { ExtraSmall }

	fun larger(): MiloClusterRowSize =
		values().getOrElse(ordinal + 1) { Large }
}


/**
 * Per-row nearest-neighbor matrix with 2D-class-style selection:
 * sort, invert, right-click ranges, stats, row size, and selected-only.
 */
class MiloClusterMatrixPanel(
	private val jobId: String,
	clusters: List<MiloClusterInfo>,
	initialSelected: List<Int>,
	private val writable: Boolean
) : Div(classes = setOf("milo-cluster-matrix-panel", "two-d-class-gallery")) {

	private var clusters: List<MiloClusterInfo> = clusters
	private var selected: Set<Int> = initialSelected.toSet()
	private var sort: MiloClusterSort = MiloClusterSort.fromId(Storage.miloClusterSort)
	private var sortAscending: Boolean = Storage.miloClusterSortAscending ?: sort.defaultAscending
	private var rowSize: MiloClusterRowSize = MiloClusterRowSize.fromStorage()
	private var showSelectedOnly: Boolean = Storage.miloClusterShowSelectedOnly == true
	private val visibleOverlayIds: MutableSet<String> = loadVisibleOverlays()
	private var saving = false

	private val toolbar = Div(classes = setOf("gallery-toolbar", "selection"))
	private val statsElem = Div(classes = setOf("search-results", "selection-status"))
	private val rowsElem = Div(classes = setOf("milo-cluster-rows"))
	private val emptySelectedElem = Div("No selected clusters", classes = setOf("empty"))
	private val rowsByCluster = HashMap<Int, RowWidgets>()

	private val sortSelect = BodySelectInput(
		options = MiloClusterSort.values().map { it.id to it.label },
		value = sort.id,
		classes = setOf("sort-order", "form-control")
	).apply {
		title = "Sort clusters"
	}
	private val sortDirectionButton = Div(classes = setOf("sort-direction")).apply {
		title = this@MiloClusterMatrixPanel.sortDirectionTitle()
		setAttribute("role", "button")
		iconStyled(this@MiloClusterMatrixPanel.sortDirectionIcon())
	}
	private val overlaysButton = Button("", icon = "fas fa-layer-group", classes = setOf("toolbar-action", "toolbar-icon-action", "overlay-picker")).apply {
		title = "Overlays"
	}
	private val selectionButton = Button("", icon = "fas fa-check-square", classes = setOf("toolbar-action", "toolbar-icon-action", "selection-picker")).apply {
		title = "Class selection"
	}
	private val minusButton = Button("", icon = "fas fa-minus", classes = setOf("btn-primary-chip", "panel-control-btn")).apply {
		title = "Smaller rows"
	}
	private val plusButton = Button("", icon = "fas fa-plus", classes = setOf("btn-primary-chip", "panel-control-btn")).apply {
		title = "Larger rows"
	}

	init {
		if (!writable) {
			addCssClass("milo-cluster-readonly")
		}

		sortSelect.onEvent {
			change = {
				val next = MiloClusterSort.fromId(sortSelect.value)
				if (next != this@MiloClusterMatrixPanel.sort) {
					this@MiloClusterMatrixPanel.sort = next
					this@MiloClusterMatrixPanel.sortAscending = next.defaultAscending
					Storage.miloClusterSort = next.id
					Storage.miloClusterSortAscending = this@MiloClusterMatrixPanel.sortAscending
					this@MiloClusterMatrixPanel.syncSortDirectionToggle()
				}
				this@MiloClusterMatrixPanel.renderRows()
			}
		}
		sortDirectionButton.onClick { event ->
			event.preventDefault()
			event.stopPropagation()
			event.stopImmediatePropagation()
			sortAscending = !sortAscending
			Storage.miloClusterSortAscending = sortAscending
			syncSortDirectionToggle()
			applySortOrder()
		}
		minusButton.onClick { setRowSize(rowSize.smaller()) }
		plusButton.onClick { setRowSize(rowSize.larger()) }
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
					add(this@MiloClusterMatrixPanel.sortSelect)
					add(this@MiloClusterMatrixPanel.sortDirectionButton)
				}
				add(this@MiloClusterMatrixPanel.overlaysButton)
				add(this@MiloClusterMatrixPanel.selectionButton)
				div(classes = setOf("resize-stepper")) {
					add(this@MiloClusterMatrixPanel.minusButton)
					add(this@MiloClusterMatrixPanel.plusButton)
				}
			}
		}

		add(toolbar)
		add(statsElem)
		add(rowsElem)
		emptySelectedElem.visible = false
		add(emptySelectedElem)

		syncSizeButtons()
		syncSelectedOnly()
		renderRows()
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

	private fun setRowSize(size: MiloClusterRowSize) {
		if (size == rowSize) {
			syncSizeButtons()
			return
		}
		rowSize = size
		Storage.miloClusterRowSize = size.id
		syncSizeButtons()
		renderRows()
	}

	private fun syncSizeButtons() {
		minusButton.disabled = rowSize == MiloClusterRowSize.ExtraSmall
		plusButton.disabled = rowSize == MiloClusterRowSize.Large
	}

	private fun selectionActionsEnabled(): Boolean =
		writable && clusters.isNotEmpty() && !saving

	private fun sortedClusters(): List<MiloClusterInfo> {
		val ascending = when (sort) {
			MiloClusterSort.ClusterNum -> clusters.sortedBy { it.clusterNum }
			MiloClusterSort.Particles -> clusters.sortedWith(
				compareBy<MiloClusterInfo> { it.numParticles }.thenBy { it.clusterNum }
			)
		}
		return if (sortAscending) ascending else ascending.reversed()
	}

	private fun visibleSortedClusters(): List<MiloClusterInfo> {
		val ordered = sortedClusters()
		return if (showSelectedOnly) {
			ordered.filter { it.clusterNum in selected }
		} else {
			ordered
		}
	}

	private fun applySortOrder() {
		val host = rowsElem.getHTMLElement()
		if (host == null || rowsByCluster.isEmpty()) {
			renderRows()
			return
		}
		for (cluster in sortedClusters()) {
			val el = rowsByCluster[cluster.clusterNum]?.row?.getHTMLElement() ?: continue
			host.appendChild(el)
		}
	}

	private fun renderRows() {
		rowsElem.removeAll()
		rowsByCluster.clear()
		rowsElem.setSizeClass()
		if (clusters.isEmpty()) {
			rowsElem.div("Run this block to enable cluster selection.", classes = setOf("milo-cluster-hint"))
			updateStats()
			return
		}
		val size = rowSize.imageSize
		val showCluster = isOverlayVisible(OVERLAY_CLUSTER)
		val showParticles = isOverlayVisible(OVERLAY_PARTICLES)
		val showPill = isOverlayVisible(OVERLAY_PILL)
		for (cluster in sortedClusters()) {
			val excluded = cluster.clusterNum !in selected
			val row = Div(classes = setOf("milo-cluster-row") + if (excluded) setOf("excluded") else emptySet())
			val frame = Div(classes = setOf("frame"))
			frame.title = rowTitle(excluded)
			if (writable) {
				frame.onClick {
					toggleCluster(cluster.clusterNum)
				}
				frame.onEvent {
					contextmenu = { event ->
						event.preventDefault()
						event.stopPropagation()
						frame.getHTMLElement()?.let { openRangeMenu(it, cluster) }
					}
				}
			}
			val img = frame.image(
				ITomographyMiloEvalService.results2dLabelsMatrixRowPath(jobId, cluster.clusterNum, size),
				classes = setOf("full-width-image")
			)
			img.ifNonExistentUsePlaceholder(size)

			val status = if (showPill) {
				Span(classes = setOf("class-status")).also { syncInclusion(it, excluded) }
			} else {
				null
			}
			if (status != null) {
				frame.add(status)
			}
			if (showCluster) {
				// Cluster IDs stay 1-based for selection and image paths; labels are 0-based.
				frame.span("Cluster ${cluster.clusterNum - 1}", classes = setOf("thumbnail-overlay"))
			}
			if (showParticles) {
				val particleLabel = if (cluster.numParticles == 1) {
					"1 particle"
				} else {
					"${cluster.numParticles.formatWithDigitGroupsSeparator()} particles"
				}
				frame.div(classes = setOf("label")) {
					span(particleLabel, classes = setOf("particles"))
				}
			}

			row.add(frame)
			rowsElem.add(row)
			rowsByCluster[cluster.clusterNum] = RowWidgets(row, frame, status)
		}
		syncSelectedOnly()
		updateStats()
	}

	private fun Div.setSizeClass() {
		MiloClusterRowSize.values().forEach { removeCssClass(it.cssClass) }
		addCssClass(this@MiloClusterMatrixPanel.rowSize.cssClass)
	}

	private fun rowTitle(excluded: Boolean): String =
		if (excluded) {
			"Click to select. Right-click to select or deselect a range."
		} else {
			"Click to deselect. Right-click to select or deselect a range."
		}

	private fun toggleCluster(clusterNum: Int) {
		val next = selected.toMutableSet()
		if (clusterNum in next) {
			next.remove(clusterNum)
		} else {
			next.add(clusterNum)
		}
		saveSelection(next.toList())
	}

	private fun openRangeMenu(anchor: HTMLElement, cluster: MiloClusterInfo) {
		val ordered = visibleSortedClusters()
		val index = ordered.indexOfFirst { it.clusterNum == cluster.clusterNum }
		if (index < 0) {
			return
		}
		val before = ordered.take(index).map { it.clusterNum }
		val after = ordered.drop(index + 1).map { it.clusterNum }
		RowActionsMenu.closeOpen()
		RowActionsMenu.toggle(
			anchor,
			listOf(
				RowActionsMenu.Item(
					label = "Select all before",
					iconClass = "fas fa-arrow-up",
					enabled = before.isNotEmpty(),
					onClick = { selectRange(before) }
				),
				RowActionsMenu.Item(
					label = "Deselect all before",
					iconClass = "fas fa-arrow-up",
					enabled = before.isNotEmpty(),
					onClick = { deselectRange(before) }
				),
				RowActionsMenu.Item(label = "", isSeparator = true),
				RowActionsMenu.Item(
					label = "Select all after",
					iconClass = "fas fa-arrow-down",
					enabled = after.isNotEmpty(),
					onClick = { selectRange(after) }
				),
				RowActionsMenu.Item(
					label = "Deselect all after",
					iconClass = "fas fa-arrow-down",
					enabled = after.isNotEmpty(),
					onClick = { deselectRange(after) }
				)
			)
		)
	}

	private fun selectRange(clusterNums: List<Int>) {
		saveSelection((selected + clusterNums).toList())
	}

	private fun deselectRange(clusterNums: List<Int>) {
		saveSelection((selected - clusterNums.toSet()).toList())
	}

	private fun applySelectionStyles() {
		for ((clusterNum, widgets) in rowsByCluster) {
			val excluded = clusterNum !in selected
			if (excluded) {
				widgets.row.addCssClass("excluded")
			} else {
				widgets.row.removeCssClass("excluded")
			}
			widgets.frame.title = rowTitle(excluded)
			widgets.status?.let { syncInclusion(it, excluded) }
		}
		syncSelectedOnly()
		updateStats()
	}

	private fun syncSelectedOnly() {
		if (showSelectedOnly) {
			addCssClass("show-included-only")
		} else {
			removeCssClass("show-included-only")
		}
		val anySelected = clusters.any { it.clusterNum in selected }
		emptySelectedElem.visible = showSelectedOnly && clusters.isNotEmpty() && !anySelected
	}

	private fun updateStats() {
		if (clusters.isEmpty()) {
			statsElem.visible = false
			return
		}
		val selectedClusters = clusters.filter { it.clusterNum in selected }
		val selectedParticles = selectedClusters.sumOf { it.numParticles }
		val totalParticles = clusters.sumOf { it.numParticles }
		val clusterBit = if (selectedClusters.size == 1) "cluster" else "clusters"
		val particleBit = if (totalParticles > 0) {
			", ${selectedParticles.formatWithDigitGroupsSeparator()} of ${totalParticles.formatWithDigitGroupsSeparator()} particles"
		} else {
			""
		}
		statsElem.content = "${selectedClusters.size} of ${clusters.size} $clusterBit selected$particleBit"
		statsElem.visible = true
	}

	private fun syncInclusion(status: Span, excluded: Boolean) {
		status.setAttribute("aria-label", if (excluded) "Deselected" else "Selected")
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

	private fun saveSelection(clusterNums: List<Int>) {
		if (saving || !writable) {
			return
		}
		saving = true
		val valid = clusters.map { it.clusterNum }.toSet()
		selected = clusterNums.filter { it in valid }.toSet()
		applySelectionStyles()
		AppScope.launch {
			try {
				val result: MiloClusterSelection = Services.tomographyMiloEval.setSelectedClusters(jobId, selected.toList())
				if (result.clusters.isNotEmpty()) {
					clusters = result.clusters
				}
				selected = result.selectedClusters.toSet()
				applySelectionStyles()
			} catch (t: Throwable) {
				t.reportError("Failed to save cluster selection")
			} finally {
				saving = false
			}
		}
	}

	private fun loadVisibleOverlays(): MutableSet<String> {
		val raw = Storage.miloClusterVisibleOverlays
		if (raw != null) {
			return raw.lineSequence()
				.map { it.trim() }
				.filter { it.isNotEmpty() }
				.toMutableSet()
		}
		return mutableSetOf(OVERLAY_CLUSTER, OVERLAY_PARTICLES, OVERLAY_PILL)
	}

	private fun persistVisibleOverlays() {
		Storage.miloClusterVisibleOverlays = visibleOverlayIds.sorted().joinToString("\n")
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
		renderRows()
	}

	private fun openOverlaysMenu(anchor: HTMLElement) {
		RowActionsMenu.toggleCheckMenu(anchor) { overlayMenuItems() }
	}

	private fun openSelectionMenu(anchor: HTMLElement) {
		RowActionsMenu.toggleCheckMenu(anchor) { selectionMenuItems() }
	}

	private fun selectionMenuItems(): List<RowActionsMenu.Item> {
		val canEdit = selectionActionsEnabled()
		return listOf(
			RowActionsMenu.Item(
				label = "Selected only",
				checked = showSelectedOnly,
				onClick = {
					showSelectedOnly = !showSelectedOnly
					Storage.miloClusterShowSelectedOnly = showSelectedOnly
					syncSelectedOnly()
				}
			),
			RowActionsMenu.Item(label = "", isSeparator = true),
			RowActionsMenu.Item(
				label = "Select all",
				iconClass = "fas fa-check",
				enabled = canEdit,
				onClick = { saveSelection(clusters.map { it.clusterNum }) }
			),
			RowActionsMenu.Item(
				label = "Deselect all",
				iconClass = "fas fa-times",
				enabled = canEdit,
				onClick = { saveSelection(emptyList()) }
			),
			RowActionsMenu.Item(
				label = "Invert",
				iconClass = "fas fa-exchange-alt",
				enabled = canEdit,
				onClick = {
					val all = clusters.map { it.clusterNum }.toSet()
					saveSelection((all - selected).toList())
				}
			)
		)
	}

	private fun overlayMenuItems(): List<RowActionsMenu.Item> =
		listOf(
			overlayCheckItem(OVERLAY_CLUSTER, "Cluster number"),
			overlayCheckItem(OVERLAY_PARTICLES, "Particles"),
			overlayCheckItem(OVERLAY_PILL, "Selected")
		)

	private fun overlayCheckItem(id: String, label: String): RowActionsMenu.Item {
		val visible = isOverlayVisible(id)
		return RowActionsMenu.Item(
			label = label,
			checked = visible,
			onClick = { setOverlayVisible(id, !visible) }
		)
	}

	private class RowWidgets(
		val row: Div,
		val frame: Div,
		val status: Span?
	)
}
