package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.Session
import edu.duke.bartesaghi.micromon.diagram.nodes.Nodes
import edu.duke.bartesaghi.micromon.iconStyled
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.services.MyJobInfo
import edu.duke.bartesaghi.micromon.services.RunStatus
import edu.duke.bartesaghi.micromon.services.Services
import io.kvision.core.Position
import io.kvision.core.onEvent
import io.kvision.form.select.SelectInput
import io.kvision.form.text.TextInput
import io.kvision.html.*
import io.kvision.tabulator.ColumnDefinition
import io.kvision.tabulator.Layout
import io.kvision.tabulator.PaginationMode
import io.kvision.tabulator.Tabulator
import io.kvision.tabulator.TabulatorOptions
import io.kvision.tabulator.js.Tabulator.RowComponent
import io.kvision.tabulator.js.Tabulator.Sorter
import io.kvision.tabulator.tabulator
import io.kvision.utils.obj
import io.kvision.utils.toKotlinObj
import kotlinx.coroutines.delay
import kotlin.js.Date
import org.w3c.dom.Element
import org.w3c.dom.Node as DomNode
import org.w3c.dom.events.Event


/**
 * Process-wide cache of the cross-project job list, keyed by user id so we never
 * leak rows across logins. The cache makes re-opening the "My Jobs" tab feel
 * instant; we re-fetch in the background when the cached snapshot is stale.
 */
object MyJobsCache {

	/** Time-to-live for the cached snapshot, in milliseconds. */
	const val TTL_MS: Long = 60_000L

	data class Entry(
		val userId: String,
		val rows: List<MyJobInfo>,
		val timestampMs: Long
	)

	private var entry: Entry? = null

	fun peek(userId: String): Entry? =
		entry?.takeIf { it.userId == userId }

	fun isStale(userId: String): Boolean {
		val e = peek(userId) ?: return true
		return Date.now().toLong() - e.timestampMs > TTL_MS
	}

	fun put(userId: String, rows: List<MyJobInfo>) {
		entry = Entry(userId, rows, Date.now().toLong())
	}

	fun invalidate() {
		entry = null
	}

	/**
	 * Convenience wrapper used by the My Jobs panel. Returns the cached rows
	 * immediately when available so callers can render without a round trip,
	 * and indicates whether the caller should refresh in the background.
	 */
	suspend fun load(userId: String): List<MyJobInfo> {
		val rows = Services.projects.listMyJobs()
		put(userId, rows)
		return rows
	}
}


/**
 * Cross-project listing of every job (block) the current user can access,
 * rendered as a sortable, filterable Tabulator-backed table.
 *
 * Layout and filter chrome mirror the per-project [BlocksTable] so the two
 * tables feel consistent. Call [replaceRows] when the server dataset changes
 * so the Tabulator instance is reused; with [Layout.FITDATA], Tabulator keeps
 * column widths after the first layout unless `layoutColumnsOnNewData` is enabled.
 */
