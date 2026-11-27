package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.iconStyled
import edu.duke.bartesaghi.micromon.messages
import edu.duke.bartesaghi.micromon.receiveMessage
import edu.duke.bartesaghi.micromon.sendMessage
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Container
import io.kvision.html.span


/**
 * A right-hand sidebar for the dashboard that shows currently running jobs across projects.
 *
 * Uses the shared [RunningSidebarPanel] chrome (collapsible, resizable, styled like the
 * project Jobs/Run panel) and fills it with a date-grouped [RunningProject] tree.
 *
 * One websocket watches every running project, so a lab with many concurrent runs does not
 * open a socket (and ping loop) per project. Jobs that start after the page loads appear
 * on that same connection.
 */
class RunningJobsPanel : RunningSidebarPanel(
	titleText = "Running Jobs",
	emptyText = "No running jobs",
	emptyIcon = "fas fa-inbox",
	loadOpen = { Storage.dashboardRunningJobsPanelOpen },
	saveOpen = { Storage.dashboardRunningJobsPanelOpen = it },
) {

	private val periods = RunningJobsPeriods()
	private val widgets = HashMap<String, RunningProject>()
	private val transfersMonitor = TransfersMonitor()
	private val shownTransfers = LinkedHashMap<String, ProjectTransferData>()
	private val openedTransfers = HashSet<String>()
	private var connector: WebsocketConnector? = null
	private var visibleKeys: Set<String> = emptySet()
	private var hasFilter = false
	var onProjectsChanged: ((List<ProjectData>) -> Unit)? = null
	var onTransfer: ((ProjectTransferData) -> Unit)? = null
	/** Project title for a transfer row. The dashboard knows the name; the event does not. */
	var projectLabel: (userId: String, projectId: String) -> String? = { _, _ -> null }

	init {
		// Under the job list, same place as the project Jobs panel.
		pinBelowList(transfersMonitor)
		for (transfer in ProjectTransferShelf.load()) {
			shownTransfers[transfer.transferId] = transfer
		}
	}

	/** Import and export logs open in the page's bottom dock, same as project logs. */
	fun bindLogDock(panelBottom: Container, area: Container) {
		transfersMonitor.bindLogDock(panelBottom, area)
	}

	fun showTransfer(transfer: ProjectTransferData) {
		shownTransfers[transfer.transferId] = transfer
		paintTransfer(transfer)
		if (transfer.isActive() && openedTransfers.add(transfer.transferId)) {
			revealPanel()
		}
	}

	/** Project names may arrive after the first progress event. */
	fun repaintTransfers() {
		shownTransfers.values.forEach { paintTransfer(it) }
	}

	private fun paintTransfer(transfer: ProjectTransferData) {
		val name = projectLabel(transfer.userId, transfer.projectId)
		val label = when {
			name.isNullOrBlank() -> transfer.label
			transfer.label.startsWith(name) -> transfer.label
			else -> "$name · ${transfer.label}"
		}
		ProjectTransferShelf.remember(transfer)
		val shown = if (label == transfer.label) transfer else transfer.copy(label = label)
		transfersMonitor.update(shown, persist = false)
	}

	fun start(userId: String) {
		closeConnector()
		val connector = WebsocketConnector(RealTimeServices.runningProjects, autoReconnect = true) { signaler, input, output ->
			output.sendMessage(RealTimeC2S.ListenToRunningProjects(userId))
			val snapshot = input.receiveMessage<RealTimeS2C.RunningProjectsSnapshot>()
			signaler.connected()
			applySnapshot(snapshot)
			snapshot.transfers.forEach {
				showTransfer(it)
				onTransfer?.invoke(it)
			}
			// The shelf can still say Running or queued after the transfer finished.
			// The snapshot only carries active transfers, so ask for the ones it left out.
			refreshShelvedTransfers(snapshot.transfers.map { it.transferId }.toSet())
			for (msg in input.messages()) {
				when (msg) {
					is RealTimeS2C.RunningProjectAdded -> addOrReplace(msg.snapshot)
					is RealTimeS2C.RunningProjectRunInit -> {
						widget(msg.userId, msg.projectId)?.let { project ->
							project.applyJobNames(msg.jobNames)
							project.runInit(msg.runId, msg.timestamp, msg.jobIds)
						}
					}
					is RealTimeS2C.RunningProjectRunStart ->
						widget(msg.userId, msg.projectId)?.runStart(msg.runId)
					is RealTimeS2C.RunningProjectJobStart ->
						widget(msg.userId, msg.projectId)?.let { project ->
							project.applyJobName(msg.jobId, msg.jobName)
							project.jobStart(msg.runId, msg.jobId)
						}
					is RealTimeS2C.RunningProjectJobFinish ->
						widget(msg.userId, msg.projectId)?.jobFinish(msg.runId, msg.jobId, msg.status)
					is RealTimeS2C.RunningProjectRunFinish ->
						widget(msg.userId, msg.projectId)?.runFinish(msg.runId, msg.status)
					is RealTimeS2C.RunningProjectTransfer -> {
						showTransfer(msg.transfer)
						onTransfer?.invoke(msg.transfer)
					}
					else -> Unit
				}
			}
		}
		this.connector = connector
		connector.connect()
	}

	/**
	 * A refresh keeps whatever phase was saved last. If that was "queued" or a
	 * file-copy phase, the bar stays on Stop even though the transfer finished.
	 */
	private suspend fun refreshShelvedTransfers(liveIds: Set<String>) {
		val stale = ProjectTransferShelf.load().filter { row ->
			row.isActive() && row.transferId !in liveIds
		}
		val byProject = stale.groupBy { it.userId to it.projectId }
		for ((key, rows) in byProject) {
			val current = try {
				Services.projectTransfers.list(key.first, key.second)
			} catch (t: Throwable) {
				console.warn("Could not refresh a finished transfer", t)
				continue
			}
			val byId = current.associateBy { it.transferId }
			for (row in rows) {
				val fresh = byId[row.transferId] ?: row.copy(
					status = ProjectTransferStatus.Finished,
					progress = row.progress.copy(phase = "done", message = "Finished")
				)
				showTransfer(fresh)
				onTransfer?.invoke(fresh)
			}
		}
	}

	/** Show only these projects in the tree. Others keep receiving events off-screen. */
	fun show(projects: List<ProjectData>) {
		hasFilter = true
		visibleKeys = projects.map { projectKey(it) }.toSet()
		if (widgets.isEmpty()) {
			showEmpty()
			updateStats()
			return
		}
		clearList()
		listElem.add(periods.rootElem)
		for ((key, widget) in widgets) {
			widget.setAttached(key in visibleKeys)
		}
		if (visibleKeys.isEmpty()) {
			showEmpty()
		}
		updateStats()
	}

	private fun applySnapshot(snapshot: RealTimeS2C.RunningProjectsSnapshot) {
		for (widget in widgets.values) {
			widget.close()
		}
		widgets.clear()
		periods.clear()
		for (item in snapshot.projects) {
			addOrReplace(item, notify = false)
		}
		notifyProjectsChanged()
	}

	private fun addOrReplace(snapshot: RunningProjectSnapshot, notify: Boolean = true) {
		val key = projectKey(snapshot.project)
		widgets.remove(key)?.close()
		val widget = RunningProject(snapshot.project, periods)
		widget.onCountsChanged = { updateStats() }
		widget.applySnapshot(snapshot)
		widget.setAttached(!hasFilter || key in visibleKeys)
		widgets[key] = widget
		if (!hasFilter || key in visibleKeys) {
			clearList()
			listElem.add(periods.rootElem)
		}
		updateStats()
		if (notify) {
			notifyProjectsChanged()
		}
	}

	private fun widget(userId: String, projectId: String): RunningProject? =
		widgets["$userId/$projectId"]

	private fun projectKey(project: ProjectData) =
		"${project.owner.id}/${project.projectId}"

	private fun notifyProjectsChanged() {
		onProjectsChanged?.invoke(widgets.values.map { it.project })
	}

	private fun updateStats() {
		val totalRunning = widgets.values.sumOf { it.runningJobCount }
		val totalWaiting = widgets.values.sumOf { it.waitingJobCount }

		statsElem.removeAll()
		if (totalRunning <= 0 && totalWaiting <= 0) {
			statsElem.visible = false
			return
		}

		statsElem.visible = true

		fun statChip(status: RunStatus, count: Int, label: String) {
			statsElem.span(classes = setOf("running-panel-stat", "status-${status.name.lowercase()}")) {
				iconStyled(status.toIcon(), classes = setOf("badge-icon"))
				span("$count $label", classes = setOf("label"))
			}
		}

		if (totalRunning > 0) {
			statChip(RunStatus.Running, totalRunning, "running")
		}
		if (totalWaiting > 0) {
			statChip(RunStatus.Waiting, totalWaiting, "queued")
		}
	}

	private fun closeConnector() {
		connector?.disconnect()
		connector = null
	}

	override fun close() {
		closeConnector()
		widgets.values.forEach { it.close() }
		widgets.clear()
		periods.clear()
	}
}
