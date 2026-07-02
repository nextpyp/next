package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.services.SessionData
import edu.duke.bartesaghi.micromon.views.Viewport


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
		setStats("${sessions.size} running")
	}
}
