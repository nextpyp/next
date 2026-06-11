package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.ProjectJobsLayout
import edu.duke.bartesaghi.micromon.components.BlockPaths
import edu.duke.bartesaghi.micromon.components.ProjectJobsPanelHost
import edu.duke.bartesaghi.micromon.services.AuthType
import edu.duke.bartesaghi.micromon.views.admin.Admin
import org.w3c.dom.get
import io.kvision.html.*
import io.kvision.panel.Root
import kotlinx.browser.document
import kotlinx.dom.addClass
import kotlinx.dom.removeClass


class Viewport(val rootElem: Root) : Div(classes = setOf("viewport")) {

	val htmlElem = document.getElementsByTagName("html")[0]
	val bodyElem = document.getElementsByTagName("body")[0]

	val userElem = Div(classes = setOf("user-chrome"))
	val navbarElem = NavbarEx().apply {
		// add the blab logo to the nav bar
		// clicking it sends you to the homepage
		brand.link("", "#/") {
			image("nextPYP_logo.svg", classes = setOf("logo"), alt = "nextPYP")
		}
		brand.span("v${BuildData.version}", classes = setOf("version"))
	}

	val headerElem = div(classes = setOf("viewport-header")) {
		val viewport = this@Viewport
		add(viewport.navbarElem)
		add(viewport.userElem)
	}
	val viewsElem = div(classes = setOf("views"))

	/** Persistent shell for project block views; keeps the jobs panel mounted between navigations. */
	private val projectJobsShell = div(classes = setOf("dock-page", "project-view"))
	private val projectJobsRow = projectJobsShell.div(classes = setOf("project-main-row"))
	private val projectJobsLeft = projectJobsRow.div(classes = setOf("project-main-left"))

	private var currentView: View? = null
	private var projectJobsHost: ProjectJobsPanelHost? = null

	/** Set when the active view is a [HasProjectJobsPanel]; use [requireProjectJobsLayout] from [View.init]. */
	var projectJobsLayout: ProjectJobsLayout? = null
		private set

	fun requireProjectJobsLayout(): ProjectJobsLayout =
		projectJobsLayout ?: error("View is not a project block view")

	/** Updates the breadcrumb label for the currently open block. */
	fun updateFocusJobName(name: String) {
		navbarElem.updateLastBreadcrumb(name)
	}

	fun updateUserChrome() {

		userElem.removeAll()

		// show a help link
		userElem.link("Help", "https://nextpyp.app/files/pyp/${BuildData.version}/docs/index.html", target = "_blank", icon = "fas fa-question-circle", classes = setOf("dashboard-status-icon"))

		// show a user link, or a login button, if needed
		val session = Session.get()
		if (session != null) {
			userElem.link(session.name, icon = "fas fa-user").onGoToYourAccount()
		} else {
			AppScope.launch {
				val info = Admin.info.get()
				when (info.authType) {

					AuthType.Login -> {
						userElem.link("Login", icon = "fas fa-sign-in-alt")
							.onGoToLogin()
					}

					else -> Unit
				}
			}
		}
	}

	fun setView(view: View) {

		// safety: check that this view is registered in the app
		App.checkView(view)

		// update the viewport mode
		for (mode in View.Mode.values()) {
			htmlElem?.removeClass(mode.className)
			bodyElem?.removeClass(mode.className)
			rootElem.removeCssClass(mode.className)
			removeCssClass(mode.className)
		}
		view.mode?.let { mode ->
			htmlElem?.addClass(mode.className)
			bodyElem?.addClass(mode.className)
			rootElem.addCssClass(mode.className)
			addCssClass(mode.className)
		}

		// update the user chrome
		if (view.showsUserChrome) {
			updateUserChrome()
			userElem.visible = true
		} else {
			userElem.visible = false
		}

		// cleanup the old view
		currentView?.let { oldView ->
			oldView.close()
			if (oldView is HasProjectJobsPanel) {
				projectJobsLeft.remove(oldView.elem)
			} else {
				viewsElem.remove(oldView.elem)
			}
		}
		projectJobsShell.parent?.remove(projectJobsShell)
		currentView = null
		projectJobsLayout = null

		// always clear the navbar
		navbarElem.removeAll()

		val jobsView = view as? HasProjectJobsPanel
		if (jobsView != null) {
			val host = projectJobsHost
			if (host == null
				|| host.project.owner.id != jobsView.project.owner.id
				|| host.project.projectId != jobsView.project.projectId
			) {
				projectJobsHost?.close()
				projectJobsHost = ProjectJobsPanelHost(jobsView.project)
			}
			projectJobsHost!!.attachPanelRight(projectJobsLeft, projectJobsRow)
			projectJobsLayout = projectJobsHost!!.installLayout(view.elem, jobsView.focusJobId)
			projectJobsLayout!!.blockPage!!.showTab(BlockPaths.consumePendingTab())
			val openLogs = BlockPaths.consumePendingOpenLogs()
			projectJobsLeft.add(view.elem)
			viewsElem.add(projectJobsShell)
			if (openLogs) {
				projectJobsHost!!.requestOpenLogsForFocusJob()
			}
		} else {
			projectJobsHost?.close()
			projectJobsHost = null
		}

		// add the new view
		if (jobsView == null) {
			viewsElem.add(view.elem)
		}
		currentView = view

		// let the view initialize itself
		view.init(this)

		if (jobsView != null) {
			projectJobsHost?.installBlockActions(this, jobsView.focusJobId)
			projectJobsHost?.connect()
		}
	}
}
