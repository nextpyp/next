package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.BodySelectInput
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.WorkflowData
import edu.duke.bartesaghi.micromon.services.ImageSize
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.ProjectData
import edu.duke.bartesaghi.micromon.services.Services
import io.kvision.core.onEvent
import io.kvision.form.text.TextInput
import io.kvision.html.*
import org.w3c.dom.HTMLElement
import kotlin.text.RegexOption


class BlocksCardView(
	private val project: ProjectData,
	private val getLastRunTimestamp: ((String) -> Long?)? = null,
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
) : Div(classes = setOf("blocks-card-view")) {

	private var nodes: List<Node> = emptyList()

	var selectedNode: Node? = null
		private set

	private var selectedCardElem: Div? = null

	var onSelectionChanged: ((Node?) -> Unit)? = null

	private val searchBox = TextInput(classes = setOf("search-box")).apply {
		placeholder = "Search blocks…"
	}

	/** Sort order and direction are shared with the List view, so switching views keeps the order. */
	private var currentSort: BlocksTable.SortOrder = Storage.blocksSortOrder ?: BlocksTable.SortOrder.Number
	private var sortAscending: Boolean = Storage.blocksSortAscending ?: currentSort.defaultAscending
	/** Matches [Storage.blocksFilterRevision] when this view's filters and sort are up to date. */
	private var lastSyncedFilterRevision: Int = Storage.blocksFilterRevision
	/** True while the filter controls are being set from Storage, so handlers don't write back. */
	private var syncingFilters: Boolean = false

	private val typeSelect = BodySelectInput(
		options = listOf("" to "All Types"),
		classes = setOf("type-filter", "form-control")
	)

	private val stateSelect = BodySelectInput(
		options = listOf(
			"" to "All States",
			"changed" to "Changed",
			"waiting" to "Waiting",
			"running" to "Running",
			"ended" to "Ended"
		),
		classes = setOf("state-filter", "form-control")
	).apply {
		value = Storage.blocksFilterValue(Storage.blocksStateFilter, options ?: emptyList())
	}

	private val sortSelect = BodySelectInput(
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

	private val filterCountSpan = Span(classes = setOf("search-results"))

	private val starredOnlyToggle = LabeledToggle(
		value = Storage.showStarredBlocksOnly == true,
		title = "Show only starred blocks",
		classes = setOf("labeled-toggle", "starred-only-toggle"),
		starLabel = true
	)

	private val blockSizeElem = Div(classes = setOf("project-size-readout", "block-size-readout")).apply {
		visible = false
	}

	/** Cached filesystem last-modified times (loaded for all cards, without du). */
	private val modifiedMsByJobId = mutableMapOf<String, Long>()
	private val modifiedSpansByJobId = mutableMapOf<String, Span>()
	private var modifiedLoadToken = 0
	private val starButtonsByJobId = mutableMapOf<String, Span>()
	/** Matches [Storage.starredBlocksRevision] when this view’s stars are up to date. */
	private var lastSyncedStarredRevision: Int = -1

	private val filtersBar = Div(classes = setOf("selection")).apply {
		div(classes = setOf("dashboard-filters")) {
			div(classes = setOf("search-box-container")).apply {
				add(this@BlocksCardView.searchBox)
				iconStyled("fas fa-search", classes = setOf("search-box-icon"))
			}
			div(classes = setOf("search-second-container")).apply {
				add(this@BlocksCardView.typeSelect)
				add(this@BlocksCardView.stateSelect)
				add(this@BlocksCardView.sortSelect)
				add(this@BlocksCardView.starredOnlyToggle)
				add(this@BlocksCardView.filterCountSpan)
			}
			add(this@BlocksCardView.blockSizeElem)
		}
	}

	private val cardsContainer = Div(classes = setOf("cards-container"))

	init {
		add(filtersBar)
		add(cardsContainer)

		searchBox.onEvent { input = { renderCards() } }
		typeSelect.onEvent {
			change = {
				if (!syncingFilters) {
					Storage.blocksTypeFilter = typeSelect.value?.takeIf { it.isNotEmpty() }
					noteFilterChanged()
					renderCards()
				}
			}
		}
		stateSelect.onEvent {
			change = {
				if (!syncingFilters) {
					Storage.blocksStateFilter = stateSelect.value?.takeIf { it.isNotEmpty() }
					noteFilterChanged()
					renderCards()
				}
			}
		}
		sortSelect.onEvent {
			change = {
				val order = BlocksTable.SortOrder[sortSelect.value] ?: BlocksTable.SortOrder.Number
				if (!syncingFilters && order != currentSort) {
					currentSort = order
					sortAscending = order.defaultAscending
					Storage.blocksSortOrder = order
					Storage.blocksSortAscending = sortAscending
					noteFilterChanged()
					renderCards()
				}
			}
		}
		starredOnlyToggle.onChange = { starredOnly ->
			Storage.showStarredBlocksOnly = starredOnly
			Storage.noteStarredBlocksChanged()
			lastSyncedStarredRevision = Storage.starredBlocksRevision
			renderCards()
		}

		cardsContainer.onClick {
			if (selectedNode != null) {
				deselect()
			}
		}
	}

	fun setNodes(newNodes: List<Node>) {
		nodes = newNodes
		val types = nodes.map { it.config.name }.distinct().sorted()
		val typeOptions = listOf("" to "All Types") + types.map { it to it }
		syncingFilters = true
		try {
			typeSelect.options = typeOptions
			typeSelect.value = Storage.blocksFilterValue(Storage.blocksTypeFilter, typeOptions)
		} finally {
			syncingFilters = false
		}
		renderCards()
		lastSyncedStarredRevision = Storage.starredBlocksRevision
		loadModifiedTimes()
	}

	fun select(node: Node) {
		val cardForNode = cardsContainer.getChildren()
			.filterIsInstance<Div>()
			.firstOrNull { it.getAttribute("data-job-id") == node.jobId }

		updateSelection(cardForNode, node)
	}

	fun deselect() {
		selectedCardElem?.removeCssClass("selected")
		selectedCardElem = null
		selectedNode = null
		clearSelectionMeta()
		onSelectionChanged?.invoke(null)
	}

	fun refreshCards() {
		renderCards()
		loadModifiedTimes()
	}

	private fun noteFilterChanged() {
		Storage.noteBlocksFilterChanged()
		lastSyncedFilterRevision = Storage.blocksFilterRevision
	}

	/**
	 * Re-apply the type/state filters and sort chosen in the List view.
	 * Returns true when the cards were re-rendered.
	 */
	private fun syncFiltersFromStorage(): Boolean {
		val revision = Storage.blocksFilterRevision
		if (revision == lastSyncedFilterRevision) return false
		lastSyncedFilterRevision = revision

		currentSort = Storage.blocksSortOrder ?: BlocksTable.SortOrder.Number
		sortAscending = Storage.blocksSortAscending ?: currentSort.defaultAscending
		syncingFilters = true
		try {
			typeSelect.value = Storage.blocksFilterValue(Storage.blocksTypeFilter, typeSelect.options ?: emptyList())
			stateSelect.value = Storage.blocksFilterValue(Storage.blocksStateFilter, stateSelect.options ?: emptyList())
			sortSelect.value = currentSort.id
		} finally {
			syncingFilters = false
		}
		renderCards()
		return true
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
			renderCards()
			return
		}
		if (starredOnly && starredFilterMembershipStale(starredKeys)) {
			renderCards()
			return
		}
		syncStarIconsInPlace(starredKeys)
	}

	/** True when Starred-only is on and visible cards no longer match Storage. */
	private fun starredFilterMembershipStale(stored: Set<String>): Boolean {
		for (node in nodes) {
			val shouldShow = node.jobId in stored
			val shown = node.jobId in starButtonsByJobId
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

	private fun loadModifiedTimes() {
		val token = ++modifiedLoadToken
		AppScope.launch {
			val times = try {
				Services.projects.getJobModifiedTimes(project.owner.id, project.projectId)
			} catch (_: Throwable) {
				emptyList()
			}
			if (token != modifiedLoadToken) {
				return@launch
			}
			for (item in times) {
				val ms = item.modifiedMs ?: continue
				modifiedMsByJobId[item.jobId] = ms
				modifiedSpansByJobId[item.jobId]?.content = formatModified(ms)
			}
		}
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

	fun setSelectedCardModified(jobId: String, modifiedMs: Long?) {
		if (modifiedMs != null) {
			modifiedMsByJobId[jobId] = modifiedMs
		}
		modifiedSpansByJobId[jobId]?.content = formatModified(modifiedMs ?: modifiedMsByJobId[jobId])
	}

	private fun statusSortOrder(status: Node.Status): Int = when (status) {
		Node.Status.Running -> 0
		Node.Status.Waiting -> 1
		Node.Status.Changed -> 2
		Node.Status.Ended -> 3
		Node.Status.Unknown -> 4
	}

	private fun blockActionItems(node: Node): List<RowActionsMenu.Item> {
		val job = node.baseJob
		return buildList {
			add(RowActionsMenu.Item("Open", "far fa-eye") {
				BlockPaths.go(project, job.jobId, BlockPageTab.View)
			})
			add(RowActionsMenu.Item("Notes", "fas fa-sticky-note") {
				BlockPaths.go(project, job.jobId, BlockPageTab.Notes)
			})
			onRevealInGraph?.let { cb ->
				add(RowActionsMenu.Item("Reveal in graph", "fas fa-bullseye") { cb(job.jobId) })
			}
			onFocusInGraph?.let { cb ->
				add(RowActionsMenu.Item("Focus in graph", "fas fa-crosshairs") { cb(job.jobId) })
			}
			val addChildren = onAddBlock?.let { cb ->
				if (project.canWrite()) {
					BlockActionsMenu.addBlockMenuChildren(node, cb, onAddWorkflow)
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
				&& BlockRunState.isRunnableForRunPanel(node)
				&& !BlockRunState.isRunningOrWaiting(node)
			add(RowActionsMenu.Item(
				label = "Run Block",
				iconClass = "fas fa-play",
				enabled = canRun,
			) { onRun?.invoke(job.jobId) })

			add(RowActionsMenu.Item("Filesystem location", "fas fa-location-arrow") {
				PathPopup.show("${job.numberedName} filesystem location", job.common.path)
			})
			onRename?.let { cb ->
				add(RowActionsMenu.Item("Rename", "fas fa-i-cursor") {
					cb(job.jobId, job.name)
				})
			}
			onCopy?.let { cb ->
				add(RowActionsMenu.Item("Make a copy", "far fa-clone") {
					cb(job.jobId)
				})
			}
			onEdit?.let { cb ->
				add(RowActionsMenu.Item("Edit settings", "fas fa-edit") {
					cb(job.jobId)
				})
			}
			onErase?.let { cb ->
				add(RowActionsMenu.Item("Erase files and data", "fas fa-eraser") {
					cb(job.jobId)
				})
			}
			onDelete?.let { cb ->
				add(RowActionsMenu.Item("Delete", "fas fa-trash-alt") {
					cb(job.jobId)
				})
			}
		}
	}

	private fun renderCards() {
		starButtonsByJobId.clear()
		cardsContainer.removeAll()
		selectedCardElem = null
		modifiedSpansByJobId.clear()

		var filtered = nodes.toList()

		val typeFilter = typeSelect.value
		if (!typeFilter.isNullOrBlank()) {
			filtered = filtered.filter { it.config.name == typeFilter }
		}

		val stateFilter = stateSelect.value
		if (!stateFilter.isNullOrBlank()) {
			filtered = filtered.filter {
				when (stateFilter) {
					"changed" -> it.status == Node.Status.Changed
					"waiting" -> it.status == Node.Status.Waiting
					"running" -> it.status == Node.Status.Running
					"ended" -> it.status == Node.Status.Ended
					else -> true
				}
			}
		}

		val query = searchBox.value?.lowercase()
		if (!query.isNullOrBlank()) {
			filtered = filtered.filter {
				query in it.baseJob.numberedName.lowercase() || query in it.config.name.lowercase()
			}
		}

		if (Storage.showStarredBlocksOnly == true) {
			filtered = filtered.filter { isStarred(it.jobId) }
		}

		val comparator = when (currentSort) {
			BlocksTable.SortOrder.Name -> compareBy<Node> { it.baseJob.name.lowercase() }
			BlocksTable.SortOrder.Type -> compareBy { it.config.name.lowercase() }
			BlocksTable.SortOrder.Status -> compareBy { statusSortOrder(it.status) }
			BlocksTable.SortOrder.LastRun -> compareBy { getLastRunTimestamp?.invoke(it.jobId) ?: 0L }
			BlocksTable.SortOrder.Number -> compareBy<Node> { it.baseJob.common.jobNumber ?: Int.MAX_VALUE }
				.thenBy { it.baseJob.name }
		}
		filtered = if (sortAscending) {
			filtered.sortedWith(comparator)
		} else {
			filtered.sortedWith(comparator.reversed())
		}

		filterCountSpan.content = "Showing ${filtered.size} of ${nodes.size} blocks"

		if (filtered.isEmpty()) {
			cardsContainer.div(
				if (Storage.showStarredBlocksOnly == true) "No starred blocks." else "No blocks match these filters.",
				classes = setOf("empty")
			)
			return
		}

		for (node in filtered) {
			val job = node.baseJob
			var pendingOpen: Int? = null
			val metaLines = job.metadataLines()
			val thumbUrls = job.thumbnailUrls()

			val cardClasses = setOf("block-card", "dock-window") +
				if (node.isMissingRequiredArgs) setOf(BlockStatus.ClassMissingRequired) else emptySet()

			val card = cardsContainer.div(classes = cardClasses) {
				setAttribute("data-job-id", job.jobId)
				setAttribute("title", "Click to select")

				div(classes = setOf("block-card-header")) {
					iconStyled(node.type.iconClass, classes = setOf("block-type-icon"))
					span(job.numberedName, classes = setOf("block-card-title"))
					BlockStatus.createMissingRequiredIcon(node)?.let { missingIcon ->
						div(classes = setOf("block-card-status")) {
							add(missingIcon)
						}
					}
					BlockStatus.createStatusIcon(node)?.let { statusIcon ->
						div(classes = setOf("block-card-status")) {
							add(statusIcon)
						}
					}
					if (node.hasNotes) {
						div(classes = setOf("block-card-status")) {
							iconStyled("fas fa-sticky-note", classes = setOf("block-notes-indicator")) {
								title = "This block has notes"
							}
						}
					}
					this@BlocksCardView.addStarButton(this, job.jobId)
					button("", icon = "fas fa-ellipsis-v", classes = setOf("row-actions-trigger", "block-card-actions-trigger")).apply {
						title = "Actions"
						onClick { e ->
							e.stopPropagation()
							(getElement() as? HTMLElement)?.let { anchor ->
								RowActionsMenu.toggle(anchor, this@BlocksCardView.blockActionItems(node))
							}
						}
					}
				}

				div(classes = setOf("representative-images", "block-card-body")) {
					onClick { event ->
						event.stopPropagation()
						pendingOpen?.let { kotlinx.browser.window.clearTimeout(it) }
						pendingOpen = kotlinx.browser.window.setTimeout({
							pendingOpen = null
							BlockPaths.go(this@BlocksCardView.project, job.jobId, BlockPageTab.View)
						}, 250)
					}
					onEvent {
						dblclick = { event ->
							event.stopPropagation()
							pendingOpen?.let { kotlinx.browser.window.clearTimeout(it) }
							pendingOpen = null
							BlockPaths.go(this@BlocksCardView.project, job.jobId, BlockPageTab.Parameters)
						}
					}
					setAttribute("title", "Click to open block · Double-click for parameters")
					val imageSize = ImageSize.Small
					val displayUrls = when {
						thumbUrls.isEmpty() -> listOf("/img/placeholder/${imageSize.id}")
						thumbUrls.size == 1 -> listOf(thumbUrls[0])
						else -> thumbUrls.take(2)
					}
					for (url in displayUrls) {
						div(classes = setOf("representative-image-container")) {
							image(url, classes = setOf("block-card-thumbnail", dynamicImageClassName))
								.ifNonExistentUsePlaceholder(imageSize)
						}
					}
				}

				div(classes = setOf("block-card-footer", "project-meta")) {
					val displayLines = when {
						metaLines.isEmpty() -> emptyList()
						metaLines.size <= 2 -> metaLines
						else -> {
							val splitAt = (metaLines.size + 1) / 2
							listOf(
								metaLines.take(splitAt).joinToString(", "),
								metaLines.drop(splitAt).joinToString(", "),
							)
						}
					}
					div(classes = setOf("project-meta-row")) {
						span(displayLines.getOrNull(0) ?: "\u00a0", classes = setOf("project-meta-item"))
					}
					div(classes = setOf("project-meta-row")) {
						span(displayLines.getOrNull(1) ?: "\u00a0", classes = setOf("project-meta-item"))
						val modifiedMs = this@BlocksCardView.modifiedMsByJobId[job.jobId]
						val modSpan = span(
							this@BlocksCardView.formatModified(modifiedMs),
							classes = setOf("project-meta-item", "session-meta-right", "block-card-modified")
						)
						this@BlocksCardView.modifiedSpansByJobId[job.jobId] = modSpan
					}
				}
			}

			card.onClick { event ->
				event.stopPropagation()
				updateSelection(card, node)
			}

			if (node.jobId == selectedNode?.jobId) {
				card.addCssClass("selected")
				selectedCardElem = card
			}
		}
	}

	private fun updateSelection(card: Div?, node: Node) {
		if (card == null) {
			deselect()
			return
		}

		selectedCardElem?.removeCssClass("selected")
		card.addCssClass("selected")
		selectedCardElem = card

		selectedNode = node
		onSelectionChanged?.invoke(node)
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
				renderCards()
			} else {
				applyStarVisual(starButton, nowStarred)
			}
		}
	}

	private fun formatModified(modifiedMs: Long?): String =
		modifiedMs?.let { "Modified ${formatRelativeTime(it)}" } ?: "Modified —"

	private fun formatRelativeTime(timestampMs: Long): String {
		val diffMs = kotlin.js.Date().getTime() - timestampMs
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
			else -> kotlin.js.Date(timestampMs).toLocaleDateString(options = kotlinext.js.jsObject {
				month = "short"
				day = "numeric"
				year = "numeric"
			})
		}
	}

	companion object {

		private val dataImageRegex = Regex(
			"""^(/kv/jobs/[^/]+/data/[^/]+/)image(/[^/]+)$""",
			RegexOption.IGNORE_CASE
		)

		/** Primary thumbnail plus a CTF twin when the URL is a per-datum image. */
		fun thumbnailUrlsFor(job: JobData): List<String> {
			val d = job.asDynamic()
			val primary = (d.imageUrl as? String) ?: (d.imageURL as? String) ?: return emptyList()
			if (primary.contains("/img/placeholder/")) {
				return emptyList()
			}
			val urls = mutableListOf(primary)
			dataImageRegex.matchEntire(primary)?.let { match ->
				urls.add("${match.groupValues[1]}ctffind${match.groupValues[2]}")
			}
			return urls
		}

		private fun JobData.thumbnailUrls(): List<String> = thumbnailUrlsFor(this)

		private fun JobData.metadataLines(): List<String> = metaInfoLines()
	}
}
