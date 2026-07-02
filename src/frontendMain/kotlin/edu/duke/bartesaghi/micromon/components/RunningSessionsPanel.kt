package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.iconStyled
import edu.duke.bartesaghi.micromon.services.RunStatus
import edu.duke.bartesaghi.micromon.services.SessionData
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.html.span


/**
 * A right-hand sidebar for the sessions page that lists currently running sessions.
 *
 * Uses the shared [RunningSidebarPanel] chrome (collapsible, resizable, styled like the
 * project Jobs/Run panel) and fills it with a date-grouped [RunningSessionsTree].
 */
class RunningSessionsPanel(
	private val viewport: Viewport,
) : RunningSidebarPanel(
	titleText = "Running Sessions",
	emptyText = "No running sessions",
	emptyIcon = "fas fa-server",
	loadOpen = { Storage.sessionsRunningPanelOpen },
	saveOpen = { Storage.sessionsRunningPanelOpen = it },
) {

	private val tree = RunningSessionsTree(viewport)

	/** Replace the shown running sessions. */
	fun load(sessions: List<SessionData>) {

		if (sessions.isEmpty()) {
			showEmpty()
			return
		}

		clearList()
		listElem.add(tree)
		tree.load(sessions)
		updateStats(sessions.size)
	}

	private fun updateStats(count: Int) {
		statsElem.removeAll()
		if (count <= 0) {
			statsElem.visible = false
			return
		}

		statsElem.visible = true
		statsElem.span(classes = setOf("running-panel-stat", "status-running")) {
			iconStyled(RunStatus.Running.toIcon(), classes = setOf("badge-icon"))
			span("$count running", classes = setOf("label"))
		}
	}
}
