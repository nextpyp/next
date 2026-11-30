package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.BlockPaths
import edu.duke.bartesaghi.micromon.components.ConnectionBanner
import edu.duke.bartesaghi.micromon.components.ProjectJobsLayout
import edu.duke.bartesaghi.micromon.components.ProjectJobsPanelHost
import edu.duke.bartesaghi.micromon.components.makeJobsPanelResizable
import edu.duke.bartesaghi.micromon.services.AuthType
import edu.duke.bartesaghi.micromon.services.ContainerNotice
import edu.duke.bartesaghi.micromon.services.ProjectData
import edu.duke.bartesaghi.micromon.services.Services
import edu.duke.bartesaghi.micromon.services.formatFetchBytes
import edu.duke.bartesaghi.micromon.services.unwrap
import edu.duke.bartesaghi.micromon.views.admin.Admin
import org.w3c.dom.get
import io.kvision.core.CssSize
import io.kvision.core.UNIT
import io.kvision.html.*
import io.kvision.panel.Root
import kotlinx.browser.document
import kotlinx.coroutines.delay
import kotlinx.dom.addClass
import kotlinx.dom.removeClass


class Viewport(val rootElem: Root) : Div(classes = setOf("viewport")) {

	val htmlElem = document.getElementsByTagName("html")[0]
	val bodyElem = document.getElementsByTagName("body")[0]

	val userElem = Div(classes = setOf("user-chrome"))
	/** The version under the logo; hovering it shows the next and pyp commits. */
	private val versionElem = Span("v${BuildData.version}", classes = setOf("version")).apply {
		title = this@Viewport.commitsTitle(null)
	}
	val navbarElem = NavbarEx().apply {
		// add the blab logo to the nav bar
		// clicking it sends you to the homepage
		brand.link("", "#/") {
			image("nextPYP_logo.svg", classes = setOf("logo"), alt = "nextPYP")
		}
		brand.add(versionElem)
	}

	val headerElem = div(classes = setOf("viewport-header")) {
		val viewport = this@Viewport
		add(viewport.navbarElem)
		add(viewport.userElem)
	}
	val viewsElem = div(classes = setOf("views"))

	/** Persistent shell for project and block views; keeps the jobs panel mounted between navigations. */
	private val projectJobsShell = div(classes = setOf("dock-page", "project-view"))
	private val projectJobsRow = projectJobsShell.div(classes = setOf("project-main-row"))
	private val projectJobsLeft = projectJobsRow.div(classes = setOf("project-main-left"))
	val sharedProjectJobsPanelRight = projectJobsRow.div(classes = setOf("panel-project-right")).also {
		makeJobsPanelResizable(it)
	}
	val maintenanceElem = div(classes = setOf("maintenance-banner")).apply {
		visible = false
	}
	val containerElem = div(classes = setOf("container-banner")).apply {
		visible = false
	}
	/** Says when the page lost its live connection to the server, with a button to reconnect. */
	val connectionElem = div(classes = setOf("connection-banner"))

	init {
		// Keep the connection and download notices under the header, ahead of the page.
		remove(containerElem)
		add(1, containerElem)
		remove(connectionElem)
		add(1, connectionElem)
		ConnectionBanner.attach(connectionElem)
	}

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

	private var userChromeGeneration = 0
	private var maintenanceGeneration = 0

	/** Ask the server on each page, so a pause started after login still appears. */
	fun updateMaintenanceBanner() {
		val generation = ++maintenanceGeneration
		AppScope.launch {
			val info = try {
				Services.admin.getInfo()
			} catch (t: Throwable) {
				null
			}
			if (generation != maintenanceGeneration) {
				return@launch
			}
			if (info != null) {
				versionElem.title = commitsTitle(info.pypCommit)
			}
			showNotice(maintenanceElem, info?.maintenance, failed = false)
			var notice = info?.containerNotice
			while (generation == maintenanceGeneration) {
				showContainer(notice)
				if (notice?.state != "downloading" && notice?.state != "verifying") {
					break
				}
				delay(2000)
				if (generation != maintenanceGeneration) {
					return@launch
				}
				notice = try {
					Services.admin.containerFetch().unwrap()
				} catch (t: Throwable) {
					notice
				}
			}
		}
	}

	private fun commitsTitle(pypCommit: String?): String =
		listOfNotNull(
			BuildData.commit.takeIf { it != "unknown" }?.let { "next ${it.take(8)}" },
			pypCommit?.let { "pyp ${it.take(8)}" }
		).joinToString(" · ").ifEmpty { "v${BuildData.version}" }

	private fun showContainer(notice: ContainerNotice?) {
		containerElem.removeAll()
		containerElem.removeCssClass("failed")
		if (notice == null) {
			containerElem.visible = false
			return
		}
		if (notice.state == "failed") {
			containerElem.addCssClass("failed")
		}
		containerElem.span(notice.message)
		if ((notice.state == "downloading" || notice.state == "verifying") && notice.total > 0) {
			val fraction = (notice.bytes.toDouble() / notice.total.toDouble()).coerceIn(0.0, 1.0)
			containerElem.div(classes = setOf("container-progress")) {
				div(classes = setOf("container-progress-track")) {
					div(classes = setOf("container-progress-fill")).apply {
						width = CssSize(fraction * 100.0, UNIT.perc)
					}
				}
				val amount = if (notice.state == "verifying") {
					"${formatFetchBytes(notice.bytes)} of ${formatFetchBytes(notice.total)} checked"
				} else {
					val left = (notice.total - notice.bytes).coerceAtLeast(0)
					"${formatFetchBytes(notice.bytes)} of ${formatFetchBytes(notice.total)}, ${formatFetchBytes(left)} left"
				}
				span(amount, classes = setOf("container-progress-label"))
			}
		} else if (notice.state == "downloading" && notice.bytes > 0) {
			containerElem.span(
				"${formatFetchBytes(notice.bytes)} downloaded",
				classes = setOf("container-progress-label")
			)
		}
		containerElem.visible = true
	}

