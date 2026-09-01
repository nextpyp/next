package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.services.SessionData
import io.kvision.core.Container
import io.kvision.html.*
import io.kvision.panel.stackPanel


/**
 * Self-contained jobs dock for a session view.
 * Unlike project block views, sessions keep the dock on the view itself rather than in [Viewport],
 * so widgets are never reparented across destroyed view roots.
 */
class SessionJobsDock(
	private val session: SessionData?,
) {

	private val panelRight = Div(classes = setOf("panel-project-right"))
	private val stackPanel = panelRight.stackPanel(activateLast = false)
	val panelBottom = Div(classes = setOf("panel-project-bottom"))

	val jobsMonitor = SessionJobsMonitor(session, panelBottom)

	lateinit var layout: JobsDockLayout
		private set

	init {
		stackPanel.add(jobsMonitor)
		makeJobsPanelResizable(panelRight)
		makeDockedLogsPanelResizable(panelBottom)
	}

	fun attach(viewRoot: Container) {
		viewRoot.addCssClass("session-view")
		layout = viewRoot.installSessionJobsDockLayout(
			panelBottom,
			panelRight,
			sessionPageInitialTab = if (session == null) SessionPageTab.Parameters else null,
		)

		jobsMonitor.parent?.remove(jobsMonitor)
		stackPanel.add(jobsMonitor)

		jobsMonitor.logArea = layout.logArea
		layout.sessionPage?.runButtonHost?.let { host ->
			jobsMonitor.mountStatusBarRunButton(host)
		}
	}

	fun close() {
		jobsMonitor.panelBottom = null
		jobsMonitor.logArea = null
	}
}
