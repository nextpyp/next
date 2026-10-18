package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.BodySelectInput
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.WorkflowData
import edu.duke.bartesaghi.micromon.services.ImageSize
import edu.duke.bartesaghi.micromon.services.ProjectData
import io.kvision.core.onEvent
import io.kvision.form.text.TextInput
import io.kvision.html.*
import kotlinext.js.jsObject
import org.w3c.dom.HTMLElement
import kotlin.js.Date


/**
 * Row data for one block (job) in the project blocks table.
 * Block names use the form "B??-name" where ?? is the block number; number and name are stored separately.
 */
data class BlockRow(
	val jobId: String,
	/** Block number (e.g. "1", "2"); null if not set */
	val blockNumber: String?,
	/** Block name without the "B??-" prefix */
	val blockName: String,
	/** Display name with number prefix (e.g. "B01-name") */
	val numberedName: String,
	val typeName: String,
	val typeIconClass: String,
	val lastRunTimestamp: Long?,
	val status: Node.Status,
	/** URL path to block view, or null if this block has no dedicated view */
	val blockPath: String?,
	/** Filesystem path of the block (job directory) */
	val filesystemPath: String,
	/** Representative thumbnail URL(s); first is used for list thumb */
	val thumbnailUrls: List<String> = emptyList(),
	/** Source diagram node — used for Add Block / Run actions */
	val node: Node,
)

/**
 * List of all blocks in a project — same visual language as Dashboard/Sessions lists.
 */
