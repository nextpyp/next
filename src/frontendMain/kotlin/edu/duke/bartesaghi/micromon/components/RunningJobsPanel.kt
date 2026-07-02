package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.iconStyled
import edu.duke.bartesaghi.micromon.services.ProjectData
import edu.duke.bartesaghi.micromon.services.RunStatus
import io.kvision.html.span


/**
 * A right-hand sidebar for the dashboard that shows currently running jobs across projects.
 *
 * Uses the shared [RunningSidebarPanel] chrome (collapsible, resizable, styled like the
 * project Jobs/Run panel) and fills it with a date-grouped [RunningProject] tree.
 */
class RunningJobsPanel : RunningSidebarPanel(
	titleText = "Running Jobs",
	emptyText = "No running jobs",
	emptyIcon = "fas fa-inbox",
	loadOpen = { Storage.dashboardRunningJobsPanelOpen },
	saveOpen = { Storage.dashboardRunningJobsPanelOpen = it },
) {

	private val periods = RunningJobsPeriods()
	private val widgets = mutableListOf<RunningProject>()

	/** Replace the shown running projects. Closes any previously loaded project connections. */
	fun load(projects: List<ProjectData>) {

		close()
		widgets.clear()
		periods.clear()

		if (projects.isEmpty()) {
			showEmpty()
			return
		}

		clearList()
		listElem.add(periods.rootElem)
		for (project in projects) {
			val widget = RunningProject(project, periods)
			widget.onCountsChanged = { updateStats() }
			widgets.add(widget)
		}
		updateStats()
	}

	private fun updateStats() {
		val totalRunning = widgets.sumOf { it.runningJobCount }
		val totalWaiting = widgets.sumOf { it.waitingJobCount }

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

	override fun close() {
		widgets.forEach { it.close() }
		periods.clear()
	}
}
