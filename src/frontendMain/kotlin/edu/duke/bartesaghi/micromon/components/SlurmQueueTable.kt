package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.iconStyled
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.onGo
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticleSessionView
import edu.duke.bartesaghi.micromon.views.TomographySessionView
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.form.select.SelectInput
import io.kvision.form.text.TextInput
import io.kvision.html.*
import io.kvision.tabulator.ColumnDefinition
import io.kvision.tabulator.Layout
import io.kvision.tabulator.PaginationMode
import io.kvision.tabulator.Tabulator
import io.kvision.tabulator.TabulatorOptions
import kotlin.js.Date


/**
 * Live nextPYP cluster queue: unfinished Mongo jobs joined with `squeue`.
 * [admin] lists every user's jobs, and adds user columns and a user filter.
 * Otherwise the listing is the signed-in user's own jobs.
 *
 * Refresh is manual only. The filter row holds search, filters, and Refresh
 * so the search box stays compact and the button sits with the other controls.
 */
class SlurmQueuePanel(
	private val admin: Boolean
) : Div(classes = setOf("tab", "slurm-queue-tab")) {

	/** Bottom logs dock: same panel the session and block pages tuck a log into. */
	private val logsDock = Div(classes = setOf("panel-project-bottom", "slurm-queue-logs-dock"))
	private val table = SlurmQueueTable(admin, logsDock)
	private var fetching = false

	init {
		add(table)
		add(logsDock)
		makeDockedLogsPanelResizable(logsDock)
		// A fresh dock, so nothing that was open belongs to it - and nothing carries over from the
		// last one, including whether it was left maximized.
		ClusterJobLogViewer.prepareDockForLayoutRebuild(logsDock)
		table.refreshButton.onClick {
			AppScope.launch { fetch() }
		}
		AppScope.launch { fetch() }
	}

	private suspend fun fetch() {
		if (fetching) {
			return
		}
		fetching = true
		table.refreshButton.disabled = true
		table.statusElem.removeAll()
		table.statusElem.loading("Refreshing", inline = true)
		try {
			val rows = if (admin) {
				Services.admin.slurmQueue()
			} else {
				Services.clusterJobs.queue()
			}
			table.replaceRows(rows)
			table.lastRefreshedSpan.content = "Last refreshed: ${Date().toLocaleTimeString()}"
			table.statusElem.removeAll()
		} catch (t: Throwable) {
			table.statusElem.removeAll()
			table.statusElem.span(t.message ?: "Failed to refresh", classes = setOf("error"))
		} finally {
			table.refreshButton.disabled = false
			fetching = false
		}
	}
}


