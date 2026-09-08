package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.components.forms.CreateFolderChooser
import edu.duke.bartesaghi.micromon.components.forms.setSubmitButton
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.*
import io.kvision.form.formPanel
import io.kvision.form.select.SelectInput
import io.kvision.form.text.Text
import io.kvision.form.text.TextInput
import io.kvision.html.*
import io.kvision.modal.Modal
import io.kvision.navbar.navLink
import io.kvision.toast.Toast
import kotlinext.js.jsObject
import org.w3c.dom.HTMLElement
import kotlin.js.Date
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope



fun Widget.onGoToSessions() {
	onGo(SessionsView.path())
}


class SessionsView : View {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.register("^${path()}$") {
				viewport.setView(SessionsView())
			}
		}

		fun path() = "/sessions"

		fun go() {
			routing.go(path())
		}
	}

	enum class SortOrder(
		override val id: String,
		val label: String
	) : Identified {

		Number("number", "By Number"),
		Alphabetical("alphabetical", "By Name"),
		Type("type", "By Type"),
		Group("group", "By Group"),
		Status("status", "By Status"),
		Count("count", "By Count"),
		Frames("frames", "By Frames/Tilts"),
		Chronologically("chronologically", "By Created");

		companion object {

			operator fun get(id: String?): SortOrder? =
				values().find { it.id == id }
		}

		val defaultAscending: Boolean
			get() = when (this) {
				Number, Alphabetical, Type, Group, Status -> true
				Count, Frames, Chronologically -> false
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
	override val elem = Div(classes = setOf("dock-stage", "sessions"))

	private lateinit var viewport: Viewport

	private val toolbarFiltersElem = Div(classes = setOf("selection"))
	private val toolbarButtonsElem = Div(classes = setOf("selection-buttons"))
	private val sessionSizeElem = Div(classes = setOf("project-size-readout", "session-size-readout"))
	private val sessionsElem = Div(classes = setOf("sessions-items"))
	private val searchResultsElem = Span(classes = setOf("search-results"))
	private val sessionsListColumns = listOf(
		ResizableListColumns.Column(defaultPx = 120, minPx = 80),
		ResizableListColumns.Column(defaultPx = 200, minPx = 120),
		ResizableListColumns.Column(defaultPx = 120, minPx = 70),
		ResizableListColumns.Column(defaultPx = 120, minPx = 70),
		ResizableListColumns.Column(defaultPx = 100, minPx = 70),
		ResizableListColumns.Column(defaultPx = 70, minPx = 50, maxPx = 140),
		ResizableListColumns.Column(defaultPx = 90, minPx = 60, maxPx = 160),
		ResizableListColumns.Column(defaultPx = 120, minPx = 70),
		ResizableListColumns.Column(defaultPx = 48, minPx = 40, maxPx = 80, resizable = false),
	)
	private val searchBox = TextInput(classes = setOf("search-box")).apply {
		placeholder = "Search sessions…"
	}

	private val spaTypeToggle = TogglePill(
		value = true,
		label = "Single-particle",
		title = "Show single-particle sessions",
		classes = setOf("toggle-pill", "session-type-total", "type-spa")
	)

	private val tomoTypeToggle = TogglePill(
		value = true,
		label = "Tomography",
		title = "Show tomography sessions",
		classes = setOf("toggle-pill", "session-type-total", "type-tomo")
	)

	private val groupSelect = SelectInput(
		options = listOf("" to "All groups"),
		value = "",
		classes = setOf("session-group-filter")
	)

	private val starredOnlyToggle = LabeledToggle(
		value = Storage.showStarredSessionsOnly == true,
		title = "Show only starred sessions",
		classes = setOf("labeled-toggle", "starred-only-toggle"),
		starLabel = true
	)

	private val sortSelect = SelectInput(
		SortOrder.values().map { it.id to it.label },
		classes = setOf("sort-order")
	).apply {
		value = (Storage.sessionSortOrder ?: SortOrder.Chronologically).id
	}

	private var viewMode: ViewMode = Storage.sessionViewMode ?: ViewMode.Grid
	private var sortAscending: Boolean =
		(Storage.sessionSortOrder ?: SortOrder.Chronologically).defaultAscending

	private val gridViewButton = Button("", icon = "fas fa-th", classes = setOf("view-mode-btn")).apply {
		title = "Grid view"
	}
	private val listViewButton = Button("", icon = "fas fa-list", classes = setOf("view-mode-btn")).apply {
		title = "List view"
	}

	private lateinit var runningSessionsPanel: RunningSessionsPanel

	private val sessions = ArrayList<SessionData>()
	private val sessionElems = HashMap<SessionData, Widget>()
	private val deletingSessionIds = HashSet<String>()
	private val sessionSizes = HashMap<String, SessionSizes?>()
	private var runningSessionIds = emptySet<String>()
	private var allRunningSessions: List<SessionData> = emptyList()
	private var selectedSession: SessionData? = null
	private var sizeRequestId = 0
	private var canStartSessions = false

	private var SessionData.isDeleting
		get() = sessionId in deletingSessionIds
		set(value) {
			if (value) {
				deletingSessionIds.add(sessionId)
			} else {
				deletingSessionIds.remove(sessionId)
			}
		}

	private fun SessionData.isRunning(): Boolean =
		sessionId in runningSessionIds

	private fun SessionData.typeLabel(): String =
		when (this) {
			is SingleParticleSessionData -> "Single-particle"
			is TomographySessionData -> "Tomography"
		}

	private fun SessionData.typeId(): String =
		when (this) {
			is SingleParticleSessionData -> "spa"
			is TomographySessionData -> "tomo"
		}

	private fun SessionData.groupName(): String =
		newestDisplay?.groupName ?: "(no group)"

	private fun SessionData.countValue(): Long =
		when (this) {
			is SingleParticleSessionData -> numMicrographs
			is TomographySessionData -> numTiltSeries
		}

	private fun SessionData.countLabel(): String =
		when (this) {
			is SingleParticleSessionData -> {
				val n = numMicrographs.formatWithDigitGroupsSeparator()
				if (numMicrographs == 1L) "$n micrograph" else "$n micrographs"
			}
			is TomographySessionData -> {
				val n = numTiltSeries.formatWithDigitGroupsSeparator()
				if (numTiltSeries == 1L) "$n tilt series" else "$n tilt series"
			}
		}

	private fun SessionData.framesOrTilts(): Long =
		when (this) {
			is SingleParticleSessionData -> numFrames
			is TomographySessionData -> numTilts
		}

	private fun SessionData.framesLabel(): String =
		when (this) {
			is SingleParticleSessionData -> {
				val n = numFrames.formatWithDigitGroupsSeparator()
				if (numFrames == 1L) "$n frame" else "$n frames"
			}
			is TomographySessionData -> {
				val n = numTilts.formatWithDigitGroupsSeparator()
				if (numTilts == 1L) "$n tilt" else "$n tilts"
			}
		}

	private fun SessionData.typeIcon(): String =
		when (this) {
			is SingleParticleSessionData -> "fas fa-circle-notch"
			is TomographySessionData -> "fas fa-layer-group"
		}

	private fun SessionData.canRead(): Boolean =
		SessionPermission.Read in permissions || SessionPermission.Write in permissions

	private fun SessionData.canWrite(): Boolean =
		SessionPermission.Write in permissions

	override fun init(viewport: Viewport) {
		this.viewport = viewport

		viewport.navbarElem.apply {
			navex {
				navLink("Sessions", icon = "fas fa-server")
					.onGoToSessions()
			}
		}

		sessionsElem.onClick {
			if (selectedSession != null) {
				selectNothing()
			}
		}

		val mainRow = Div(classes = setOf("panel-host-row"))
		val mainLeft = Div(classes = setOf("panel-host-left"))
		mainLeft.div(classes = setOf("dock-window", "sessions-toolbar")) {
			add(toolbarFiltersElem)
			add(toolbarButtonsElem)
		}
		mainLeft.add(sessionsElem)
		mainRow.add(mainLeft)

		val panelRight = Div(classes = setOf("panel-project-right"))
		runningSessionsPanel = RunningSessionsPanel(viewport)
		panelRight.add(runningSessionsPanel)
		mainRow.add(panelRight)
		elem.add(mainRow)
		makeJobsPanelResizable(panelRight)

		buildPersistentToolbar()

		searchBox.onEvent {
			keyup = { updateResults() }
		}
		spaTypeToggle.onChange = { updateRunningFilters() }
		tomoTypeToggle.onChange = { updateRunningFilters() }
		groupSelect.onEvent {
			change = { updateRunningFilters() }
		}
		starredOnlyToggle.onChange = { starredOnly ->
			Storage.showStarredSessionsOnly = starredOnly
			updateRunningFilters()
		}
		sortSelect.onEvent {
			change = {
				val order = SortOrder[sortSelect.value] ?: SortOrder.Chronologically
				Storage.sessionSortOrder = order
				sortAscending = order.defaultAscending
				updateResults()
			}
		}
		gridViewButton.onClick { setViewMode(ViewMode.Grid) }
		listViewButton.onClick { setViewMode(ViewMode.List) }

		// Resolve start permission ASAP so the buttons appear while sessions load
		loadCanStartSessions()
		loadSessions()
	}

	override fun close() {
		RowActionsMenu.closeOpen()
		if (::runningSessionsPanel.isInitialized) {
			runningSessionsPanel.close()
		}
	}

	private fun buildPersistentToolbar() {
		toolbarFiltersElem.removeAll()
		toolbarButtonsElem.removeAll()

		toolbarFiltersElem.div(classes = setOf("dashboard-filters")) {
			div(classes = setOf("search-box-container")) {
				add(searchBox)
				iconStyled("fas fa-search", classes = setOf("search-box-icon"))
			}
			div(classes = setOf("search-second-container")) {
				add(groupSelect)
				add(sortSelect)
				div(classes = setOf("session-type-totals")) {
					add(spaTypeToggle)
					add(tomoTypeToggle)
				}
				add(starredOnlyToggle)
				add(searchResultsElem)
				div(classes = setOf("view-mode-toggle")) {
					add(listViewButton)
					add(gridViewButton)
				}
			}
		}

		updateStartButtons()
		updateViewModeButtons()
	}

	private fun updateStartButtons() {
		toolbarButtonsElem.removeAll()

		toolbarButtonsElem.div(classes = setOf("session-start-actions")) {
			if (canStartSessions) {
				button("Start Single-Particle", icon = "fas fa-plus").onClick {
					SingleParticleSessionView.go(viewport)
				}
				button("Start Tomography", icon = "fas fa-plus").onClick {
					TomographySessionView.go(viewport)
				}
			}
			button("Go to Projects", icon = "fas fa-folder-open").onClick {
				DashboardView.go()
			}
		}

		val spaCount = sessions.count { it is SingleParticleSessionData }.toLong()
		val tomoCount = sessions.count { it is TomographySessionData }.toLong()
		spaTypeToggle.content = "Single-particle · ${spaCount.formatWithDigitGroupsSeparator()}"
		tomoTypeToggle.content = "Tomography · ${tomoCount.formatWithDigitGroupsSeparator()}"

		toolbarButtonsElem.div(classes = setOf("session-size-slot")) {
			add(sessionSizeElem)
		}
		sessionSizeElem.visible = selectedSession != null
	}

	private fun setViewMode(mode: ViewMode) {
		if (viewMode == mode) return
		viewMode = mode
		Storage.sessionViewMode = mode
		updateViewModeButtons()
		updateResults()
		selectedSession?.let { select(it) }
	}

	private fun updateViewModeButtons() {
		gridViewButton.removeCssClass("active")
		listViewButton.removeCssClass("active")
		when (viewMode) {
			ViewMode.Grid -> {
				gridViewButton.addCssClass("active")
				sessionsElem.removeCssClass("list-mode")
				sessionsElem.addCssClass("grid-mode")
			}
			ViewMode.List -> {
				listViewButton.addCssClass("active")
				sessionsElem.removeCssClass("grid-mode")
				sessionsElem.addCssClass("list-mode")
			}
		}
	}

	private fun selectNothing() {
		selectedSession = null
		sizeRequestId += 1
		for (elem in sessionElems.values) {
			elem.removeCssClass("selected")
		}
		sessionSizeElem.removeAll()
		sessionSizeElem.visible = false
	}

	private fun select(session: SessionData) {
		selectedSession = session
		val requestId = ++sizeRequestId
		for (elem in sessionElems.values) {
			elem.removeCssClass("selected")
		}
		sessionElems[session]?.addCssClass("selected")

		sessionSizeElem.visible = true
		sessionSizeElem.removeAll()
		sessionSizeElem.div(classes = setOf("project-size-label")) {
			content = "Session Size"
		}
		val valueElem = sessionSizeElem.div(classes = setOf("project-size-value"))
		valueElem.span("Calculating…", classes = setOf("project-size-sizer"))
		valueElem.span("Calculating…", classes = setOf("project-size-calculating"))

		AppScope.launch {
			val sizes = getSessionSizes(session)
			if (requestId != sizeRequestId || selectedSession?.sessionId != session.sessionId) {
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

	private suspend fun getSessionSizes(session: SessionData): SessionSizes {
		sessionSizes[session.sessionId]?.let { return it }
		val sizes = try {
			Services.sessions.countSizes(session.sessionId)
		} catch (t: Throwable) {
			t.reportError()
			SessionSizes.empty()
		}
		sessionSizes[session.sessionId] = sizes
		return sizes
	}

	private fun loadCanStartSessions() {
		AppScope.launch {
			canStartSessions = try {
				Services.sessions.canStart()
			} catch (t: Throwable) {
				t.reportError()
				false
			}
			updateStartButtons()
		}
	}

	private fun loadSessions() {
		sessionsElem.removeAll()
		AppScope.launch {
			val loadingElem = sessionsElem.loading("Fetching sessions ...")
			try {
				coroutineScope {
					val groupsDeferred = async { Services.sessions.groups() }
					val spaDeferred = async { Services.singleParticleSessions.list() }
					val tomoDeferred = async { Services.tomographySessions.list() }
					val runningDeferred = async { Services.sessions.running() }

					delayAtLeast(200) {
						groupSelect.options = groupsDeferred.await()
							.map { it.idOrThrow to it.name }
							.let { listOf("" to "All groups") + it }
						sessions.clear()
						sessions.addAll(
							(spaDeferred.await() + tomoDeferred.await())
								.sortedByDescending { it.created }
						)
					}

					sessionsElem.remove(loadingElem)
					updateStartButtons()
					updateRunningFilters()
					selectNothing()

					val runningSessions = try {
						runningDeferred.await()
					} catch (t: Throwable) {
						Toast.error("failed to load running sessions: $t")
						null
					}
					applyRunningSessions(runningSessions)
				}
			} catch (t: Throwable) {
				sessionsElem.remove(loadingElem)
				sessionsElem.errorMessage(t)
			}
		}
	}

	private fun applyRunningSessions(runningSessions: RunningSessions?) {
		runningSessionIds = runningSessions?.let { running ->
			buildSet {
				running.singleParticle.forEach { add(it.sessionId) }
				running.tomography.forEach { add(it.sessionId) }
			}
		} ?: emptySet()

		allRunningSessions = if (runningSessionIds.isEmpty()) {
			emptyList()
		} else {
			val listed = sessions.filter { it.sessionId in runningSessionIds }
			val listedIds = listed.map { it.sessionId }.toSet()
			val extras = runningSessions?.let { running ->
				(running.singleParticle + running.tomography).filter { it.sessionId !in listedIds }
			} ?: emptyList()
			listed + extras
		}

		updateRunningFilters()
	}

	private fun matchesTypeAndGroup(session: SessionData): Boolean {
		val showSpa = spaTypeToggle.value
		val showTomo = tomoTypeToggle.value
		val matchesType = when {
			// neither selected → show nothing
			!showSpa && !showTomo -> false
			showSpa && showTomo -> true
			showSpa -> session is SingleParticleSessionData
			else -> session is TomographySessionData
		}
		val matchesGroup = groupSelect.value.isNullOrBlank() || groupSelect.value == session.newestArgs?.groupId
		return matchesType && matchesGroup
	}

	private fun matchesSessionFilters(session: SessionData, searchQuery: String?): Boolean {
		val matchesStarred = !starredOnlyToggle.value || isStarred(session)
		val query = searchQuery?.lowercase()
		val matchesSearch = query == null || query in session.numberedName.lowercase()
			|| query in session.groupName().lowercase()
			|| query in session.typeLabel().lowercase()
		return matchesTypeAndGroup(session) && matchesStarred && matchesSearch
	}

	private fun filterSessions(): List<SessionData> =
		sessions.filter { matchesSessionFilters(it, searchBox.value) }

	private fun updateRunningFilters() {
		updateResults()
		updateRunningSessionsPanel()
	}

	private fun updateRunningSessionsPanel() {
		val filtered = allRunningSessions.filter { matchesTypeAndGroup(it) }
		runningSessionsPanel.load(filtered)
	}

	private fun updateResults() {
		var filtered = filterSessions()
		val sortOrder = SortOrder[sortSelect.value] ?: SortOrder.Chronologically
		val comparator = when (sortOrder) {
			SortOrder.Number -> compareBy<SessionData> { it.sessionNumber ?: Int.MAX_VALUE }
			SortOrder.Alphabetical -> compareBy<SessionData> { it.numberedName.lowercase() }
			SortOrder.Type -> compareBy { it.typeLabel() }
			SortOrder.Group -> compareBy { it.groupName().lowercase() }
			SortOrder.Status -> compareBy { if (it.isRunning()) 0 else 1 }
			SortOrder.Count -> compareBy { it.countValue() }
			SortOrder.Frames -> compareBy { it.framesOrTilts() }
			SortOrder.Chronologically -> compareBy { it.created }
		}
		filtered = if (sortAscending) {
			filtered.sortedWith(comparator)
		} else {
			filtered.sortedWith(comparator.reversed())
		}

		val noun = if (sessions.size == 1) "session" else "sessions"
		searchResultsElem.content = "Showing ${filtered.size} of ${sessions.size} $noun"
		showSessions(filtered)
	}

	private fun showSessions(sessions: List<SessionData>) {
		val previouslySelectedId = selectedSession?.sessionId
		sessionsElem.removeAll()
		sessionElems.clear()
		updateViewModeButtons()

		if (sessions.isEmpty()) {
			val emptyMessage = when {
				searchBox.value != null -> "No sessions here. Try a different search query."
				starredOnlyToggle.value -> "No starred sessions."
				else -> "No sessions to show."
			}
			sessionsElem.div(emptyMessage, classes = setOf("empty"))
			if (previouslySelectedId != null) {
				selectNothing()
			}
			return
		}

		when (viewMode) {
			ViewMode.Grid -> showSessionsGrid(sessions)
			ViewMode.List -> showSessionsList(sessions)
		}

		val stillVisible = previouslySelectedId?.let { id -> sessions.find { it.sessionId == id } }
		if (stillVisible != null) {
			select(stillVisible)
		} else if (previouslySelectedId != null) {
			selectNothing()
		}
	}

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
			else -> Date(timestampMs).toLocaleDateString(options = jsObject {
				month = "short"
				day = "numeric"
				year = "numeric"
			})
		}
	}

	private fun formatCreated(createdMs: Long): String =
		"Created ${formatRelativeTime(createdMs)}"

	/** One micrograph/tilt image plus its CTF twin (at most two thumbs). */
	private fun sessionCardThumbnailUrls(session: SessionData): List<String> {
		val images = session.images
		if (images.isEmpty()) return emptyList()
		val primary = images.firstOrNull { "/image/" in it } ?: images.first()
		val ctf = images.firstOrNull { "/ctffind/" in it }
			?: Regex("""^(/kv/sessions/[^/]+/data/[^/]+/)image(/[^/]+)$""", RegexOption.IGNORE_CASE)
				.matchEntire(primary)
				?.let { "${it.groupValues[1]}ctffind${it.groupValues[2]}" }
		return listOfNotNull(primary, ctf).distinct()
	}

	private fun sessionActionItems(session: SessionData): List<RowActionsMenu.Item> =
		buildList {
			if (session.isDeleting) return@buildList
			if (session.canRead()) {
				add(RowActionsMenu.Item("Open", "far fa-eye") {
					openSession(session)
				})
			}
			if (session.canWrite()) {
				add(RowActionsMenu.Item("Copy settings", "far fa-clone") {
					copySession(session)
				})
			}
			if (session.canRead()) {
				add(RowActionsMenu.Item("Get location", "fas fa-location-arrow") {
					PathPopup.show("${session.numberedName} Filesystem Location", session.path)
				})
			}
			if (session.canWrite()) {
				add(RowActionsMenu.Item("Delete", "fas fa-trash-alt") {
					deleteSession(session)
				})
			}
		}

	private fun openSession(session: SessionData) {
		when (session) {
			is SingleParticleSessionData -> SingleParticleSessionView.go(viewport, session)
			is TomographySessionData -> TomographySessionView.go(viewport, session)
		}
	}

	private fun isStarred(session: SessionData): Boolean =
		session.sessionId in Storage.starredSessionKeys

	private fun setStarred(session: SessionData, starred: Boolean) {
		val keys = Storage.starredSessionKeys.toMutableSet()
		if (starred) {
			keys.add(session.sessionId)
		} else {
			keys.remove(session.sessionId)
		}
		Storage.starredSessionKeys = keys
	}

	private fun addStarButton(container: Container, session: SessionData) {
		val starred = isStarred(session)
		val starClasses = mutableSetOf("session-star")
		if (starred) {
			starClasses.add("starred")
		}
		val starButton = container.span(classes = starClasses) {
			title = if (starred) "Unstar session" else "Star session"
			iconStyled(if (starred) "fas fa-star" else "far fa-star")
		}
		starButton.onClick { event ->
			event.stopPropagation()
			val nowStarred = !isStarred(session)
			setStarred(session, nowStarred)
			if (starredOnlyToggle.value && !nowStarred) {
				// Session no longer matches the starred-only filter; re-filter to drop it.
				updateRunningFilters()
			} else if (nowStarred) {
				starButton.addCssClass("starred")
				starButton.title = "Unstar session"
				starButton.removeAll()
				starButton.iconStyled("fas fa-star")
			} else {
				starButton.removeCssClass("starred")
				starButton.title = "Star session"
				starButton.removeAll()
				starButton.iconStyled("far fa-star")
			}
		}
	}

	private fun addActionsMenuButton(container: Container, session: SessionData) {
		val menuButton = container.button("", icon = "fas fa-ellipsis-v", classes = setOf("row-actions-trigger", "session-actions-trigger"))
		menuButton.title = "Actions"
		menuButton.onClick { e ->
			e.stopPropagation()
			(menuButton.getElement() as? HTMLElement)?.let { anchor ->
				RowActionsMenu.toggle(anchor, sessionActionItems(session))
			}
		}
	}

	private fun bindSessionSelection(widget: Widget, session: SessionData) {
		widget.onClick { event ->
			select(session)
			event.stopPropagation()
		}
		widget.onEvent {
			dblclick = { event ->
				event.stopPropagation()
				if (session.canRead() && !session.isDeleting) {
					openSession(session)
				}
			}
		}
	}

	private fun showSessionsGrid(sessions: List<SessionData>) {
		for (session in sessions) {
			sessionElems[session] = sessionsElem.div(classes = setOf("session-card", "dock-window")) {

				setAttribute("title", "Click to select \u00b7 Double-click to open")

				div(classes = setOf("session-title", "type-${session.typeId()}")) {
					div(session.numberedName, classes = setOf("session-name"))
					chip(classes = setOf("session-type", "type-${session.typeId()}")) {
						span(session.typeLabel())
					}
					if (session.isRunning()) {
						chip(classes = setOf("session-running")) {
							span("Running")
						}
					}
					if (session.isDeleting) {
						span("Deleting…", classes = setOf("session-deleting"))
					} else {
						addStarButton(this, session)
						addActionsMenuButton(this, session)
					}
				}

				div(classes = setOf("representative-images")) {
					val imageSize = ImageSize.Small
					val thumbUrls = sessionCardThumbnailUrls(session)
					if (thumbUrls.isNotEmpty()) {
						for (url in thumbUrls) {
							div(classes = setOf("representative-image-container")) {
								image(url)
									.ifNonExistentUsePlaceholder(imageSize)
							}
						}
					} else {
						div(classes = setOf("session-body", "type-${session.typeId()}")) {
							iconStyled(session.typeIcon(), classes = setOf("session-type-icon"))
						}
					}
				}

				div(classes = setOf("session-meta")) {
					div(classes = setOf("session-meta-row")) {
						span(session.groupName(), classes = setOf("session-meta-item", "session-meta-left"))
						span(session.countLabel(), classes = setOf("session-meta-item", "session-meta-right"))
					}
					div(classes = setOf("session-meta-row", "session-meta-created-row")) {
						span(formatCreated(session.created), classes = setOf("session-meta-item", "session-meta-left"))
						span(session.framesLabel(), classes = setOf("session-meta-item", "session-meta-right"))
					}
				}

			}.also { bindSessionSelection(it, session) }
		}
	}

	private fun showSessionsList(sessions: List<SessionData>) {
		val table = sessionsElem.div(classes = setOf("sessions-list"))
		val currentSort = SortOrder[sortSelect.value] ?: SortOrder.Chronologically

		table.div(classes = setOf("sessions-list-header")) {
			addSortableHeader("Number", SortOrder.Number, "col-number", currentSort)
			addSortableHeader("Name", SortOrder.Alphabetical, "col-name", currentSort)
			addSortableHeader("Type", SortOrder.Type, "col-type", currentSort)
			addSortableHeader("Group", SortOrder.Group, "col-group", currentSort)
			addSortableHeader("Status", SortOrder.Status, "col-status", currentSort)
			addSortableHeader("Count", SortOrder.Count, "col-count", currentSort)
			addSortableHeader("Frames/Tilts", SortOrder.Frames, "col-frames", currentSort)
			addSortableHeader("Created", SortOrder.Chronologically, "col-created", currentSort)
			span("", classes = setOf("col-actions"))
		}

		for (session in sessions) {
			sessionElems[session] = table.div(classes = setOf("sessions-list-row", "session-card")) {

				div(classes = setOf("col-number")) {
					div(classes = setOf("list-thumb", "type-${session.typeId()}")) {
						val imageSize = ImageSize.Small
						val url = session.images.firstOrNull()
						if (url != null) {
							image(url).ifNonExistentUsePlaceholder(imageSize)
						} else {
							iconStyled(session.typeIcon())
						}
					}
					span(session.sessionNumber?.let { "S$it" } ?: "—", classes = setOf("list-number"))
				}
				div(classes = setOf("col-name")) {
					div(session.name, classes = setOf("session-name"))
				}
				span(session.typeLabel(), classes = setOf("col-type"))
				span(session.groupName(), classes = setOf("col-group"))
				span(
					if (session.isDeleting) "Deleting…" else if (session.isRunning()) "Running" else "Not running",
					classes = setOf("col-status")
				)
				span(session.countValue().formatWithDigitGroupsSeparator(), classes = setOf("col-count"))
				span(session.framesOrTilts().formatWithDigitGroupsSeparator(), classes = setOf("col-frames"))
				span(formatRelativeTime(session.created), classes = setOf("col-created"))
				div(classes = setOf("col-actions")) {
					if (!session.isDeleting) {
						addStarButton(this, session)
						addActionsMenuButton(this, session)
					}
				}

			}.also { bindSessionSelection(it, session) }
		}

		ResizableListColumns.applyToList(
			listRoot = table,
			columns = sessionsListColumns,
			loadWidths = { ResizableListColumns.parseStored(Storage.sessionsListColumnWidths) },
			saveWidths = { Storage.sessionsListColumnWidths = ResizableListColumns.formatStored(it) },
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
				Storage.sessionSortOrder = order
				sortAscending = order.defaultAscending
			}
			updateResults()
		}
	}

	private fun deleteSession(session: SessionData) {
		SessionActionsMenu.confirmDelete(session) {
			session.isDeleting = true
			updateResults()

			AppScope.launch {
				try {
					when (session) {
						is SingleParticleSessionData -> Services.singleParticleSessions.delete(session.sessionId)
						is TomographySessionData -> Services.tomographySessions.delete(session.sessionId)
					}
				} catch (t: Throwable) {
					session.isDeleting = false
					updateResults()
					Toast.error("Failed to delete session: ${t.message ?: t}")
					return@launch
				}

				sessions.removeAll { it.sessionId == session.sessionId }
				deletingSessionIds.remove(session.sessionId)
				setStarred(session, false)
				if (selectedSession?.sessionId == session.sessionId) {
					selectNothing()
				}
				updateStartButtons()
				updateResults()
			}
		}
	}

	private fun copySession(session: SessionData) {
		Modal(
			caption = "Copy session settings",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "session-copy-form")
		).apply modal@{

			val nameText = Text(
				label = "Name",
				value = "Copy of ${session.name}"
			)

			val folderChooser = CreateFolderChooser(
				value = Paths.pop(session.path)
					.let { (parent, name) ->
						Paths.join(listOf(parent ?: ".", "copy_of_$name"))
					}
			).control("Folder")

			val form = formPanel<CopySessionArgs>(classes = setOf("grid")) {
				add(CopySessionArgs::name, nameText, required = true)
				add(CopySessionArgs::path, folderChooser, required = true)
			}
			val errorsElem = div()
			val copyButton = Button("Copy").onClick copy@{

				if (!form.validate()) {
					return@copy
				}
				val args = form.getData()

				disabled = true

				AppScope.launch {

					val newSession = try {
						when (session) {
							is SingleParticleSessionData -> Services.singleParticleSessions.copy(session.sessionId, args)
							is TomographySessionData -> Services.tomographySessions.copy(session.sessionId, args)
						}
					} catch (t: Throwable) {
						errorsElem.removeAll()
						errorsElem.errorMessage(t)
						return@launch
					}

					this@modal.hide()

					when (newSession) {
						is SingleParticleSessionData -> SingleParticleSessionView.go(viewport, newSession)
						is TomographySessionData -> TomographySessionView.go(viewport, newSession)
					}
				}
			}
			addButton(copyButton)

			form.setSubmitButton(copyButton)

			show()
		}
	}
}
