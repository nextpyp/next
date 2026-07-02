package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.services.ProjectData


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
		val parts = mutableListOf<String>()
		if (totalRunning > 0) parts.add("$totalRunning running")
		if (totalWaiting > 0) parts.add("$totalWaiting queued")
		setStats(parts.joinToString(", "))
	}

	override fun close() {
		widgets.forEach { it.close() }
		periods.clear()
	}
}