class BlocksTable(
	val project: ProjectData,
	val rows: List<BlockRow>,
	val onRename: ((jobId: String, currentName: String) -> Unit)? = null,
	val onCopy: ((jobId: String) -> Unit)? = null,
	val onEdit: ((jobId: String) -> Unit)? = null,
	val onErase: ((jobId: String) -> Unit)? = null,
	val onDelete: ((jobId: String) -> Unit)? = null,
	val onRun: ((jobId: String) -> Unit)? = null,
	/** Switches to the graph view and pulses the block where it sits. */
	val onRevealInGraph: ((jobId: String) -> Unit)? = null,
	/** Switches to the graph view and zooms onto the block. */
	val onFocusInGraph: ((jobId: String) -> Unit)? = null,
	val onAddBlock: ((
		inConfig: NodeConfig,
		outNode: Node,
		outData: NodeConfig.Data,
		inData: NodeConfig.Data,
	) -> Unit)? = null,
	val onAddWorkflow: ((
		workflow: WorkflowData,
		outNode: Node,
		outData: NodeConfig.Data,
		inData: NodeConfig.Data,
	) -> Unit)? = null,
	var onSelectionChanged: ((BlockRow?) -> Unit)? = null,
) : Div(classes = setOf("filter-table", "blocks-table")) {

	enum class SortOrder(
		override val id: String,
		val label: String
	) : Identified {
		Number("number", "Number"),
		Name("name", "Name"),
		Type("type", "Type"),
		Status("status", "Status"),
		LastRun("lastrun", "Last run");

		companion object {
			operator fun get(id: String?): SortOrder? = values().find { it.id == id }
		}

		val defaultAscending: Boolean
			get() = when (this) {
				Number, Name, Type, Status -> true
				LastRun -> false
			}
	}

	private var currentSort: SortOrder = Storage.blocksSortOrder ?: SortOrder.Number
	private var sortAscending: Boolean = Storage.blocksSortAscending
		?: currentSort.defaultAscending
	var selectedJobId: String? = null
		private set
	/** Matches [Storage.blocksFilterRevision] when this view's filters and sort are up to date. */
	private var lastSyncedFilterRevision: Int = Storage.blocksFilterRevision
	/** True while the filter controls are being set from Storage, so handlers don't write back. */
	private var syncingFilters: Boolean = false

	private val listColumns = listOf(
		ResizableListColumns.Column(defaultPx = 110, minPx = 80),
		ResizableListColumns.Column(defaultPx = 300, minPx = 140),
		ResizableListColumns.Column(defaultPx = 140, minPx = 80),
		ResizableListColumns.Column(defaultPx = 110, minPx = 70),
		ResizableListColumns.Column(defaultPx = 120, minPx = 70),
		ResizableListColumns.Column(defaultPx = 72, minPx = 56, maxPx = 100, resizable = false),
	)

	private val typeSelect: BodySelectInput
	private val stateSelect: BodySelectInput
	private val sortSelect: BodySelectInput
	private val nameSearchInput: TextInput
	private val filterCountSpan: Span
	private val starredOnlyToggle = LabeledToggle(
		value = Storage.showStarredBlocksOnly == true,
		title = "Show only starred blocks",
		classes = setOf("labeled-toggle", "starred-only-toggle"),
		starLabel = true
	)
	private val blockSizeElem = Div(classes = setOf("project-size-readout", "block-size-readout")).apply {
		visible = false
	}
	private val listElem: Div
	private val starButtonsByJobId = mutableMapOf<String, Span>()
	private val rowElemsByJobId = mutableMapOf<String, Div>()
	/** Matches [Storage.starredBlocksRevision] when this view’s stars are up to date. */
	private var lastSyncedStarredRevision: Int = -1

	init {
		val typeOptions = listOf("" to "All Types") + rows.map { it.typeName }.distinct().sorted()
			.filter { !it.equals("Time", ignoreCase = true) && !it.equals("By Time", ignoreCase = true) }
			.map { it to it }
		val stateOptions = listOf(
			"" to "All States",
			"changed" to "Changed",
			"waiting" to "Waiting",
			"running" to "Running",
			"ended" to "Ended"
		)

		typeSelect = BodySelectInput(
			options = typeOptions,
			value = Storage.blocksFilterValue(Storage.blocksTypeFilter, typeOptions),
			classes = setOf("type-filter", "form-control")
		)
		stateSelect = BodySelectInput(
			options = stateOptions,
			value = Storage.blocksFilterValue(Storage.blocksStateFilter, stateOptions),
			classes = setOf("state-filter", "form-control")
		)
		sortSelect = BodySelectInput(
			options = listOf(
				"number" to "By Number",
				"name" to "By Name",
				"type" to "By Type",
				"status" to "By Status",
				"lastrun" to "By Last run"
			),
			value = currentSort.id,
			classes = setOf("sort-order", "form-control")
		)
		nameSearchInput = TextInput(classes = setOf("search-box")).apply {
			placeholder = "Search blocks…"
		}
		filterCountSpan = Span("Showing ${rows.size} of ${rows.size} blocks", classes = setOf("search-results"))

		div(classes = setOf("selection")) {
			div(classes = setOf("dashboard-filters")) {
				div(classes = setOf("search-box-container")).apply {
					add(this@BlocksTable.nameSearchInput)
					iconStyled("fas fa-search", classes = setOf("search-box-icon"))
				}
				div(classes = setOf("search-second-container")).apply {
					add(this@BlocksTable.typeSelect)
					add(this@BlocksTable.stateSelect)
					add(this@BlocksTable.sortSelect)
					add(this@BlocksTable.starredOnlyToggle)
					add(this@BlocksTable.filterCountSpan)
				}
				add(this@BlocksTable.blockSizeElem)
			}
		}

		listElem = div(classes = setOf("blocks-list", "blocks-table-body"))

		nameSearchInput.onEvent {
			input = { renderList() }
			change = { renderList() }
		}
		typeSelect.onEvent {
			change = {
				if (!syncingFilters) {
					Storage.blocksTypeFilter = typeSelect.value?.takeIf { it.isNotEmpty() }
					noteFilterChanged()
					renderList()
				}
			}
		}
		stateSelect.onEvent {
			change = {
				if (!syncingFilters) {
					Storage.blocksStateFilter = stateSelect.value?.takeIf { it.isNotEmpty() }
					noteFilterChanged()
					renderList()
				}
			}
		}
		starredOnlyToggle.onChange = { starredOnly ->
			Storage.showStarredBlocksOnly = starredOnly
			Storage.noteStarredBlocksChanged()
			lastSyncedStarredRevision = Storage.starredBlocksRevision
			renderList()
		}
		sortSelect.onEvent {
			change = {
				val order = SortOrder[sortSelect.value] ?: SortOrder.Number
				if (!syncingFilters && order != currentSort) {
					currentSort = order
					sortAscending = order.defaultAscending
					persistSort()
					renderList()
				}
			}
		}

		addAfterInsertHook {
			installColumnResize()
		}

		renderList()
		lastSyncedStarredRevision = Storage.starredBlocksRevision
	}

	private fun installColumnResize() {
		ResizableListColumns.applyToList(
			listRoot = listElem,
			columns = listColumns,
			loadWidths = { ResizableListColumns.parseStored(Storage.blocksListColumnWidths) },
			saveWidths = { Storage.blocksListColumnWidths = ResizableListColumns.formatStored(it) },
		)
	}

	private fun persistSort() {
		Storage.blocksSortOrder = currentSort
		Storage.blocksSortAscending = sortAscending
		noteFilterChanged()
	}

	private fun noteFilterChanged() {
		Storage.noteBlocksFilterChanged()
		lastSyncedFilterRevision = Storage.blocksFilterRevision
	}

	fun clearSelectionMeta() {
		clearSelectionSize()
	}

	fun showSelectionSizeCalculating() {
		blockSizeElem.visible = true
		blockSizeElem.removeAll()
		blockSizeElem.div(classes = setOf("project-size-label")) {
			content = "Block Size"
		}
		val valueElem = blockSizeElem.div(classes = setOf("project-size-value"))
		valueElem.span("Calculating…", classes = setOf("project-size-sizer"))
		valueElem.span("Calculating…", classes = setOf("project-size-calculating"))
	}

	fun setSelectionSize(sizeBytes: Long?) {
		blockSizeElem.visible = true
		blockSizeElem.removeAll()
		blockSizeElem.div(classes = setOf("project-size-label")) {
			content = "Block Size"
		}
		val valueElem = blockSizeElem.div(classes = setOf("project-size-value"))
		valueElem.span("Calculating…", classes = setOf("project-size-sizer"))
		valueElem.span(
			sizeBytes?.toBytesString() ?: "???",
			classes = setOf("project-size-bytes")
		)
	}

	fun clearSelectionSize() {
		blockSizeElem.removeAll()
		blockSizeElem.visible = false
	}

	fun deselect() {
		if (selectedJobId == null) return
		rowElemsByJobId[selectedJobId]?.removeCssClass("selected")
		selectedJobId = null
		clearSelectionMeta()
		onSelectionChanged?.invoke(null)
	}

	/**
	 * Re-read shared filter, sort and star Storage. No-ops when nothing changed so List↔Gallery
	 * switches stay cheap. Rebuilds only when the filters (or starred membership) need it.
	 */
	fun syncFromStorage() {
		if (syncFiltersFromStorage()) {
			lastSyncedStarredRevision = Storage.starredBlocksRevision
			return
		}

		val revision = Storage.starredBlocksRevision
		if (revision == lastSyncedStarredRevision) return
		lastSyncedStarredRevision = revision

		val starredOnly = Storage.showStarredBlocksOnly == true
		val starredKeys = Storage.starredBlockKeys
		val filterChanged = starredOnlyToggle.value != starredOnly
		if (filterChanged) {
			starredOnlyToggle.value = starredOnly
			renderList()
			return
		}
		if (starredOnly && starredFilterMembershipStale(starredKeys)) {
			renderList()
			return
		}
		syncStarIconsInPlace(starredKeys)
	}

	/**
	 * Re-apply the type/state filters and sort chosen in the Gallery view.
	 * Returns true when the list was re-rendered.
	 */
	private fun syncFiltersFromStorage(): Boolean {
		val revision = Storage.blocksFilterRevision
		if (revision == lastSyncedFilterRevision) return false
		lastSyncedFilterRevision = revision

		currentSort = Storage.blocksSortOrder ?: SortOrder.Number
		sortAscending = Storage.blocksSortAscending ?: currentSort.defaultAscending
		syncingFilters = true
		try {
			typeSelect.value = Storage.blocksFilterValue(Storage.blocksTypeFilter, typeSelect.options ?: emptyList())
			stateSelect.value = Storage.blocksFilterValue(Storage.blocksStateFilter, stateSelect.options ?: emptyList())
			sortSelect.value = currentSort.id
		} finally {
			syncingFilters = false
		}
		renderList()
		return true
	}

	/** True when Starred-only is on and visible rows no longer match Storage. */
	private fun starredFilterMembershipStale(stored: Set<String>): Boolean {
		for (row in rows) {
			val shouldShow = row.jobId in stored
			val shown = row.jobId in starButtonsByJobId
			if (shouldShow != shown) return true
		}
		return false
	}

	private fun syncStarIconsInPlace(stored: Set<String> = Storage.starredBlockKeys) {
		for ((jobId, starButton) in starButtonsByJobId) {
			applyStarVisual(starButton, jobId in stored)
		}
	}

	private fun applyStarVisual(starButton: Span, starred: Boolean) {
		if (starButton.hasCssClass("starred") == starred) return
		if (starred) {
			starButton.addCssClass("starred")
			starButton.title = "Unstar block"
			starButton.removeAll()
			starButton.iconStyled("fas fa-star")
		} else {
			starButton.removeCssClass("starred")
			starButton.title = "Star block"
			starButton.removeAll()
			starButton.iconStyled("far fa-star")
		}
	}

	private fun filteredRows(): List<BlockRow> {
		val typeVal = typeSelect.value ?: ""
		val stateVal = stateSelect.value ?: ""
		val nameQuery = (nameSearchInput.value ?: "").trim().lowercase()
		val starredOnly = Storage.showStarredBlocksOnly == true
		var filtered = rows.filter { r ->
			(typeVal == "" || r.typeName == typeVal) &&
				(stateVal == "" || statusFilterId(r.status) == stateVal) &&
				(!starredOnly || isStarred(r.jobId)) &&
				(nameQuery == "" ||
					r.blockName.lowercase().contains(nameQuery) ||
					r.numberedName.lowercase().contains(nameQuery) ||
					r.typeName.lowercase().contains(nameQuery))
		}
		val comparator = when (currentSort) {
			SortOrder.Name -> compareBy<BlockRow> { it.blockName.lowercase() }
			SortOrder.Type -> compareBy { it.typeName.lowercase() }
			SortOrder.Status -> compareBy { it.status.ordinal }
			SortOrder.LastRun -> compareBy { it.lastRunTimestamp ?: Long.MIN_VALUE }
			SortOrder.Number -> compareBy<BlockRow> { it.blockNumber?.toIntOrNull() ?: Int.MAX_VALUE }
				.thenBy { it.blockName }
		}
		return if (sortAscending) {
			filtered.sortedWith(comparator)
		} else {
			filtered.sortedWith(comparator.reversed())
		}
	}

	private fun isStarred(jobId: String): Boolean =
		jobId in Storage.starredBlockKeys

	private fun setStarred(jobId: String, starred: Boolean) {
		val keys = Storage.starredBlockKeys.toMutableSet()
		if (starred) {
			keys.add(jobId)
		} else {
			keys.remove(jobId)
		}
		Storage.starredBlockKeys = keys
		Storage.noteStarredBlocksChanged()
		lastSyncedStarredRevision = Storage.starredBlocksRevision
	}

	private fun addStarButton(container: Div, jobId: String) {
		val starred = isStarred(jobId)
		val starClasses = mutableSetOf("block-star")
		if (starred) {
			starClasses.add("starred")
		}
		val starButton = container.span(classes = starClasses) {
			title = if (starred) "Unstar block" else "Star block"
			iconStyled(if (starred) "fas fa-star" else "far fa-star")
		}
		starButtonsByJobId[jobId] = starButton
		starButton.onClick { event ->
			event.stopPropagation()
			val nowStarred = !isStarred(jobId)
			setStarred(jobId, nowStarred)
			if (Storage.showStarredBlocksOnly == true && !nowStarred) {
				renderList()
			} else {
				applyStarVisual(starButton, nowStarred)
			}
		}
	}

	private fun renderList() {
		val filtered = filteredRows()
		filterCountSpan.content = "Showing ${filtered.size} of ${rows.size} blocks"
		starButtonsByJobId.clear()
		rowElemsByJobId.clear()
		listElem.removeAll()

		listElem.div(classes = setOf("blocks-list-header")) {
			this@BlocksTable.addSortableHeader(this, "Number", SortOrder.Number, "col-number")
			this@BlocksTable.addSortableHeader(this, "Name", SortOrder.Name, "col-name")
			this@BlocksTable.addSortableHeader(this, "Type", SortOrder.Type, "col-type")
			this@BlocksTable.addSortableHeader(this, "State", SortOrder.Status, "col-status")
			this@BlocksTable.addSortableHeader(this, "Last run", SortOrder.LastRun, "col-lastrun")
			span("", classes = setOf("col-actions"))
		}

		installColumnResize()

		if (filtered.isEmpty()) {
			listElem.div(
				if (Storage.showStarredBlocksOnly == true) "No starred blocks." else "No blocks match these filters.",
				classes = setOf("empty")
			)
			return
		}

		for (row in filtered) {
			val rowClasses = setOf("blocks-list-row", "block-row") +
				(if (row.jobId == selectedJobId) setOf("selected") else emptySet()) +
				(if (row.node.isMissingRequiredArgs) setOf(BlockStatus.ClassMissingRequired) else emptySet())
			listElem.div(classes = rowClasses) {
				this@BlocksTable.rowElemsByJobId[row.jobId] = this
				setAttribute("data-job-id", row.jobId)
				setAttribute("title", "Click to select · Double-click to open")

				div(classes = setOf("col-number")) {
					div(classes = setOf("list-thumbs")) {
						val imageSize = ImageSize.Small
						val url = row.thumbnailUrls.firstOrNull()
						div(classes = setOf("list-thumb")) {
							if (url != null) {
								image(url, classes = setOf(dynamicImageClassName))
									.ifNonExistentUsePlaceholder(imageSize)
							} else {
								iconStyled(row.typeIconClass)
							}
						}
					}
					span(row.blockNumber?.let { "B$it" } ?: "—", classes = setOf("list-number"))
				}
				div(classes = setOf("col-name")) {
					div(row.blockName, classes = setOf("block-name"))
				}
				div(classes = setOf("col-type")) {
					span(classes = setOf("icon")) {
						iconStyled(row.typeIconClass)
					}
					span(row.typeName)
				}
				div(classes = setOf("col-status")) {
					span(classes = setOf("icon")) {
						iconStyled(this@BlocksTable.statusIconClass(row.status))
					}
					span(this@BlocksTable.statusLabel(row.status))
					BlockStatus.createMissingRequiredIcon(row.node)?.let { add(it) }
					if (row.node.hasNotes) {
						iconStyled("fas fa-sticky-note", classes = setOf("block-notes-indicator")) {
							title = "This block has notes"
						}
					}
				}
				span(
					row.lastRunTimestamp?.let { this@BlocksTable.formatRelativeTime(it) } ?: "Never",
					classes = setOf("col-lastrun")
				)
				div(classes = setOf("col-actions")) {
					this@BlocksTable.addStarButton(this, row.jobId)
					button("", icon = "fas fa-ellipsis-v", classes = setOf("row-actions-trigger")).apply {
						title = "Actions"
						onClick { e ->
							e.stopPropagation()
							(getElement() as? HTMLElement)?.let { anchor ->
								RowActionsMenu.toggle(anchor, this@BlocksTable.actionItems(row))
							}
						}
					}
				}

				onClick { event ->
					event.stopPropagation()
					this@BlocksTable.selectRow(row)
				}
				onEvent {
					dblclick = { event ->
						event.preventDefault()
						event.stopPropagation()
						this@BlocksTable.openBlock(row, BlockPageTab.View)
					}
				}
			}
		}
	}

	private fun selectRow(row: BlockRow) {
		if (selectedJobId == row.jobId) return
		rowElemsByJobId[selectedJobId]?.removeCssClass("selected")
		selectedJobId = row.jobId
		rowElemsByJobId[row.jobId]?.addCssClass("selected")
		onSelectionChanged?.invoke(row)
	}

	private fun addSortableHeader(container: Div, label: String, order: SortOrder, cssClass: String) {
		val active = currentSort == order
		val classes = mutableSetOf("sortable-col", cssClass)
		if (active) {
			classes.add("sorted")
			classes.add(if (sortAscending) "asc" else "desc")
		}
		container.div(classes = classes) {
			title = if (active) {
				"Sort by $label (${if (this@BlocksTable.sortAscending) "ascending" else "descending"}). Click to reverse."
			} else {
				"Sort by $label"
			}
			span(label, classes = setOf("sortable-col-label"))
			span(classes = setOf("sortable-col-icon")) {
				iconStyled(
					when {
						active && this@BlocksTable.sortAscending -> "fas fa-sort-up"
						active -> "fas fa-sort-down"
						else -> "fas fa-sort"
					}
				)
			}
			onClick { event ->
				event.stopPropagation()
				if (this@BlocksTable.currentSort == order) {
					this@BlocksTable.sortAscending = !this@BlocksTable.sortAscending
				} else {
					this@BlocksTable.currentSort = order
					this@BlocksTable.sortSelect.value = order.id
					this@BlocksTable.sortAscending = order.defaultAscending
				}
				this@BlocksTable.persistSort()
				this@BlocksTable.renderList()
			}
		}
	}

	private fun actionItems(row: BlockRow): List<RowActionsMenu.Item> = buildList {
		if (row.blockPath != null) {
			add(RowActionsMenu.Item("Open", "far fa-eye") {
				openBlock(row, BlockPageTab.View)
			})
			add(RowActionsMenu.Item("Notes", "fas fa-sticky-note") {
				openBlock(row, BlockPageTab.Notes)
			})
		}
		onRevealInGraph?.let { cb ->
			add(RowActionsMenu.Item("Reveal in graph", "fas fa-bullseye") { cb(row.jobId) })
		}
		onFocusInGraph?.let { cb ->
			add(RowActionsMenu.Item("Focus in graph", "fas fa-crosshairs") { cb(row.jobId) })
		}
		val addChildren = onAddBlock?.let { cb ->
			if (project.canWrite()) {
				BlockActionsMenu.addBlockMenuChildren(row.node, cb, onAddWorkflow)
			} else {
				emptyList()
			}
		}.orEmpty()
		if (addChildren.isNotEmpty()) {
			add(RowActionsMenu.Item(
				label = "Add Block",
				iconClass = "fas fa-plus",
				children = addChildren,
			))
		}

		val canRun = project.canWrite()
			&& onRun != null
			&& BlockRunState.isRunnableForRunPanel(row.node)
			&& !BlockRunState.isRunningOrWaiting(row.node)
		add(RowActionsMenu.Item(
			label = "Run Block",
			iconClass = "fas fa-play",
			enabled = canRun,
		) { onRun?.invoke(row.jobId) })

		add(RowActionsMenu.Item("Filesystem location", "fas fa-location-arrow") {
			PathPopup.show("${row.numberedName} filesystem location", row.filesystemPath)
		})
		onRename?.let { cb ->
			add(RowActionsMenu.Item("Rename", "fas fa-i-cursor") { cb(row.jobId, row.blockName) })
		}
		onCopy?.let { cb ->
			add(RowActionsMenu.Item("Make a copy", "far fa-clone") { cb(row.jobId) })
		}
		onEdit?.let { cb ->
			add(RowActionsMenu.Item("Edit settings", "fas fa-edit") { cb(row.jobId) })
		}
		onErase?.let { cb ->
			add(RowActionsMenu.Item("Erase files and data", "fas fa-eraser") { cb(row.jobId) })
		}
		onDelete?.let { cb ->
			add(RowActionsMenu.Item("Delete", "fas fa-trash-alt") { cb(row.jobId) })
		}
	}

	private fun openBlock(row: BlockRow, tab: BlockPageTab) {
		BlockPaths.go(project, row.jobId, tab)
	}

	private fun formatRelativeTime(timestampMs: Long): String {
		val diffMs = Date().getTime() - timestampMs
		if (diffMs < 0) return "just now"
		val seconds = (diffMs / 1000.0).toLong()
		return when {
			seconds < 45 -> "just now"
			seconds < 3600 -> {
				val minutes = (seconds / 60).coerceAtLeast(1)
				if (minutes == 1L) "1 minute ago" else "$minutes minutes ago"
			}
			seconds < 86400 -> {
				val hours = seconds / 3600
				if (hours == 1L) "1 hour ago" else "$hours hours ago"
			}
			seconds < 86400L * 14 -> {
				val days = seconds / 86400
				if (days == 1L) "1 day ago" else "$days days ago"
			}
			else -> Date(timestampMs).toLocaleDateString(options = jsObject {
				month = "short"
				day = "numeric"
				year = "numeric"
			})
		}
	}

	private fun statusFilterId(status: Node.Status): String = when (status) {
		Node.Status.Unknown -> "unknown"
		Node.Status.Changed -> "changed"
		Node.Status.Waiting -> "waiting"
		Node.Status.Running -> "running"
		Node.Status.Ended -> "ended"
	}

	private fun statusIconClass(status: Node.Status): String {
		val icon = when (status) {
			Node.Status.Unknown -> "fas fa-question"
			Node.Status.Changed -> "fas fa-asterisk"
			Node.Status.Waiting -> "fas fa-clock"
			Node.Status.Running -> JobsMonitor.IconRunning
			Node.Status.Ended -> "fas fa-check"
		}
		return when (status) {
			Node.Status.Waiting,
			Node.Status.Running -> BlockStatus.iconClassWithStatus(icon, status)
			else -> icon
		}
	}

	private fun statusLabel(status: Node.Status): String = when (status) {
		Node.Status.Unknown -> "Unknown"
		Node.Status.Changed -> "Changed"
		Node.Status.Waiting -> "Waiting"
		Node.Status.Running -> "Running"
		Node.Status.Ended -> "Ended"
	}
}