class SlurmQueueTable(
	private val admin: Boolean,
	/** Bottom dock the Logs button opens into. */
	private val logsDock: Container
) : Div(classes = setOf("filter-table", "slurm-queue-table")) {

	private val proxy = TabulatorProxy<SlurmQueueRow>()
	val lastRefreshedSpan: Span
	val statusElem: Span
	val refreshButton: Button

	private val searchInput: TextInput
	private val stateSelect: SelectInput
	private val partitionSelect: SelectInput
	private val userSelect: SelectInput?
	private val filterCountSpan: Span
	private val emptyElem: Div

	init {
		searchInput = TextInput(classes = setOf("search-box")).apply {
			placeholder = "Search name, project, or session..."
		}
		stateSelect = SelectInput(stateOptions(emptyList()), classes = setOf("sort-order")).apply { value = "" }
		partitionSelect = SelectInput(partitionOptions(emptyList()), classes = setOf("type-filter")).apply { value = "" }
		userSelect = if (admin) {
			SelectInput(userOptions(emptyList()), classes = setOf("project-filter")).apply { value = "" }
		} else {
			null
		}
		filterCountSpan = Span("", classes = setOf("search-results"))
		lastRefreshedSpan = Span("", classes = setOf("last-refreshed"))
		statusElem = Span("", classes = setOf("refresh-status"))
		refreshButton = Button("Refresh", icon = "fas fa-sync").apply {
			title = "Reload the cluster queue"
		}

		div(classes = setOf("selection", "slurm-queue-toolbar")) {
			div(classes = setOf("search-box-container")) {
				add(this@SlurmQueueTable.searchInput)
				iconStyled("fas fa-search", classes = setOf("search-box-icon"))
			}
			div(classes = setOf("search-second-container")) {
				add(this@SlurmQueueTable.stateSelect)
				add(this@SlurmQueueTable.partitionSelect)
				this@SlurmQueueTable.userSelect?.let { add(it) }
				add(this@SlurmQueueTable.filterCountSpan)
			}
			div(classes = setOf("slurm-queue-refresh")) {
				add(this@SlurmQueueTable.lastRefreshedSpan)
				add(this@SlurmQueueTable.statusElem)
				add(this@SlurmQueueTable.refreshButton)
			}
		}

		searchInput.onEvent { input = { applyFilter() }; change = { applyFilter() } }
		stateSelect.onEvent { change = { applyFilter() } }
		partitionSelect.onEvent { change = { applyFilter() } }
		userSelect?.onEvent { change = { applyFilter() } }

		val columns = mutableListOf(
			ColumnDefinition<TabulatorProxy.Key>(
				title = "Logs",
				cssClass = "blocks-table-actions-col",
				formatterComponentFunction = proxy.formatter { row ->
					Div(classes = setOf("blocks-table-actions")).apply {
						button("", icon = "fas fa-file-alt").apply {
							title = "Open cluster job logs"
					}.onClick {
						// Off the click's own stack. KVision gives every Tabulator cell component a
						// Root of its own, so this handler runs inside the table's own rendering: the
						// panel would be built into the page's root from inside a cell's, and anything
						// that threw on the way would die in the cell's event dispatch - leaving the
						// click with nothing to show for itself and nothing said about why. Launched
						// instead, so the panel is built once the cell is done with the click, and a
						// failure reaches the app's error handler like any other.
						AppScope.launch {
							ClusterJobLogViewer.open(
								clusterJobId = row.clusterJobId,
								name = row.displayName(),
								chrome = ClusterJobLogChrome.SessionDock,
								panelBottom = this@SlurmQueueTable.logsDock,
							)
						}
					}
					}
				},
				headerSort = false,
				minWidth = 70
			),
			ColumnDefinition(
				title = "Slurm ID",
				formatterComponentFunction = proxy.formatter { row ->
					Span(row.slurmId?.toString() ?: "—")
				},
				sorterFunction = proxy.sorter { it.slurmId ?: Long.MAX_VALUE }
			),
			ColumnDefinition(
				title = "Cluster",
				formatterComponentFunction = proxy.formatter { row ->
					Span(row.loginName ?: row.loginId ?: "—")
				},
				sorterFunction = proxy.sorter { it.loginName ?: it.loginId ?: "" }
			),
			ColumnDefinition(
				title = "Name",
				formatterComponentFunction = proxy.formatter { row ->
					Span(row.displayName())
				},
				sorterFunction = proxy.sorter { it.displayName().lowercase() }
			),
			ColumnDefinition(
				title = "State",
				formatterComponentFunction = proxy.formatter { row ->
					stateBadge(row)
				},
				sorterFunction = proxy.sorter { it.state ?: it.runStatus.id }
			),
			ColumnDefinition(
				title = "Partition",
				formatterComponentFunction = proxy.formatter { row ->
					Span(row.partition ?: "—")
				},
				sorterFunction = proxy.sorter { it.partition ?: "" }
			),
			ColumnDefinition(
				title = "Reason",
				formatterComponentFunction = proxy.formatter { row ->
					Span(row.reason ?: "—").apply {
						row.reasonDescription?.let { title = it }
					}
				},
				sorterFunction = proxy.sorter { it.reason ?: "" }
			),
			ColumnDefinition(
				title = "Nodes",
				formatterComponentFunction = proxy.formatter { row ->
					Span(row.nodes ?: "—")
				},
				sorterFunction = proxy.sorter { it.nodes ?: "" }
			),
			ColumnDefinition(
				title = "Time",
				formatterComponentFunction = proxy.formatter { row ->
					val used = row.timeUsed ?: "—"
					val limit = row.timeLimit
					Span(if (limit != null) "$used / $limit" else used)
				},
				sorterFunction = proxy.sorter { it.timeUsed ?: "" }
			),
			ColumnDefinition(
				title = "Owner",
				formatterComponentFunction = proxy.formatter { row ->
					ownerCell(row)
				},
				sorterFunction = proxy.sorter { it.ownerLabel().lowercase() }
			)
		)
		if (admin) {
			columns.add(3, ColumnDefinition(
				title = "User",
				formatterComponentFunction = proxy.formatter { row ->
					Span(row.projectOwnerName ?: row.osUsername ?: row.slurmUser ?: "—")
				},
				sorterFunction = proxy.sorter { it.projectOwnerName ?: it.osUsername ?: "" }
			))
			columns.add(ColumnDefinition(
				title = "OS user",
				formatterComponentFunction = proxy.formatter { row ->
					Span(row.osUsername ?: row.slurmUser ?: "—")
				},
				sorterFunction = proxy.sorter { it.osUsername ?: it.slurmUser ?: "" }
			))
		}

		add(Tabulator.create(
			classes = setOf("table"),
			options = TabulatorOptions(
				layout = Layout.FITDATA,
				columns = columns,
				pagination = PaginationMode.LOCAL,
				paginationSize = 50
			)
		).also { proxy.tabulator = it })

		emptyElem = div(
			if (admin) {
				"No nextPYP jobs in the cluster queue. Jobs appear here while SLURM has them waiting or running."
			} else {
				"None of your jobs are in the cluster queue. Your jobs appear here while SLURM has them waiting or running."
			},
			classes = setOf("empty")
		)

		proxy.items = emptyList()
		applyFilter()
	}

	fun replaceRows(newRows: List<SlurmQueueRow>) {
		emptyElem.visible = newRows.isEmpty()
		proxy.items = newRows
		refreshFilterOptions(newRows)
		applyFilter()
	}

	private fun refreshFilterOptions(rows: List<SlurmQueueRow>) {
		val stateVal = stateSelect.value ?: ""
		stateSelect.options = stateOptions(rows)
		if (stateVal.isNotEmpty() && stateOptions(rows).none { it.first == stateVal }) {
			stateSelect.value = ""
		} else {
			stateSelect.value = stateVal
		}
		val partVal = partitionSelect.value ?: ""
		partitionSelect.options = partitionOptions(rows)
		if (partVal.isNotEmpty() && partitionOptions(rows).none { it.first == partVal }) {
			partitionSelect.value = ""
		} else {
			partitionSelect.value = partVal
		}
		userSelect?.let { select ->
			val userVal = select.value ?: ""
			select.options = userOptions(rows)
			if (userVal.isNotEmpty() && userOptions(rows).none { it.first == userVal }) {
				select.value = ""
			} else {
				select.value = userVal
			}
		}
	}

	private fun applyFilter() {
		val query = (searchInput.value ?: "").trim().lowercase()
		val stateVal = stateSelect.value ?: ""
		val partVal = partitionSelect.value ?: ""
		val userVal = userSelect?.value ?: ""
		proxy.filter = { row ->
			val matchesQuery = query.isEmpty()
				|| row.displayName().lowercase().contains(query)
				|| (row.projectName?.lowercase()?.contains(query) == true)
				|| (row.sessionName?.lowercase()?.contains(query) == true)
				|| (row.jobName?.lowercase()?.contains(query) == true)
				|| (row.slurmId?.toString()?.contains(query) == true)
				|| (row.loginName?.lowercase()?.contains(query) == true)
				|| (row.loginId?.lowercase()?.contains(query) == true)
			val matchesState = stateVal.isEmpty() || (row.state ?: row.runStatus.name) == stateVal
			val matchesPart = partVal.isEmpty() || row.partition == partVal
			val matchesUser = userVal.isEmpty()
				|| row.projectOwnerId == userVal
				|| row.projectOwnerName == userVal
			matchesQuery && matchesState && matchesPart && matchesUser
		}
		val shown = proxy.items.count { proxy.filter(it) }
		filterCountSpan.content = "Showing $shown of ${proxy.items.size} ${if (proxy.items.size == 1) "job" else "jobs"}"
		emptyElem.visible = proxy.items.isEmpty()
	}

	private fun stateOptions(rows: List<SlurmQueueRow>): List<Pair<String, String>> {
		val states = rows.map { it.state ?: it.runStatus.name }.distinct().sorted()
		return listOf("" to "All States") + states.map { it to it }
	}

	private fun partitionOptions(rows: List<SlurmQueueRow>): List<Pair<String, String>> {
		val parts = rows.mapNotNull { it.partition }.distinct().sorted()
		return listOf("" to "All Partitions") + parts.map { it to it }
	}

	private fun userOptions(rows: List<SlurmQueueRow>): List<Pair<String, String>> {
		val users = rows.mapNotNull { row ->
			val id = row.projectOwnerId ?: return@mapNotNull null
			id to (row.projectOwnerName ?: id)
		}.distinctBy { it.first }.sortedBy { it.second.lowercase() }
		return listOf("" to "All Users") + users
	}

	private fun stateBadge(row: SlurmQueueRow): Div {
		val slurm = row.state
		val (label, css, icon) = when (slurm?.uppercase()) {
			"PENDING" -> Triple(slurm, "status-waiting", "fas fa-clock")
			"RUNNING" -> Triple(slurm, "status-running", "fas fa-play-circle")
			"COMPLETING" -> Triple(slurm, "status-running", "fas fa-play-circle")
			"SUSPENDED" -> Triple(slurm, "status-canceled", "fas fa-pause")
			null -> when (row.runStatus) {
				RunStatus.Waiting -> Triple("Waiting", "status-waiting", "fas fa-clock")
				RunStatus.Running -> Triple("Running", "status-running", "fas fa-play-circle")
				RunStatus.Succeeded -> Triple("Succeeded", "status-succeeded", "fas fa-check")
				RunStatus.Failed -> Triple("Failed", "status-failed", "fas fa-times")
				RunStatus.Canceled -> Triple("Canceled", "status-canceled", "fas fa-ban")
			}
			else -> Triple(slurm, "status-waiting", "fas fa-circle")
		}
		return Div(classes = setOf("block-state-cell")).apply {
			span(classes = setOf("jobs-stat-badge", css)) {
				span(classes = setOf("icon")) { iconStyled(icon) }
				span(label)
			}
		}
	}

	private fun ownerCell(row: SlurmQueueRow): Div {
		return Div(classes = setOf("slurm-queue-owner-cell")).apply {
			val path = row.navigatePath()
			val label = row.ownerLabel()
			if (path != null) {
				link(label).onGo(path)
			} else {
				span(label)
			}
			row.arrayInfo?.let { info ->
				span("array ${info.ended}/${info.size}", classes = setOf("slurm-queue-array"))
			}
		}
	}
}


private fun SlurmQueueRow.displayName(): String =
	webName ?: clusterName ?: clusterJobId

private fun SlurmQueueRow.ownerLabel(): String {
	val project = projectName
	val job = jobName
	val session = sessionName
	return when {
		project != null && job != null -> "$project / $job"
		project != null -> project
		session != null -> session
		else -> "—"
	}
}

private fun SlurmQueueRow.navigatePath(): String? {
	if (projectOwnerId != null && projectId != null) {
		return if (jobId != null) {
			"/project/$projectOwnerId/$projectId/block/$jobId"
		} else {
			"/project/$projectOwnerId/$projectId"
		}
	}
	val sid = sessionId ?: return null
	return when (sessionTypeId) {
		SingleParticleSessionData.ID -> SingleParticleSessionView.path(sid)
		TomographySessionData.ID -> TomographySessionView.path(sid)
		else -> null
	}
}
