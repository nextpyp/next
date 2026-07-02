package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.services.SessionData
import edu.duke.bartesaghi.micromon.services.SingleParticleSessionData
import edu.duke.bartesaghi.micromon.services.TomographySessionData
import edu.duke.bartesaghi.micromon.views.Viewport
import edu.duke.bartesaghi.micromon.views.onGoToSingleParticleSession
import edu.duke.bartesaghi.micromon.views.onGoToTomographySession
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.html.link
import kotlin.js.Date


/**
 * A right-hand sidebar for the sessions page that lists currently running sessions.
 *
 * Uses the shared [RunningSidebarPanel] chrome (collapsible, resizable, styled like the
 * project Jobs/Run panel) and fills it with a row per running session.
 */
class RunningSessionsPanel(
	private val viewport: Viewport
) : RunningSidebarPanel(
	titleText = "Running Sessions",
	emptyText = "No running sessions",
	emptyIcon = "fas fa-server",
	loadOpen = { Storage.sessionsRunningPanelOpen },
	saveOpen = { Storage.sessionsRunningPanelOpen = it },
) {

	/** Replace the shown running sessions. */
	fun load(sessions: List<SessionData>) {

		if (sessions.isEmpty()) {
			showEmpty()
			return
		}

		clearList()
		for (session in sessions.sortedBy { it.created }) {
			listElem.add(Div(classes = setOf("running-item")).apply {
				link(session.numberedName, classes = setOf("name-link")).apply {
					when (session) {
						is SingleParticleSessionData -> onGoToSingleParticleSession(this@RunningSessionsPanel.viewport, session)
						is TomographySessionData -> onGoToTomographySession(this@RunningSessionsPanel.viewport, session)
					}
				}
				div("Started at " + Date(session.created).toLocaleString(), classes = setOf("timestamp"))
			})
		}
		setStats("${sessions.size} running")
	}
}