	private fun showNotice(elem: Div, text: String?, failed: Boolean) {
		elem.removeAll()
		elem.removeCssClass("failed")
		if (text.isNullOrBlank()) {
			elem.visible = false
			return
		}
		if (failed) {
			elem.addCssClass("failed")
		}
		elem.span(text)
		elem.visible = true
	}

	fun updateUserChrome() {

		val generation = ++userChromeGeneration
		userElem.removeAll()

		// show a help link
		userElem.link("Help", "https://nextpyp.app/files/pyp/${BuildData.version}/docs/index.html", target = "_blank", icon = "fas fa-question-circle", classes = setOf("dashboard-status-icon"))

		// show a user link, or a login button, if needed
		val session = Session.get()
		if (session != null) {
			val signedInId = session.id
			userElem.link(session.name, icon = "fas fa-user").onGoToYourAccount()
			AppScope.launch {
				val info = Admin.info.get()
				if (generation != userChromeGeneration || info.authType != AuthType.Login || Session.get()?.id != signedInId) {
					return@launch
				}
				userElem.link("Logout", icon = "fas fa-sign-out-alt").onClick {
					logout {
						DashboardView.go()
					}
				}
			}
		} else {
			AppScope.launch {
				val info = Admin.info.get()
				if (generation != userChromeGeneration) {
					return@launch
				}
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

	/**
	 * Hide the current page, then [setView]. Use this when the old page must stop
	 * being interactive immediately (for example after confirming a project delete),
	 * because [View.close] can take a moment to tear down a large diagram.
	 */
	fun replaceView(view: View) {
		currentView?.elem?.visible = false
		projectJobsShell.visible = false
		try {
			setView(view)
		} finally {
			projectJobsShell.visible = true
		}
	}

	fun setView(view: View) {

		updateMaintenanceBanner()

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
			when (oldView) {
				is HasProjectJobsPanel,
				is ProjectView -> projectJobsLeft.remove(oldView.elem)
				else -> viewsElem.remove(oldView.elem)
			}
		}
		currentView = null
		projectJobsLayout = null

		// always clear the navbar
		navbarElem.removeAll()

		val projectView = view as? ProjectView
		val jobsView = view as? HasProjectJobsPanel
		val usesProjectJobsShell = projectView != null || jobsView != null
		if (!usesProjectJobsShell) {
			projectJobsShell.parent?.remove(projectJobsShell)
		}
		when {
			projectView != null -> {
				val host = projectJobsHost
				if (host != null && !sameProject(host.project, projectView.project)) {
					releaseProjectJobsHost()
				} else {
					host?.prepareForProjectView()
				}
				projectJobsLeft.removeAll()
				projectJobsLeft.add(view.elem)
				if (projectJobsShell.parent == null) {
					viewsElem.add(projectJobsShell)
				}
			}

			jobsView != null -> {
				ensureProjectJobsHost(jobsView.project)
				projectJobsHost!!.attachPanelRight(projectJobsLeft, projectJobsRow)
				projectJobsHost!!.showJobsPanel()
				projectJobsLayout = projectJobsHost!!.installLayout(view.elem, jobsView.focusJobId)
				projectJobsHost!!.installBlockActions(this, jobsView.focusJobId)
				projectJobsLayout!!.blockPage!!.showTab(BlockPaths.consumePendingTab())
				val openLogs = BlockPaths.consumePendingOpenLogs()
				projectJobsLeft.add(view.elem)
				if (projectJobsShell.parent == null) {
					viewsElem.add(projectJobsShell)
				}
				if (openLogs) {
					projectJobsHost!!.requestOpenLogsForFocusJob()
				}
			}

			else -> {
				releaseProjectJobsResources()
				viewsElem.add(view.elem)
			}
		}
		currentView = view

		// let the view initialize itself
		view.init(this)

		if (jobsView != null) {
			projectJobsHost?.connect()
		}
	}

	private fun ensureProjectJobsHost(project: ProjectData) {
		val host = projectJobsHost
		if (host == null || !sameProject(host.project, project)) {
			releaseProjectJobsHost()
			projectJobsHost = ProjectJobsPanelHost(project, sharedProjectJobsPanelRight)
		}
	}

	private fun releaseProjectJobsResources() {
		releaseProjectJobsHost()
		projectJobsShell.parent?.remove(projectJobsShell)
	}

	private fun releaseProjectJobsHost() {
		projectJobsHost?.close()
		projectJobsHost = null
		clearTransientJobsPanelMounts()
	}

	private fun sameProject(a: ProjectData, b: ProjectData): Boolean =
		a.owner.id == b.owner.id && a.projectId == b.projectId

	private fun clearTransientJobsPanelMounts() {
		for (child in sharedProjectJobsPanelRight.getChildren().toList()) {
			if (!child.hasCssClass("jobs-resize-handle")
				&& !child.hasCssClass("project-block-context-diagram")
			) {
				sharedProjectJobsPanelRight.remove(child)
			}
		}
	}
}
