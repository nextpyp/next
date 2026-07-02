package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.PathPopup
import edu.duke.bartesaghi.micromon.components.RunningSessionsPanel
import edu.duke.bartesaghi.micromon.components.TabulatorProxy
import edu.duke.bartesaghi.micromon.components.makeJobsPanelResizable
import edu.duke.bartesaghi.micromon.components.forms.CreateFolderChooser
import edu.duke.bartesaghi.micromon.components.forms.setSubmitButton
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Widget
import io.kvision.core.onEvent
import io.kvision.form.formPanel
import io.kvision.form.select.Select
import io.kvision.form.text.Text
import io.kvision.html.*
import io.kvision.modal.Confirm
import io.kvision.modal.Modal
import io.kvision.navbar.navLink
import io.kvision.tabulator.*
import io.kvision.toast.Toast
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

	override val routed = Companion
	override val elem = Div(classes = setOf("dock-stage", "sessions"))

	private val deletingSessionIds = HashSet<String>()

	private var SessionData.isDeleting
		get() = sessionId in deletingSessionIds
		set(value) {
			if (value) {
				deletingSessionIds.add(sessionId)
			} else {
				deletingSessionIds.remove(sessionId)
			}
		}

	override fun init(viewport: Viewport) {

		// update the navbar
		viewport.navbarElem.apply {
			navex {
				navLink("Dashboard", icon = "fas fa-tachometer-alt")
					.onGoToDashboard()
				navLink("Sessions", icon = "fas fa-server")
					.onGoToSessions()
			}
		}

		// layout the page as floating panels (matching the Dashboard/Projects style):
		//  - main content on the left: a top "selection" panel with start buttons first, then
		//    session counts (two lines), then filters; and a "table" panel with the tabulator
		//  - a running-sessions sidebar on the right (like the dashboard's running-jobs panel)
		val mainRow = elem.div(classes = setOf("panel-host-row"))
		val mainLeft = mainRow.div(classes = setOf("panel-host-left"))

		val selectionPanel = mainLeft.div(classes = setOf("selection", "dock-window"))
		val startButtonsElem = selectionPanel.div(classes = setOf("start-buttons"))
		val statsElem = selectionPanel.div(classes = setOf("stats"))
		val filtersElem = selectionPanel.div(classes = setOf("filters"))

		val tablePanel = mainLeft.div(classes = setOf("table-panel", "dock-window"))

		val runningSessionsPanel = RunningSessionsPanel(viewport)
		val panelRight = mainRow.div(classes = setOf("panel-project-right"))
		panelRight.add(runningSessionsPanel)
		// apply the resizable width only after the panel is mounted, so it matches
		// the project view's Jobs/Run panel (same stored width + default)
		makeJobsPanelResizable(panelRight)

		var sessions: List<SessionData> = ArrayList()
		val tabulator = TabulatorProxy<SessionData>()

		val typeSelect = Select(
			options = listOf(
				"" to "(All)",
				"spa" to "Single Particle",
				"tomo" to "Tomography"
			),
			value = "",
			label = "Type:"
		)

		val groupSelect = Select(
			label = "Group:"
			// NOTE: will load options later
		)

		val runningSelect = Select(
			options = listOf(
				"" to "(All)",
				"running" to "Running",
				"not-running" to "Not running"
			),
			value = "",
			label = "Status:"
		)

		var runningSessionIds = emptySet<String>()
		var allRunningSessions: List<SessionData> = emptyList()

		fun SessionData.isRunning(): Boolean =
			sessionId in runningSessionIds

		fun matchesTypeAndGroup(session: SessionData): Boolean {
			val matchesType = typeSelect.value == null || typeSelect.value == "" || when (session) {
				is SingleParticleSessionData -> typeSelect.value == "spa"
				is TomographySessionData -> typeSelect.value == "tomo"
			}
			val matchesGroup = groupSelect.value == null || groupSelect.value == "" || groupSelect.value == session.newestArgs?.groupId
			return matchesType && matchesGroup
		}

		fun matchesSessionFilters(session: SessionData): Boolean {
			val matchesRunning = runningSelect.value == null || runningSelect.value == "" || when (runningSelect.value) {
				"running" -> session.isRunning()
				"not-running" -> !session.isRunning()
				else -> true
			}
			return matchesTypeAndGroup(session) && matchesRunning
		}

		fun updateRunningSessionsPanel() {
			val filtered = when (runningSelect.value) {
				"not-running" -> emptyList()
				else -> allRunningSessions.filter { matchesTypeAndGroup(it) }
			}
			runningSessionsPanel.load(filtered)
		}

		// define some selectors for the SessionData
		fun SessionData.type(): String =
			when (this) {
				is SingleParticleSessionData -> "Single-particle"
				is TomographySessionData -> "Tomography"
			}
		fun SessionData.group(): String? =
			newestDisplay?.groupName
		fun SessionData.count(): Long =
			when (this) {
				is SingleParticleSessionData -> numMicrographs
				is TomographySessionData -> numTiltSeries
			}

		fun SessionData.framesOrTilts(): Long =
			when (this) {
				is SingleParticleSessionData -> numFrames
				is TomographySessionData -> numTilts
			}

		tabulator.tabulator = Tabulator.create(
			classes = setOf("table"),
			options = TabulatorOptions(
				layout = Layout.FITDATA,
				columns = listOf(
					ColumnDefinition(
						"",
						cssClass = "actionsColumn",
						formatterComponentFunction = tabulator.formatter { session -> Span().apply {

							if (session.isDeleting) {
								content = "Deleting ..."
								return@apply
							}

							val viewButton = button("", icon = "fas fa-eye").apply {
								title = if (SessionPermission.Write in session.permissions) {
									"Manage this Session"
								} else if(SessionPermission.Read in session.permissions) {
									"View this Session"
								} else {
									"Do nothing with this Session"
								}
							}
							if (listOf(SessionPermission.Write, SessionPermission.Read).any { it in session.permissions }) {
								viewButton.onClick {
									when (session) {
										is SingleParticleSessionData -> SingleParticleSessionView.go(viewport, session)
										is TomographySessionData -> TomographySessionView.go(viewport, session)
									}
								}
							}

							if (SessionPermission.Write in session.permissions) {

								button("", icon = "far fa-clone").apply {
									title = "Copy the settings for this session"
								}.onClick {
									copySession(viewport, session)
								}

								button("", icon = "fas fa-trash").apply {
									title = "Delete this Session"
								}.onClick {
									deleteSession(session, tabulator)
								}
							}

							if (SessionPermission.Read in session.permissions) {
								add(PathPopup.button("${session.numberedName} Filesystem Location", session.path))
							}
						}},
						headerSort = false,
						minWidth = 100
					),
					ColumnDefinition(
						"Type",
						formatterComponentFunction = tabulator.formatter { session ->
							Span {
								content = session.type()
							}
						},
						sorterFunction = tabulator.sorter { it.type() }
					),
					ColumnDefinition(
						"Name",
						formatterComponentFunction = tabulator.formatter { session ->
							Span {
								content = session.numberedName
							}
						},
						sorterFunction = tabulator.sorter { it.numberedName }
					),
					ColumnDefinition(
						"Group",
						formatterComponentFunction = tabulator.formatter { session ->
							Span {
								content = session.group() ?: "(no group assigned)"
							}
						},
						sorterFunction = tabulator.sorter { it.group() }
					),
					ColumnDefinition(
						"Running",
						formatterComponentFunction = tabulator.formatter { session ->
							Span {
								content = if (session.isRunning()) "Running" else "Not running"
							}
						},
						sorterFunction = tabulator.sorter { if (it.isRunning()) 0 else 1 }
					),
					ColumnDefinition(
						"Micrographs/Tilt Series",
						formatterComponentFunction = tabulator.formatter { session ->
							Span {
								content = session.count().formatWithDigitGroupsSeparator().toString()
							}
						},
						sorterFunction = tabulator.sorter { it.count() }
					),
					ColumnDefinition(
						"Frames/Tilts",
						formatterComponentFunction = tabulator.formatter { session ->
							Span {
								content = session.framesOrTilts().formatWithDigitGroupsSeparator().toString()
							}
						},
						sorterFunction = tabulator.sorter { it.framesOrTilts() }
					),
					ColumnDefinition(
						"Created",
						formatterComponentFunction = tabulator.formatter { session ->
							Span {
								content = Date(session.created).toLocaleString()
							}
						},
						sorterFunction = tabulator.sorter { it.created }
					)
				),
				pagination = PaginationMode.LOCAL,
				paginationSize = 20,
				placeholder = "No sessions to show"
			)
		)

		fun updateTable() {
			tabulator.items = sessions.filter { matchesSessionFilters(it) }
			updateRunningSessionsPanel()
		}

		// wire up events
		typeSelect.onEvent {
			change = {
				updateTable()
			}
		}
		groupSelect.onEvent {
			change = {
				updateTable()
			}
		}
		runningSelect.onEvent {
			change = {
				updateTable()
			}
		}

		// show the filters up-front so the selection panel isn't empty while we load
		filtersElem.add(typeSelect)
		filtersElem.add(groupSelect)
		filtersElem.add(runningSelect)

		// make buttons to start new sessions
		val startSpaButton = Button("Start Single-Particle", icon = "fas fa-plus").onClick {
			SingleParticleSessionView.go(viewport)
		}

		val startTomoButton = Button("Start Tomography", icon = "fas fa-plus").onClick {
			TomographySessionView.go(viewport)
		}

		// get the sessions
		AppScope.launch {

			var canStartSessions = false
			var runningSessions: RunningSessions? = null

			// load sessions list and running sessions in parallel for a consistent snapshot
			val loadingElem = tablePanel.loading("Fetching sessions ...")
			try {
				coroutineScope {
					val runningDeferred = async { Services.sessions.running() }
					delayAtLeast(200) {
						groupSelect.options = Services.sessions.groups()
							.map { it.idOrThrow to it.name }
							.let { listOf("" to "(All)") + it }
						sessions = (Services.singleParticleSessions.list() + Services.tomographySessions.list())
							.sortedBy { it.created }
							.reversed()
						canStartSessions = Services.sessions.canStart()
					}
					runningSessions = try {
						runningDeferred.await()
					} catch (t: Throwable) {
						Toast.error("failed to load running sessions: $t")
						null
					}
				}
			} catch (t: Throwable) {
				tablePanel.errorMessage(t)
				return@launch
			} finally {
				tablePanel.remove(loadingElem)
			}

			// populate the selection panel with session counts
			val spaCount = sessions.count { it is SingleParticleSessionData }.toLong()
			val tomoCount = sessions.count { it is TomographySessionData }.toLong()
			statsElem.div("${spaCount.formatWithDigitGroupsSeparator()} single-particle session(s)", classes = setOf("stat"))
			statsElem.div("${tomoCount.formatWithDigitGroupsSeparator()} tomography session(s)", classes = setOf("stat"))

			// populate the start buttons
			if (canStartSessions) {
				startButtonsElem.add(startSpaButton)
				startButtonsElem.add(startTomoButton)
			}

			// populate the table panel
			tablePanel.add(tabulator.tabulatorOrThrow)

			runningSessionIds = runningSessions?.let { running ->
				buildSet {
					running.singleParticle.forEach { add(it.sessionId) }
					running.tomography.forEach { add(it.sessionId) }
				}
			} ?: emptySet()

			allRunningSessions = runningSessions?.let { running ->
				running.singleParticle + running.tomography
			} ?: emptyList()

			updateTable()
		}
	}

	private fun deleteSession(session: SessionData, tabulator: TabulatorProxy<SessionData>) {

		// show a confirmation dialog before deleting
		val sessionName = session.numberedName
		val groupName = session.newestDisplay?.groupName ?: "(unknown)"
		Confirm.show(
			"Really delete this session?",
			"Are you sure you want to delete the session: \"$sessionName\" for $groupName?\n"
				+ "This action will delete all associated data from the database and the filesystem, "
				+ "INCLUDING THE RAW DATA (if you selected the option to *move* the raw data)! It cannot be undone."
		) {

			fun TabulatorProxy<SessionData>.updateSession() {
				items
					.indexOfFirst { it === session }
					.takeIf { it >= 0 }
					?.let { tabulator.updateItem(it) }
			}

			// put the session into a deleting state
			session.isDeleting = true
			tabulator.updateSession()

			AppScope.launch {

				try {
					// delete on the server
					when (session) {
						is SingleParticleSessionData -> Services.singleParticleSessions.delete(session.sessionId)
						is TomographySessionData -> Services.tomographySessions.delete(session.sessionId)
					}
				} catch (t: Throwable) {

					// remove the deleting state
					session.isDeleting = false
					tabulator.updateSession()

					throw t
				}

				// finally, actually delete the session from the table
				tabulator.items = tabulator.items
					.filter { it !== session }
			}
		}
	}

	private fun copySession(viewport: Viewport, session: SessionData) {

		// show a popup to ask for a name for the copied session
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

				// make sure we have valid input
				if (!form.validate()) {
					return@copy
				}
				val args = form.getData()

				disabled = true

				AppScope.launch {

					// copy the session on the server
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

					// go to the new session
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