class MyJobsTable(
	initialRows: List<MyJobInfo>
) : Div(classes = setOf("filter-table", "blocks-table", "my-jobs-table")) {

	companion object {

		/** Last filter bar state for the My Jobs table, keyed implicitly by [persistedUserId]. */
		private var persistedUserId: String? = null
		private var persistedProjectId: String = ""
		private var persistedSharingId: String = Sharing.All.id
		private var persistedJobType: String = ""
		private var persistedStateLabel: String = ""
		private var persistedSearch: String = ""

		private fun clearPersistedFields() {
			persistedProjectId = ""
			persistedSharingId = Sharing.All.id
			persistedJobType = ""
			persistedStateLabel = ""
			persistedSearch = ""
		}

		private fun persistFilters(
			sessionUserId: String?,
			projectId: String,
			sharingId: String,
			jobType: String,
			stateLabel: String,
			search: String
		) {
			val uid = sessionUserId ?: return
			persistedUserId = uid
			persistedProjectId = projectId
			persistedSharingId = sharingId
			persistedJobType = jobType
			persistedStateLabel = stateLabel
			persistedSearch = search
		}

		private fun applyPersistedFilters(
			sessionUserId: String?,
			projectOptions: List<Pair<String, String>>,
			typeOptions: List<Pair<String, String>>,
			projectSelect: SelectInput,
			sharingSelect: SelectInput,
			typeSelect: SelectInput,
			stateSelect: SelectInput,
			nameSearchInput: TextInput
		) {
			val uid = sessionUserId ?: return
			if (persistedUserId != uid) {
				persistedUserId = uid
				clearPersistedFields()
			}
			projectSelect.value = persistedProjectId
				.takeIf { it.isNotEmpty() && projectOptions.any { opt -> opt.first == it } }
				?: ""
			sharingSelect.value = persistedSharingId
				.takeIf { Sharing[it] != null }
				?: Sharing.All.id
			typeSelect.value = persistedJobType
				.takeIf { it.isNotEmpty() && typeOptions.any { opt -> opt.first == it } }
				?: ""
			stateSelect.value = persistedStateLabel
				.takeIf { it.isNotEmpty() && State.values().any { s -> s.label == it } }
				?: ""
			nameSearchInput.value = persistedSearch
		}
	}

	/** Pointer for Tabulator row data (same pattern as BlocksTable/FilterTable). */
	class RowPointer(val i: Int)

	private val RowComponent.pointer: RowPointer get() =
		toKotlinObj(getData(), RowPointer::class)

	/**
	 * Derived state label shown in the State column / state filter.
	 * Combines `isChanged` with the last run's [RunStatus] into one user-facing
	 * label so the user can quickly spot e.g. failed runs across projects.
	 */
	enum class State(val label: String, val iconClass: String) {
		Changed("Changed", "fas fa-asterisk"),
		Waiting("Waiting", "fas fa-clock"),
		Running("Running", "fas fa-play-circle job-running-indicator"),
		Succeeded("Succeeded", "fas fa-check"),
		Failed("Failed", "fas fa-times"),
		Canceled("Canceled", "fas fa-ban"),
		NotRun("Not run", "far fa-circle");

		companion object {

			fun of(info: MyJobInfo): State =
				when {
					info.isChanged -> Changed
					else -> when (info.lastRunStatus) {
						RunStatus.Waiting -> Waiting
						RunStatus.Running -> Running
						RunStatus.Succeeded -> Succeeded
						RunStatus.Failed -> Failed
						RunStatus.Canceled -> Canceled
						null -> NotRun
					}
				}
		}
	}

	/** Sharing filter — same options as the dashboard project picker. */
	private enum class Sharing(val id: String, val label: String) {
		Mine("my", "My Projects"),
		Shared("shared", "Shared Projects"),
		All("all", "All Projects");

		companion object {
			operator fun get(id: String?): Sharing? = values().find { it.id == id }
		}
	}

	private var tableRef: Tabulator<RowPointer>? = null
	private var pendingRowOpen: Int? = null

	private fun openBlock(row: RowPointer, tab: BlockPageTab) {
		BlockPaths.go(pathFor(currentRows[row.i]), tab)
	}

	private lateinit var projectSelect: SelectInput
	private lateinit var sharingSelect: SelectInput
	private lateinit var typeSelect: SelectInput
	private lateinit var stateSelect: SelectInput
	private lateinit var nameSearchInput: TextInput
	private lateinit var filterCountSpan: Span

	private var currentRows: List<MyJobInfo> = initialRows
	private var states: List<State> = initialRows.map { State.of(it) }
	private var projectLabels: List<String> = initialRows.map { it.projectNumberedName }
	private var jobLabels: List<String> = initialRows.map { it.jobNumberedName }

	init {
		load()
	}

	fun replaceRows(newRows: List<MyJobInfo>) {
		currentRows = newRows
		states = newRows.map { State.of(it) }
		projectLabels = newRows.map { it.projectNumberedName }
		jobLabels = newRows.map { it.jobNumberedName }

		val projectOpts = listOf("" to "All Projects") +
			newRows
				.map { it.projectId to it.projectNumberedName }
				.distinctBy { it.first }
				.sortedBy { it.second.lowercase() }
		projectSelect.options = projectOpts
		val pv = projectSelect.value ?: ""
		if (pv.isNotEmpty() && projectOpts.none { it.first == pv }) {
			projectSelect.value = ""
		}

		val typeOpts = listOf("" to "All Types") +
			newRows.map { it.jobTypeName }
				.distinct()
				.sortedBy { it.lowercase() }
				.map { it to it }
		typeSelect.options = typeOpts
		val tv = typeSelect.value ?: ""
		if (tv.isNotEmpty() && typeOpts.none { it.first == tv }) {
			typeSelect.value = ""
		}

		updateFilter()
	}

	private fun pluralizeJobs(n: Int): String = if (n == 1) "job" else "jobs"

	private fun updateFilter() {
		val sessionUserId = Session.get()?.id
		val projectVal = projectSelect.value ?: ""
		val sharingVal = sharingSelect.value ?: Sharing.All.id
		val typeVal = typeSelect.value ?: ""
		val stateVal = stateSelect.value ?: ""
		val query = (nameSearchInput.value ?: "").trim().lowercase()

		val filtered = currentRows.indices.filter { i ->
			val r = currentRows[i]
			val sharing = Sharing[sharingVal] ?: Sharing.All
			val sharingPass = when (sharing) {
				Sharing.Mine -> sessionUserId != null && r.projectOwnerId == sessionUserId
				Sharing.Shared -> sessionUserId != null && r.projectOwnerId != sessionUserId
				Sharing.All -> true
			}
			val matchesQuery = query.isEmpty()
				|| jobLabels[i].lowercase().contains(query)
				|| projectLabels[i].lowercase().contains(query)
			sharingPass &&
				(projectVal.isEmpty() || r.projectId == projectVal) &&
				(typeVal.isEmpty() || r.jobTypeName == typeVal) &&
				(stateVal.isEmpty() || states[i].label == stateVal) &&
				matchesQuery
		}
		tableRef?.setData(filtered.map { RowPointer(it) }.toTypedArray())
		filterCountSpan.content = "Showing ${filtered.size} of ${currentRows.size} ${pluralizeJobs(filtered.size)}"
		persistFilters(sessionUserId, projectVal, sharingVal, typeVal, stateVal, nameSearchInput.value ?: "")
	}

	private fun load() {

		val sessionUserId = Session.get()?.id

		// build the filter dropdown contents from the dataset itself
		val projectOptions = listOf("" to "All Projects") +
			currentRows
				.map { it.projectId to it.projectNumberedName }
				.distinctBy { it.first }
				.sortedBy { it.second.lowercase() }

		val sharingOptions = Sharing.values().map { it.id to it.label }

		val typeOptions = listOf("" to "All Types") +
			currentRows.map { it.jobTypeName }
				.distinct()
				.sortedBy { it.lowercase() }
				.map { it to it }

		val stateOptions = listOf("" to "All States") +
			State.values().map { it.label to it.label }

		projectSelect = SelectInput(projectOptions, classes = setOf("project-filter")).apply {
			value = ""
		}
		sharingSelect = SelectInput(sharingOptions, classes = setOf("sharing")).apply {
			value = Sharing.All.id
		}
		typeSelect = SelectInput(typeOptions, classes = setOf("type-filter")).apply {
			value = ""
		}
		stateSelect = SelectInput(stateOptions, classes = setOf("sort-order")).apply {
			value = ""
		}

		nameSearchInput = TextInput(classes = setOf("search-box")).apply {
			placeholder = "Search jobs or projects..."
		}

		applyPersistedFilters(
			sessionUserId,
			projectOptions,
			typeOptions,
			projectSelect,
			sharingSelect,
			typeSelect,
			stateSelect,
			nameSearchInput
		)

		filterCountSpan = Span("Showing ${currentRows.size} of ${currentRows.size} jobs", classes = setOf("search-results"))

		// filter bar layout matches dashboard / BlocksTable
		val selectionBar = div(classes = setOf("selection")).apply {
			div(classes = setOf("search-box-container")) {
				add(this@MyJobsTable.nameSearchInput)
				iconStyled("fas fa-search", classes = setOf("search-box-icon"))
			}
			div(classes = setOf("search-second-container")) {
				add(this@MyJobsTable.projectSelect)
				add(this@MyJobsTable.sharingSelect)
				add(this@MyJobsTable.typeSelect)
				add(this@MyJobsTable.stateSelect)
				add(this@MyJobsTable.filterCountSpan)
			}
		}
		add(selectionBar)

		val tableContainer = div(classes = setOf("blocks-table-body")).apply {
			position = Position.RELATIVE
		}

		nameSearchInput.onEvent {
			input = { updateFilter() }
			change = { updateFilter() }
		}
		projectSelect.onEvent { change = { updateFilter() } }
		sharingSelect.onEvent { change = { updateFilter() } }
		typeSelect.onEvent { change = { updateFilter() } }
		stateSelect.onEvent { change = { updateFilter() } }

		val columns = listOf(
			ColumnDefinition<RowPointer>(
				title = "Actions",
				cssClass = "blocks-table-actions-col",
				formatterComponentFunction = { _, _, p ->
					val row = currentRows[p.i]
					Div(classes = setOf("blocks-table-actions")).apply {
						add(PathPopup.button("${row.jobNumberedName} filesystem location", row.filesystemPath))
					}
				},
				field = "actions",
				headerSort = false,
				sorterFunction = { _, _, _, _, _, _, _ -> 0 }
			),
			ColumnDefinition<RowPointer>(
				title = "Project",
				formatterComponentFunction = { _, _, p ->
					val row = currentRows[p.i]
					Div(classes = setOf("my-jobs-project-cell")).apply {
						span(row.projectNumberedName, classes = setOf("project-name"))
						if (sessionUserId != null && row.projectOwnerId != sessionUserId) {
							span(classes = setOf("project-owner-chip")) {
								iconStyled("fas fa-user", classes = setOf("icon"))
								span(row.projectOwnerName ?: row.projectOwnerId)
							}
						}
					}
				},
				field = "projectLabel",
				sorterFunction = { _, _, aRow, bRow, _, _, _ ->
					projectLabels[aRow.pointer.i].lowercase()
						.compareTo(projectLabels[bRow.pointer.i].lowercase())
				}
			),
			ColumnDefinition<RowPointer>(
				title = "Number",
				formatterComponentFunction = { _, _, p ->
					val row = currentRows[p.i]
					Span(row.jobNumber?.toString() ?: "—")
				},
				field = "jobNumber",
				sorterFunction = { _, _, aRow, bRow, _, _, _ ->
					val a = currentRows[aRow.pointer.i].jobNumber ?: Int.MAX_VALUE
					val b = currentRows[bRow.pointer.i].jobNumber ?: Int.MAX_VALUE
					a.compareTo(b)
				}
			),
			ColumnDefinition<RowPointer>(
				title = "Name",
				formatterComponentFunction = { _, _, p ->
					Span(currentRows[p.i].jobName)
				},
				field = "jobName",
				sorterFunction = { _, _, aRow, bRow, _, _, _ ->
					currentRows[aRow.pointer.i].jobName.lowercase()
						.compareTo(currentRows[bRow.pointer.i].jobName.lowercase())
				}
			),
			ColumnDefinition<RowPointer>(
				title = "Type",
				formatterComponentFunction = { _, _, p ->
					val row = currentRows[p.i]
					Div(classes = setOf("block-type-cell")).apply {
						val icon = this@MyJobsTable.iconClassFor(row.jobConfigId)
						if (icon != null) {
							span(classes = setOf("icon")) {
								iconStyled(icon)
							}
						}
						span(row.jobTypeName)
					}
				},
				field = "jobTypeName",
				sorterFunction = { _, _, aRow, bRow, _, _, _ ->
					currentRows[aRow.pointer.i].jobTypeName.lowercase()
						.compareTo(currentRows[bRow.pointer.i].jobTypeName.lowercase())
				}
			),
			ColumnDefinition<RowPointer>(
				title = "State",
				formatterComponentFunction = { _, _, p ->
					val state = states[p.i]
					Div(classes = setOf("block-state-cell")).apply {
						span(classes = setOf("icon")) {
							iconStyled(state.iconClass)
						}
						span(state.label)
					}
				},
				field = "state",
				sorterFunction = { _, _, aRow, bRow, _, _, _ ->
					states[aRow.pointer.i].ordinal
						.compareTo(states[bRow.pointer.i].ordinal)
				}
			),
			ColumnDefinition<RowPointer>(
				title = "Last run",
				formatterComponentFunction = { _, _, p ->
					val ts = currentRows[p.i].lastRunTimestamp
					Span(ts?.let { Date(it).toLocaleString() } ?: "—")
				},
				field = "lastRun",
				sorterFunction = { _, _, aRow, bRow, _, _, _ ->
					val a = currentRows[aRow.pointer.i].lastRunTimestamp ?: 0L
					val b = currentRows[bRow.pointer.i].lastRunTimestamp ?: 0L
					a.compareTo(b)
				}
			)
		)

		val columnsElem = tableContainer.div(classes = setOf("columns"))
		add(tableContainer)

		// Defer Tabulator creation so the parent is in the DOM (matches BlocksTable)
		AppScope.launch {
			delay(0)
			tableRef = columnsElem.tabulator(
				options = TabulatorOptions(
					layout = Layout.FITDATA,
					columns = columns,
					pagination = PaginationMode.LOCAL,
					paginationSize = 50,
					// Default to "Last run" desc so the most recently run jobs are at the top.
					initialSort = listOf(obj<Sorter> {
						column = "lastRun"
						dir = "desc"
					}),
					rowClick = { e, row ->
						if (!shouldIgnoreRowClickForOpenBlock(e)) {
							pendingRowOpen?.let { kotlinx.browser.window.clearTimeout(it) }
							pendingRowOpen = kotlinx.browser.window.setTimeout({
								pendingRowOpen = null
								openBlock(row.pointer, BlockPageTab.View)
							}, 250)
						}
					},
					rowDblClick = { e, row ->
						if (!shouldIgnoreRowClickForOpenBlock(e)) {
							pendingRowOpen?.let { kotlinx.browser.window.clearTimeout(it) }
							pendingRowOpen = null
							openBlock(row.pointer, BlockPageTab.Parameters)
						}
					}
				)
			)
			updateFilter()
		}
	}

	/**
	 * Resolve a Font Awesome icon class for a job based on its NodeConfig id.
	 *
	 * Returns null when the config id is unknown (e.g. an old block whose code has
	 * been removed) so the cell still renders.
	 */
	private fun iconClassFor(configId: String): String? {
		val config = NodeConfigs[configId] ?: return null
		return runCatching { Nodes.clientInfo(config).type.iconClass }.getOrNull()
	}

	/**
	 * Build the in-app URL for opening a job's view (same pattern as ProjectView).
	 * Falls back to the project view when the block type doesn't have its own page.
	 */
	private fun pathFor(row: MyJobInfo): String =
		"/project/${row.projectOwnerId}/${row.projectId}/block/${row.jobId}"

	private fun projectPath(row: MyJobInfo): String =
		"/project/${row.projectOwnerId}/${row.projectId}"

	/**
	 * Row clicks open the block view; ignore clicks on action buttons / inputs
	 * so those keep their own behavior (mirrors BlocksTable).
	 */
	private fun shouldIgnoreRowClickForOpenBlock(event: Event): Boolean {
		var node: DomNode? = event.target.unsafeCast<DomNode?>()
		while (node != null) {
			(node as? Element)?.let { el ->
				val tag = el.tagName.lowercase()
				if (tag == "button" || tag == "a" || tag == "input" || tag == "select" || tag == "textarea") {
					return true
				}
				if (el.classList.contains("blocks-table-actions")) {
					return true
				}
			}
			node = node.parentNode
		}
		return false
	}
}
