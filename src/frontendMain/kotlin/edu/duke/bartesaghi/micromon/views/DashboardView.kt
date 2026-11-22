package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.admin.Admin
import io.kvision.core.*
import edu.duke.bartesaghi.micromon.components.LabeledToggle
import io.kvision.form.select.SelectInput
import io.kvision.form.text.TextInput
import io.kvision.form.text.text
import io.kvision.html.*
import io.kvision.modal.Modal
import io.kvision.navbar.navLink
import io.kvision.utils.perc
import kotlinext.js.jsObject
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.w3c.dom.HTMLElement
import kotlin.js.Date


fun Widget.onGoToDashboard() {
	onGo(DashboardView.path())
}

/**
 * How long a selection waits before asking the server for a project's size.
 * Covers the browser's double-click window, since opening a project fires the click handler first
 * and the size scan is a `du` over the whole project folder.
 */
private const val SIZE_REQUEST_DELAY_MS = 250L

class DashboardView : View {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.register("^${path()}$") {
				viewport.setView(DashboardView())
			}
		}

		fun path() = "/dashboard"

		fun go() {
			routing.go(path())
		}

		/** Swap to the dashboard now, without waiting for hash-route handlers. */
		fun goNow(viewport: Viewport) {
			routing.show(path())
			viewport.replaceView(DashboardView())
		}

		private var live: DashboardView? = null

		/** Put a project back if an optimistic delete failed after this dashboard was shown. */
		fun restoreIfHidden(project: ProjectData) {
			live?.restoreDeletedProject(project)
		}
	}

	enum class SharingOption(
		override val id: String,
		val label: String,
		val filter: (User.Session, ProjectData) -> Boolean
	) : Identified {

		Mine("my", "My Projects", { user, project ->
			user.id == project.owner.id
		}),

		Shared("shared", "Shared Projects", { user, project ->
			user.id != project.owner.id
		}),

		All("all", "All Projects", { _, _ ->
			true
		});

		companion object {

			operator fun get(id: String?): SharingOption? =
				values().find { it.id == id }
		}
	}

	enum class SortOrder(
		override val id: String,
		val label: String
	) : Identified {

		Number("number", "By Number"),
		Alphabetical("alphabetical", "By Name"),
		Owner("owner", "By Owner"),
		Chronologically("chronologically", "By Created"),
		Blocks("blocks", "By Blocks"),
		LastRun("lastrun", "By Last run");

		companion object {

			operator fun get(id: String?): SortOrder? =
				values().find { it.id == id }
		}

		/** Default direction when this sort is first selected. */
		val defaultAscending: Boolean
			get() = when (this) {
				Number, Alphabetical, Owner -> true
				Chronologically, Blocks, LastRun -> false
			}
	}

	enum class ViewMode(
		override val id: String,
		val label: String
	) : Identified {

		Grid("grid", "Grid"),
		List("list", "List");

		companion object {

			operator fun get(id: String?): ViewMode? =
				values().find { it.id == id }
		}
	}

	override val routed = Companion
	override val elem = Div(classes = setOf("dock-stage", "dashboard"))

	private val selectionElem = Div(classes = setOf("selection"))
	private val selectionButtonsElem = Div(classes = setOf("selection-buttons"))
	private val projectSizeElem = Div(classes = setOf("project-size-readout"))
	private val projectsElem = Div(classes = setOf("projects"))
	private val runningJobsPanel = RunningJobsPanel()
	/** Covers the project list when logs are untucked, same role as the project page's log area. */
	private val logArea = Div(classes = setOf("project-log-area", "dashboard-log-area"))
	/** Bottom dock for import and export logs. */
	private val logDock = Div(classes = setOf("panel-project-bottom"))
	private val searchResultsElem = Span(classes = setOf("search-results"))
	private val dashboardListColumns = listOf(
		ResizableListColumns.Column(defaultPx = 130, minPx = 80),
		ResizableListColumns.Column(defaultPx = 220, minPx = 120),
		ResizableListColumns.Column(defaultPx = 120, minPx = 70),
		ResizableListColumns.Column(defaultPx = 120, minPx = 70),
		ResizableListColumns.Column(defaultPx = 70, minPx = 50, maxPx = 140),
		ResizableListColumns.Column(defaultPx = 120, minPx = 70),
		ResizableListColumns.Column(defaultPx = 72, minPx = 56, maxPx = 100, resizable = false),
	)
	private val searchBox = TextInput(classes = setOf("search-box")).apply {
		placeholder = "Search projects…"
	}
	private val sharingSelect = SelectInput(
		SharingOption.values().map { it.id to it.label },
		classes = setOf("sharing")
	).apply {
		value = Storage.projectSharingFilter ?: SharingOption.All.id
	}

	/** Base options (My/Shared/All) plus one option per distinct project owner. Updated when projects load. */
	private fun sharingOptions(): List<Pair<String, String>> {
		val base = SharingOption.values().map { it.id to it.label }
		val users = projects
			.map { it.owner }
			.distinctBy { it.id }
			.sortedBy { it.name?.lowercase() ?: it.id }
		val userOptions = users.map { it.id to ("${it.name ?: it.id}") }
		return base + userOptions
	}

	private val sortSelect = SelectInput(
		SortOrder.values().map { it.id to it.label },
		classes = setOf("sort-order")
	).apply {
		value = (Storage.projectSortOrder ?: SortOrder.Number).id
	}

	private val starredOnlyToggle = LabeledToggle(
		value = Storage.showStarredProjectsOnly == true,
		title = "Show only starred projects",
		classes = setOf("labeled-toggle", "starred-only-toggle"),
		starLabel = true
	)

	private var viewMode: ViewMode = Storage.projectViewMode ?: ViewMode.Grid
	private var sortAscending: Boolean =
		(Storage.projectSortOrder ?: SortOrder.Number).defaultAscending
	private val gridViewButton = Button("", icon = "fas fa-th", classes = setOf("view-mode-btn")).apply {
		title = "Grid view"
	}
	private val listViewButton = Button("", icon = "fas fa-list", classes = setOf("view-mode-btn")).apply {
		title = "List view"
	}

	private val projects = ArrayList<ProjectData>()
	private val allRunningProjects = ArrayList<ProjectData>()
	private val projectElems = HashMap<ProjectData, Widget>()

	/** indexed by projectId */
	private val projectSizes = HashMap<String, ProjectSizes?>()

	/** indexed by projectId */
	private val projectStats = HashMap<String, ProjectStats>()

	/**
	 * Import cards are refreshed when the project first appears and again when the
	 * import finishes. A slower reply must not paint over a newer one.
	 */
	private val importCardRefresh = HashMap<String, Int>()

	private var selectedProject: ProjectData? = null
	private var sizeRequestId = 0

	private fun projectKey(project: ProjectData): String =
		ProjectActions.key(project)

	private fun isStarred(project: ProjectData): Boolean =
		ProjectActions.isStarred(project)

	private fun setStarred(project: ProjectData, starred: Boolean) {
		ProjectActions.setStarred(project, starred)
	}

	override fun init(viewport: Viewport) {

		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open")
					.onGoToDashboard()
			}
		}

		if (Session.get() == null) {
			elem.div(classes = setOf("dock-window")) {

				AppScope.launch {

					val info = Admin.infoAfterBootstrap()
					if (info.needsBootstrap) {
						routing.go(AdminView.setupPath())
						return@launch
					}
					when (info.authType) {

						AuthType.Login -> {
							gateMessage(
								icon = "fas fa-sign-in-alt",
								title = "Sign in required",
								message = "Please sign in before using this application. If you do not have an account, contact your administrator to get one."
							) {
								button("Login", "fas fa-sign-in-alt")
									.onGoToLogin()
							}
						}

						AuthType.ReverseProxy -> {
							gateMessage(
								icon = "fas fa-user-lock",
								title = "Access not granted",
								message = "You have not been granted access to this application. Contact your administrator to request access."
							)
						}

						AuthType.None -> {
							gateMessage(
								icon = "fas fa-award",
								title = "Unexpected state",
								message = "This should be impossible to see... but you're seeing it anyway, so, uhh... congrats? Here's a prize I guess:"
							) {
								div {
									style {
										fontSize = 500.perc
										color = Color.hex(0xc5d0db)
									}
									icon("fas fa-award")
									icon("fas fa-trophy")
									icon("fas fa-medal")
								}
							}
						}
					}
				}
			}
			return
		}

		val setupBanner = Div(classes = setOf("setup-banner")).apply { visible = false }
		elem.add(setupBanner)
		AppScope.launch {
			val info = try {
				Admin.info.get()
			} catch (t: Throwable) {
				return@launch
			}
			if (!info.adminLoggedIn) {
				return@launch
			}
			if (kotlinx.browser.window.localStorage.getItem("nextpyp-hide-setup-banner") == "1") {
				return@launch
			}
			val status = try {
				Services.admin.getSetupStatus()
			} catch (t: Throwable) {
				return@launch
			}
			if (!status.bindsEmpty && !status.pendingConfig) {
				return@launch
			}
			setupBanner.removeAll()
			setupBanner.span(
				if (status.bindsEmpty) {
					"nextPYP can't see any data folders yet."
				} else {
					"configuration changes pending: run nextpyp config apply"
				}
			)
			setupBanner.div(classes = setOf("setup-banner-actions")) {
				button("Setup", "fas fa-clipboard-check").onClick {
					routing.go(AdminView.setupPath())
				}
				button("Dismiss").onClick {
					kotlinx.browser.window.localStorage.setItem("nextpyp-hide-setup-banner", "1")
					setupBanner.visible = false
				}
			}
			setupBanner.visible = true
		}
		val mainRow = Div(classes = setOf("panel-host-row"))
		val mainLeft = Div(classes = setOf("panel-host-left"))
		mainLeft.div(classes = setOf("dock-window")) {
			add(selectionElem)
			add(selectionButtonsElem)
		}
		val mainHost = Div(classes = setOf("dashboard-main"))
		mainHost.add(projectsElem)
		mainHost.add(logArea)
		val snapshotElem = Div(classes = setOf("database-snapshot")).apply {
			visible = false
		}
		mainHost.add(snapshotElem)
		AppScope.launch {
			val info = try {
				Admin.info.get()
			} catch (_: Throwable) {
				return@launch
			}
			if (!info.adminLoggedIn) {
				return@launch
			}
			val report = try {
				Services.admin.databaseSnapshot().unwrap()
			} catch (_: Throwable) {
				null
			} ?: return@launch
			snapshotElem.span(report.sentence())
			snapshotElem.visible = true
		}
		mainHost.onClick { event ->
			val target = event.target as? org.w3c.dom.Element
			// A card handles its own click, including clicking it again to clear.
			// The log dock is not the canvas.
			if (target?.closest(".project, .dashboard-log-area, .panel-project-bottom") != null) {
				return@onClick
			}
			if (selectedProject != null) {
				selectNothing()
			}
		}
		mainLeft.add(mainHost)
		mainLeft.add(logDock)
		runningJobsPanel.bindLogDock(logDock, logArea)
		mainRow.add(mainLeft)

		val panelRight = Div(classes = setOf("panel-project-right"))
		panelRight.add(runningJobsPanel)
		mainRow.add(panelRight)

		elem.add(mainRow)

		makeJobsPanelResizable(panelRight)

		buildPersistentToolbar()

		searchBox.onEvent {
			keyup = {
				updateRunningFilters()
			}
		}
		sharingSelect.onEvent {
			change = {
				Storage.projectSharingFilter = sharingSelect.value
				updateRunningFilters()
			}
		}
		sortSelect.onEvent {
			change = {
				val order = SortOrder[sortSelect.value] ?: SortOrder.Number
				Storage.projectSortOrder = order
				sortAscending = order.defaultAscending
				updateSearchResults()
			}
		}
		starredOnlyToggle.onChange = { starredOnly ->
			Storage.showStarredProjectsOnly = starredOnly
			updateRunningFilters()
		}
		gridViewButton.onClick {
			setViewMode(ViewMode.Grid)
		}
		listViewButton.onClick {
			setViewMode(ViewMode.List)
		}

		live = this
		loadProjects {
			selectNothing()
		}
		loadRunningJobs()
	}

	override fun close() {
		if (live === this) {
			live = null
		}
		RowActionsMenu.closeOpen()
		ClusterJobLogViewer.prepareDockForLayoutRebuild(logDock)
		runningJobsPanel.close()
	}

	private fun buildPersistentToolbar() {

		selectionElem.removeAll()
		selectionButtonsElem.removeAll()

		selectionElem.div(classes = setOf("dashboard-filters")) {
			div(classes = setOf("search-box-container")) {
				add(searchBox)
				iconStyled("fas fa-search", classes = setOf("search-box-icon"))
			}
			div(classes = setOf("search-second-container")) {
				add(sharingSelect)
				add(sortSelect)
				add(starredOnlyToggle)
				add(searchResultsElem)
				div(classes = setOf("view-mode-toggle")) {
					add(listViewButton)
					add(gridViewButton)
				}
			}
		}

		val isDemo = Session.get()?.isdemo ?: true

		selectionButtonsElem.button("Create New Project", icon = "fas fa-plus-square").enableClickIf(!isDemo) {
			showCreateProjectPopup()
		}
		selectionButtonsElem.button("Import Project", icon = "fas fa-file-import").enableClickIf(!isDemo) {
			ProjectImportDialog(null, emptyList()) { result ->
				onTransfer(result.transfer)
				if (projects.none { it.projectId == result.project.projectId && it.owner.id == result.project.owner.id }) {
					projects.add(result.project)
					updateSearchResults()
				}
			}.show()
		}

		selectionButtonsElem.button("Go to Sessions", icon = "fas fa-server")
			.onClick {
				SessionsView.go()
			}

		selectionButtonsElem.add(projectSizeElem)
		projectSizeElem.visible = false
		updateViewModeButtons()
	}

	private fun setViewMode(mode: ViewMode) {
		if (viewMode == mode) return
		viewMode = mode
		Storage.projectViewMode = mode
		updateViewModeButtons()
		updateSearchResults()
		selectedProject?.let { select(it) }
	}

	private fun updateViewModeButtons() {
		gridViewButton.removeCssClass("active")
		listViewButton.removeCssClass("active")
		when (viewMode) {
			ViewMode.Grid -> {
				gridViewButton.addCssClass("active")
				projectsElem.removeCssClass("list-mode")
				projectsElem.addCssClass("grid-mode")
			}
			ViewMode.List -> {
				listViewButton.addCssClass("active")
				projectsElem.removeCssClass("grid-mode")
				projectsElem.addCssClass("list-mode")
			}
		}
	}

	private fun showCreateProjectPopup() {

		val win = Modal(
			caption = "Create New Project",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "create-project-popup")
		)

		val nameText = win.text(label = "Name")
		val loginHolder = win.div(classes = setOf("create-project-login"))
		var loginSelect: SelectInput? = null
		val folderChooser = CreateFolderChooser().control("Folder")
		val advancedCheck = LabeledToggle(
			value = false,
			label = "Choose folder location (advanced)",
		)
		val advancedSection = Div(classes = setOf("create-project-advanced")).apply {
			visible = false
			add(folderChooser)
		}
		win.add(advancedCheck)
		win.add(advancedSection)
		advancedCheck.onEvent {
			change = { advancedSection.visible = advancedCheck.value }
		}
		val errorsElem = win.div()
		val createButton = Button("Create")
			.also { win.addButton(it) }

		nameText.onEvent {
			input = {
				val name = nameText.value ?: ""
				AppScope.launch {
					if (name.isNotBlank()) {
						val suggested = Services.projects.suggestFolderName(name)
						folderChooser.input.setFolderName(suggested)
					} else {
						folderChooser.input.setFolderName("")
					}
				}
			}
		}

		AppScope.launch {
			folderChooser.value = Services.projects.pickFolder()
			folderChooser.input.setFolderName("")
		}
		AppScope.launch {
			val logins = try {
				Services.projects.slurmLogins()
			} catch (_: Throwable) {
				return@launch
			}
			if (logins.size < 2) {
				return@launch
			}
			loginHolder.div("SLURM login node")
			val select = BodySelectInput(
				logins.map { login ->
					val suffix = if (login.default) " (default)" else ""
					login.id to "${login.name}$suffix"
				}
			).apply {
				value = logins.firstOrNull { it.default }?.id ?: logins.first().id
			}
			loginHolder.add(select)
			loginSelect = select
		}

		fun submit() {

			val name = nameText.value
				?.takeIf { it.isNotBlank() }
				?: return
			val path = folderChooser.value?.takeIf { it.isNotBlank() }

			createButton.disabled = true

			AppScope.launch {

				val project = try {
					Services.projects.create(name, path, loginSelect?.value)
				} catch (t: Throwable) {
					errorsElem.removeAll()
					errorsElem.errorMessage(t)
					return@launch
				} finally {
					createButton.enabled = true
				}

				win.hide()
				routing.go(ProjectView.path(project))
			}
		}

		createButton.onClick { submit() }
		nameText.onEnter { submit() }

		win.focusASAP(nameText)
		win.show()
	}

	/** Drops any size request that hasn't been sent yet, eg when a click turns out to be a double-click. */
	private fun cancelPendingSizeRequest() {
		sizeRequestId += 1
	}

	private fun selectNothing() {

		selectedProject = null
		cancelPendingSizeRequest()

		for (elem in projectElems.values) {
			elem.removeCssClass("selected")
		}

		projectSizeElem.removeAll()
		projectSizeElem.visible = false
	}

	private fun select(project: ProjectData) {

		selectedProject = project
		val requestId = ++sizeRequestId

		for (elem in projectElems.values) {
			elem.removeCssClass("selected")
		}
		projectElems[project]?.addCssClass("selected")

		projectSizeElem.visible = true
		projectSizeElem.removeAll()
		projectSizeElem.div(classes = setOf("project-size-label")) {
			content = "Project Size"
		}
		val valueElem = projectSizeElem.div(classes = setOf("project-size-value"))
		valueElem.span("Calculating…", classes = setOf("project-size-sizer"))
		valueElem.span("Calculating…", classes = setOf("project-size-calculating"))

		AppScope.launch {

			// Opening a project double-clicks the card, which fires the click handler first.
			// Hold off until the double-click window passes so we don't start a project-wide
			// size scan that the server can't cancel and nobody will read.
			if (projectSizes[project.projectId] == null) {
				delay(SIZE_REQUEST_DELAY_MS)
				if (requestId != sizeRequestId) {
					return@launch
				}
			}

			val sizes = getProjectSizes(project)
			if (requestId != sizeRequestId || selectedProject?.projectId != project.projectId) {
				return@launch
			}
			valueElem.removeAll()
			valueElem.span("Calculating…", classes = setOf("project-size-sizer"))
			valueElem.span(
				sizes.filesystemBytes?.toBytesString() ?: "???",
				classes = setOf("project-size-bytes")
			)
		}
	}

	private fun loadProjects(block: () -> Unit) {

		projectsElem.removeAll()

		val session = Session.get() ?: return

		AppScope.launch {

			val loadingElem = projectsElem.loading("Fetching projects ...")
			try {
				val projects = try {
					delayAtLeast(200) { Services.projects.list(session.id) }
				} catch (t: Throwable) {
					projectsElem.errorMessage(t)
					return@launch
				}

				val visible = projects.filter { !ProjectActions.isPendingDelete(it) }
				this@DashboardView.projects.apply {
					clear()
					addAll(visible)
				}
				sharingSelect.options = sharingOptions()
				val currentValue = sharingSelect.value
				val validIds = sharingOptions().map { it.first }.toSet()
				if (currentValue != null && currentValue !in validIds) {
					sharingSelect.value = SharingOption.All.id
					Storage.projectSharingFilter = SharingOption.All.id
				}

				// Resolve Blocks/Last-run stats (and fill card meta) before the first paint so
				// cards are not shown in a placeholder order and then reshuffled as stats arrive.
				if (visible.isNotEmpty()) {
					loadingElem.removeAll()
					loadingElem.span("Loading project details", classes = setOf("loading-label"))
					awaitProjectStats(visible)
				}

				updateSearchResults()
				runningJobsPanel.repaintTransfers()
				block()
			} finally {
				projectsElem.remove(loadingElem)
			}
		}
	}

	/** Fetch missing project stats in parallel. Safe to call repeatedly. */
	private suspend fun awaitProjectStats(projects: List<ProjectData>) {
		coroutineScope {
			projects.map { project ->
				async {
					if (project.projectId in projectStats) return@async
					try {
						projectStats[project.projectId] =
							Services.projects.getProjectStats(project.owner.id, project.projectId)
					} catch (t: Throwable) {
						t.reportError()
					}
				}
			}.awaitAll()
		}
	}

	/** Compact relative time: just now, 5 minutes ago, 2 hours ago, 3 days ago, then a short date. */
	private fun formatRelativeTime(timestampMs: Long): String {
		val diffMs = Date().getTime() - timestampMs
		if (diffMs < 0) return "just now"
		val seconds = (diffMs / 1000.0).toLong()
		return when {
			seconds < 45 -> "just now"
			seconds < 3600 -> {
				val minutes = (seconds / 60).coerceAtLeast(1)
				if (minutes == 1L) "1 minute ago" else "$minutes minutes ago"
			}
			seconds < 86400 -> {
				val hours = seconds / 3600
				if (hours == 1L) "1 hour ago" else "$hours hours ago"
			}
			seconds < 86400L * 14 -> {
				val days = seconds / 86400
				if (days == 1L) "1 day ago" else "$days days ago"
			}
			else -> formatAbsoluteDate(timestampMs)
		}
	}

	private fun formatAbsoluteDate(timestampMs: Long): String =
		Date(timestampMs).toLocaleDateString(options = jsObject {
			month = "short"
			day = "numeric"
			year = "numeric"
		})

	private fun formatCreated(createdMs: Long): String =
		"Created ${formatRelativeTime(createdMs)}"

	private fun formatBlockCount(count: Int): String =
		if (count == 1) "1 block" else "$count blocks"

	private fun formatLastRun(lastRunTimestampMs: Long?): String =
		lastRunTimestampMs?.let { "Last run ${formatRelativeTime(it)}" } ?: "Last run Never"

	private fun projectActionItems(project: ProjectData): List<RowActionsMenu.Item> =
		buildList {
			add(RowActionsMenu.Item("Open", "far fa-eye") {
				cancelPendingSizeRequest()
				routing.go(ProjectView.path(project))
			})
			addAll(ProjectActions.menuItems(
				project,
				includeStar = false,
				onRenamed = { updated -> replaceProject(updated) },
				onSlurmLoginChanged = { updated -> replaceProject(updated) },
				onDeleted = { afterProjectDeleted(project) },
				onDeleteFailed = { restoreDeletedProject(project) },
				onTransferStarted = { runningJobsPanel.showTransfer(it) },
			))
		}

	private fun replaceProject(updated: ProjectData) {
		val idx = projects.indexOfFirst {
			it.owner.id == updated.owner.id && it.projectId == updated.projectId
		}
		if (idx >= 0) {
			projects[idx] = updated
		}
		if (selectedProject?.owner?.id == updated.owner.id && selectedProject?.projectId == updated.projectId) {
			selectedProject = updated
		}
		updateSearchResults()
	}

	private fun afterProjectDeleted(project: ProjectData) {
		projects.removeAll {
			it.owner.id == project.owner.id && it.projectId == project.projectId
		}
		projectStats.remove(project.projectId)
		projectSizes.remove(project.projectId)
		if (selectedProject?.owner?.id == project.owner.id && selectedProject?.projectId == project.projectId) {
			selectNothing()
		}
		updateSearchResults()
	}

	private fun restoreDeletedProject(project: ProjectData) {
		val exists = projects.any {
			it.owner.id == project.owner.id && it.projectId == project.projectId
		}
		if (!exists) {
			projects.add(project)
		}
		updateSearchResults()
	}

	private fun addStarButton(container: Container, project: ProjectData) {
		val starred = isStarred(project)
		val starClasses = mutableSetOf("project-star")
		if (starred) {
			starClasses.add("starred")
		}
		val starButton = container.span(classes = starClasses) {
			title = if (starred) "Unstar project" else "Star project"
			iconStyled(if (starred) "fas fa-star" else "far fa-star")
		}
		starButton.onClick { event ->
			event.stopPropagation()
			val nowStarred = !isStarred(project)
			setStarred(project, nowStarred)
			if (starredOnlyToggle.value && !nowStarred) {
				updateRunningFilters()
			} else if (nowStarred) {
				starButton.addCssClass("starred")
				starButton.title = "Unstar project"
				starButton.removeAll()
				starButton.iconStyled("fas fa-star")
			} else {
				starButton.removeCssClass("starred")
				starButton.title = "Star project"
				starButton.removeAll()
				starButton.iconStyled("far fa-star")
			}
		}
	}

	private fun addActionsMenuButton(container: Container, project: ProjectData) {
		val menuButton = container.button("", icon = "fas fa-ellipsis-v", classes = setOf("row-actions-trigger", "project-actions-trigger"))
		menuButton.title = "Actions"
		menuButton.onClick { e ->
			e.stopPropagation()
			(menuButton.getElement() as? HTMLElement)?.let { anchor ->
				RowActionsMenu.toggle(anchor, projectActionItems(project))
			}
		}
	}

	private fun isSelected(project: ProjectData): Boolean =
		selectedProject?.owner?.id == project.owner.id && selectedProject?.projectId == project.projectId

	private fun bindProjectSelection(widget: Widget, project: ProjectData) {
		widget.setAttribute("title", "Click to select \u00b7 Click again to clear \u00b7 Double-click to open")
		widget.onClick { event ->
			event.stopPropagation()
			if (isSelected(project)) {
				selectNothing()
			} else {
				select(project)
			}
		}
		widget.onEvent {
			dblclick = { event ->
				event.stopPropagation()
				cancelPendingSizeRequest()
				routing.go(ProjectView.path(project))
			}
		}
	}

	private fun showProjects(projects: List<ProjectData>) {

		val previouslySelectedId = selectedProject?.projectId

		projectsElem.removeAll()
		projectElems.clear()
		updateViewModeButtons()

		if (projects.isEmpty()) {

			val emptyMessage = when {
				searchBox.value != null -> "No projects here. Try a different search query."
				starredOnlyToggle.value -> "No starred projects."
				else -> "No projects here. Try creating a new one."
			}
			projectsElem.div(emptyMessage, classes = setOf("empty"))
			if (previouslySelectedId != null) {
				selectNothing()
			}
			return
		}

		when (viewMode) {
			ViewMode.Grid -> showProjectsGrid(projects)
			ViewMode.List -> showProjectsList(projects)
		}

		val stillVisible = previouslySelectedId?.let { id -> projects.find { it.projectId == id } }
		if (stillVisible != null) {
			select(stillVisible)
		} else if (previouslySelectedId != null) {
			selectNothing()
		}
	}

	private fun showProjectsGrid(projects: List<ProjectData>) {

		for (project in projects) {
			val stats = projectStats[project.projectId]
			projectElems[project] = projectsElem.div(classes = setOf("project", "dock-window")) {

				div(classes = setOf("project-title")) {

					div(project.numberedName, classes = setOf("project-name"))

					if (!project.isOwner()) {
						chip(classes = setOf("project-owner")) {
							iconStyled("fas fa-user", classes = setOf("icon"))
							span(project.owner.name)
						}
					}

					addStarButton(this, project)
					addActionsMenuButton(this, project)
				}

				div(classes = setOf("representative-images")) {
					val imageSize = ImageSize.Small
					if (project.images.isNotEmpty()) {
						for (url in project.images) {
							div(classes = setOf("representative-image-container")) {
								image(url)
									.ifNonExistentUsePlaceholder(imageSize)
							}
						}
					} else {
						image("/img/placeholder/${imageSize.id}")
					}
				}

				div(classes = setOf("project-meta")) {
					div(classes = setOf("project-meta-row")) {
						span(formatCreated(project.created), classes = setOf("project-meta-item", "project-stat-created"))
						span(
							stats?.let { formatBlockCount(it.blockCount) } ?: "…",
							classes = setOf("project-meta-item", "project-stat-blocks")
						)
					}
					div(classes = setOf("project-meta-row", "project-meta-lastrun-row")) {
						span(
							stats?.let { formatLastRun(it.lastRunTimestampMs) } ?: "…",
							classes = setOf("project-meta-item", "project-stat-lastrun")
						)
					}
				}

			}.also { bindProjectSelection(it, project) }
		}
	}

	private fun showProjectsList(projects: List<ProjectData>) {

		val table = projectsElem.div(classes = setOf("projects-list"))
		val currentSort = SortOrder[sortSelect.value] ?: SortOrder.Number

		table.div(classes = setOf("projects-list-header")) {
			addSortableHeader("Number", SortOrder.Number, "col-number", currentSort)
			addSortableHeader("Name", SortOrder.Alphabetical, "col-name", currentSort)
			addSortableHeader("Owner", SortOrder.Owner, "col-owner", currentSort)
			addSortableHeader("Created", SortOrder.Chronologically, "col-created", currentSort)
			addSortableHeader("Blocks", SortOrder.Blocks, "col-blocks", currentSort)
			addSortableHeader("Last run", SortOrder.LastRun, "col-lastrun", currentSort)
			span("", classes = setOf("col-actions"))
		}

		for (project in projects) {
			val stats = projectStats[project.projectId]
			projectElems[project] = table.div(classes = setOf("projects-list-row", "project")) {

				div(classes = setOf("col-number")) {
					div(classes = setOf("list-thumb")) {
						val imageSize = ImageSize.Small
						val url = project.images.firstOrNull()
						if (url != null) {
							image(url).ifNonExistentUsePlaceholder(imageSize)
						} else {
							image("/img/placeholder/${imageSize.id}")
						}
					}
					span(project.projectNumber?.let { "P$it" } ?: "—", classes = setOf("list-number"))
				}
				div(classes = setOf("col-name")) {
					div(project.projectName, classes = setOf("project-name"))
				}

				span(
					if (project.isOwner()) "You" else (project.owner.name ?: project.owner.id),
					classes = setOf("col-owner")
				)
				span(formatRelativeTime(project.created), classes = setOf("col-created", "project-stat-created"))
				span(
					stats?.blockCount?.toString() ?: "…",
					classes = setOf("col-blocks", "project-stat-blocks")
				)
				span(
					stats?.lastRunTimestampMs?.let { formatRelativeTime(it) } ?: (if (stats != null) "Never" else "…"),
					classes = setOf("col-lastrun", "project-stat-lastrun")
				)

				div(classes = setOf("col-actions")) {
					addStarButton(this, project)
					addActionsMenuButton(this, project)
				}
			}.also { bindProjectSelection(it, project) }
		}

		ResizableListColumns.applyToList(
			listRoot = table,
			columns = dashboardListColumns,
			loadWidths = { ResizableListColumns.parseStored(Storage.dashboardListColumnWidths) },
			saveWidths = { Storage.dashboardListColumnWidths = ResizableListColumns.formatStored(it) },
		)
	}

	private fun Container.addSortableHeader(
		label: String,
		order: SortOrder,
		cssClass: String,
		currentSort: SortOrder,
	) {
		val active = currentSort == order
		val classes = mutableSetOf("sortable-col", cssClass)
		if (active) {
			classes.add("sorted")
			classes.add(if (sortAscending) "asc" else "desc")
		}
		span(classes = classes) {
			title = if (active) {
				"Sort by $label (${if (sortAscending) "ascending" else "descending"}). Click to reverse."
			} else {
				"Sort by $label"
			}
			span(label, classes = setOf("sortable-col-label"))
			span(classes = setOf("sortable-col-icon")) {
				iconStyled(
					when {
						active && sortAscending -> "fas fa-sort-up"
						active -> "fas fa-sort-down"
						else -> "fas fa-sort"
					}
				)
			}
		}.onClick { event ->
			event.stopPropagation()
			if (currentSort == order) {
				sortAscending = !sortAscending
			} else {
				sortSelect.value = order.id
				Storage.projectSortOrder = order
				sortAscending = order.defaultAscending
			}
			updateSearchResults()
		}
	}

	private fun filterProjects(
		projects: List<ProjectData>,
		sharingValue: String?,
		searchQuery: String?,
		starredOnly: Boolean = starredOnlyToggle.value,
	): List<ProjectData> {

		var filtered = projects

		val filterValue = sharingValue ?: SharingOption.All.id
		Session.get()?.let { session ->
			filtered = when (val option = SharingOption[filterValue]) {
				null -> filtered.filter { it.owner.id == filterValue }
				else -> filtered.filter { option.filter(session, it) }
			}
		}

		if (starredOnly) {
			val starredKeys = Storage.starredProjectKeys
			filtered = filtered.filter { projectKey(it) in starredKeys }
		}

		val query = searchQuery?.lowercase()
		if (query != null) {
			filtered = filtered.filter { query in it.numberedName.lowercase() }
		}

		return filtered
	}

	private fun updateSearchResults() {

		var projects = filterProjects(projects, sharingSelect.value, searchBox.value)
		val sortOrder = SortOrder[sortSelect.value] ?: SortOrder.Number
		val comparator = when (sortOrder) {
			SortOrder.Number -> compareBy<ProjectData> { it.projectNumber ?: Int.MAX_VALUE }
				.thenBy { it.projectName.lowercase() }
			SortOrder.Alphabetical -> compareBy { it.projectName.lowercase() }
			SortOrder.Owner -> compareBy {
				(if (it.isOwner()) "You" else (it.owner.name ?: it.owner.id)).lowercase()
			}
			SortOrder.Chronologically -> compareBy { it.created }
			SortOrder.Blocks -> compareBy { projectStats[it.projectId]?.blockCount ?: -1 }
			SortOrder.LastRun -> compareBy { projectStats[it.projectId]?.lastRunTimestampMs ?: Long.MIN_VALUE }
		}
		projects = if (sortAscending) {
			projects.sortedWith(comparator)
		} else {
			projects.sortedWith(comparator.reversed())
		}

		val noun = if (this.projects.size == 1) {
			"project"
		} else {
			"projects"
		}
		searchResultsElem.content = "Showing ${projects.size} of ${this.projects.size} $noun"
		showProjects(projects)
	}

	private fun updateRunningFilters() {
		updateSearchResults()
		updateRunningJobsPanel()
	}

	private fun onTransfer(transfer: ProjectTransferData) {
		runningJobsPanel.showTransfer(transfer)
		if (transfer.kind != ProjectTransferKind.Import) return
		val finished = transfer.status == ProjectTransferStatus.Finished
		val known = projects.any { it.projectId == transfer.projectId && it.owner.id == transfer.userId }
		// Progress ticks leave the card alone. The first sighting fills Blocks and
		// Last run, and the finished event replaces them with the imported project.
		if (!finished && known && transfer.projectId in projectStats) return
		refreshImportCard(transfer.userId, transfer.projectId, replaceProject = finished)
	}

	private fun refreshImportCard(userId: String, projectId: String, replaceProject: Boolean) {
		val key = "$userId/$projectId"
		val generation = (importCardRefresh[key] ?: 0) + 1
		importCardRefresh[key] = generation
		AppScope.launch {
			try {
				val project = Services.projects.get(userId, projectId)
				val stats = Services.projects.getProjectStats(project.owner.id, project.projectId)
				if (importCardRefresh[key] != generation) return@launch
				val idx = projects.indexOfFirst {
					it.projectId == project.projectId && it.owner.id == project.owner.id
				}
				if (idx >= 0) {
					if (replaceProject) projects[idx] = project
				} else {
					projects.add(project)
				}
				projectStats[project.projectId] = stats
				updateSearchResults()
				runningJobsPanel.repaintTransfers()
			} catch (_: Throwable) {
				// the card updates on the next refresh
			}
		}
	}

	private fun updateRunningJobsPanel() {
		runningJobsPanel.show(
			filterProjects(allRunningProjects, sharingSelect.value, searchBox.value)
		)
	}

	private fun loadRunningJobs() {

		val session = Session.get() ?: return
		runningJobsPanel.onProjectsChanged = { projects ->
			allRunningProjects.clear()
			allRunningProjects.addAll(projects)
			updateRunningJobsPanel()
		}
		runningJobsPanel.projectLabel = { userId, projectId ->
			projects.find { it.owner.id == userId && it.projectId == projectId }?.let { project ->
				val number = project.projectNumber?.let { "P$it " }.orEmpty()
				"$number${project.projectName}"
			}
		}
		runningJobsPanel.onTransfer = { onTransfer(it) }
		runningJobsPanel.start(session.id)
	}

	private suspend fun getProjectSizes(project: ProjectData): ProjectSizes {

		projectSizes[project.projectId]
			?.let { return it }

		val sizes = try {
			Services.projects.countSizes(project.owner.id, project.projectId)
		} catch (t: Throwable) {
			t.reportError()
			ProjectSizes.empty()
		}

		projectSizes[project.projectId] = sizes

		return sizes
	}
}
