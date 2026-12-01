package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.core.Widget
import io.kvision.form.FormPanel
import io.kvision.form.formPanel
import io.kvision.form.select.SelectRemote
import io.kvision.form.text.Text
import io.kvision.html.*
import io.kvision.navbar.navLink
import io.kvision.toast.Toast
import kotlinx.browser.document
import kotlinx.html.dom.create
import kotlinx.html.js.img
import kotlin.js.Date


fun Widget.onGoToNewSingleParticleSession() {
	onGo(SingleParticleSessionView.path())
}

fun Widget.onGoToSingleParticleSession(viewport: Viewport, session: SingleParticleSessionData) {
	onShow(SingleParticleSessionView.path(session.sessionId)) {
		viewport.setView(SingleParticleSessionView(session))
	}
}

class SingleParticleSessionView(
	var session: SingleParticleSessionData? = null
) : View {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.register("^${path()}$") {
				viewport.setView(SingleParticleSessionView())
			}
			routing.registerParams("^${path()}/($urlToken)$") { sessionId ->
				AppScope.launch {
					try {
						val session = Services.singleParticleSessions.get(sessionId)
						viewport.setView(SingleParticleSessionView(session))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(sessionId: String? = null) =
			if (sessionId != null) {
				"/session/singleParticle/$sessionId"
			} else {
				"/session/singleParticle"
			}

		fun go(sessionId: String? = null) {
			routing.go(path(sessionId))
		}

		fun go(viewport: Viewport) {
			routing.show(path())
			viewport.setView(SingleParticleSessionView())
		}

		fun go(viewport: Viewport, session: SingleParticleSessionData) {
			routing.show(path(session.sessionId))
			viewport.setView(SingleParticleSessionView(session))
		}

		val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleSessions.getArgs())
		}
	}

	override val routed = Companion
	override val elem = Div(classes = setOf("dock-page", "session"))

	private var viewport: Viewport? = null
	private val statsElem = Div(classes = setOf("stats"))
	private val header = Div(classes = setOf("header"))
	private var viewTabs: LazyTabPanel? = null
	private var sessionPage: SessionPage? = null
	private var settingsTab: SettingsTab? = null
	private var opsTab: SessionOps? = null
	private var plotsTab: PlotsTab? = null
	private var micrographsTab: MicrographsTab? = null
	private var micrographsTabId: Int? = null
	private var tableTab: TableTab? = null
	private var scatterTab: ScatterTab? = null
	private var galleryTab: GalleryTab? = null
	private var connector: WebsocketConnector? = null
	private val micrographs = ArrayList<MicrographMetadata>()
	/** Shares include/exclude, visibility filters, and Table display order across Table/Gallery/Micrographs tabs. */
	private val inclusion: InclusionPropagation? =
		session?.let { InclusionPropagation(it.sessionId) }
	private var twoDClassesTab: TwoDClassesTab? = null
	/** Latest [RealTimeS2C.SessionLargeData] from the server; kept in sync so clears stay correct before reload. */
	private var sessionLargeDataSnapshot: RealTimeS2C.SessionLargeData? = null
	private var sendSettingsSaved: (suspend () -> Unit)? = null
	private var jobsDock: SessionJobsDock? = null
	private var jobsMonitor: SessionJobsMonitor? = null
	/** Under the settings' Save button: saved parameters the running daemons do not use yet. */
	private var settingsNotice: SessionSettingsNotice? = null
	private var sessionActionsElem: Div? = null

	override fun init(viewport: Viewport) {

		// update the navbar
		viewport.navbarElem.apply {
			navex {
				navLink("Sessions", icon = "fas fa-server")
					.onGoToSessions()
			}
		}

		this.viewport = viewport

		val session = session
		val dock = SessionJobsDock(session)
		jobsDock = dock
		dock.attach(elem)
		jobsMonitor = dock.jobsMonitor

		val layout = dock.layout
		sessionPage = layout.sessionPage
		if (session != null) {
			layout.bar.add(statsElem)
		}
		initSession(session, layout)

		if (session == null) {
			initNewSession()
		}

		updateStatistics()
	}

	private fun initNewSession() {

		// add the link to the nav bar
		val viewport = viewport ?: return
		val nav = viewport.navbarElem.nav ?: return
		nav.navLink("New Single-Particle Session", icon = "fas fa-plus", classes = setOf("new-link"))
			.onGoToNewSingleParticleSession()
	}

	private fun initSession(session: SingleParticleSessionData?, layout: JobsDockLayout) {

		val viewport = viewport ?: return
		val nav = viewport.navbarElem.nav ?: return
		if (session != null) {
			nav.navLink(session.numberedName, icon = "fas fa-microscope")
				.onGoToSingleParticleSession(viewport, session)
			installSessionActions(session, layout)
		}

		val page = layout.sessionPage ?: return

		// add the extra tabs
		opsTab = SessionOps(session, layout.panelBottom, layout.logArea)
		jobsMonitor?.onClear = { daemon ->
			session?.args?.run()
			settingsNotice?.applied()
			AppScope.launch { clearDaemonUi(daemon) }
		}
		jobsMonitor?.onRestart = {
			session?.args?.run()
			settingsNotice?.applied()
		}

		settingsTab = SettingsTab()
		settingsTab?.show(page.parametersContent)
		opsTab?.show(page.resourcesContent)

		viewTabs = page.viewContent.lazyTabPanel {
			plotsTab = PlotsTab(session)
			addTab("Plots", "far fa-chart-bar") {
				plotsTab?.show(it)
			}

			tableTab = TableTab(session)
			addTab("Table", "fas fa-table") {
				tableTab?.show(it)
			}

			scatterTab = ScatterTab(session)
			addTab("Scatter", "fas fa-braille") {
				scatterTab?.show(it)
			}

			galleryTab = GalleryTab(session)
			addTab("Gallery", "fas fa-image") {
				galleryTab?.show(it)
			}

			micrographsTab = MicrographsTab(session)
			micrographsTabId = addTab("Micrographs", "fas fa-desktop") {
				micrographsTab?.show(it)
			}.id

			twoDClassesTab = TwoDClassesTab()
			addTab("2D Classes", "fas fa-th-large") {
				twoDClassesTab?.show(it)
			}
		}

		if (session == null) {
			return
		}

		page.showTab(SessionPageTab.View)

		// open the websocket connection to listen for server-side updates
		// reconnect by itself: each connection starts with the full session status, which resets the controls
		val connector = WebsocketConnector(RealTimeServices.singleParticleSession, autoReconnect = true) { signaler, input, output ->

			// tell the server we want to listen to this session
			output.send(RealTimeC2S.ListenToSession(session.sessionId).toJson())

			signaler.connected()

			sendSettingsSaved = {
				output.send(RealTimeC2S.SessionSettingsSaved().toJson())
			}

			// wait for the init message from the server
			val initMsg = input.receiveMessage<RealTimeS2C.SessionStatus>()
			try {
				opsTab?.init(initMsg)
				jobsMonitor?.init(initMsg)
			} catch (t: Throwable) {
				t.reportError()
				Toast.error("An error occurred while loading the session status.")
			}

			// wait for the small data message from the server
			val smallDataMsg = input.receiveMessage<RealTimeS2C.SessionSmallData>()
				opsTab?.exportsMonitor?.setData(smallDataMsg)

			// wait for the large data message from the server
			val largeDataMsg = input.receiveSessionLargeData()
			try {
				sessionLargeDataSnapshot = largeDataMsg
				micrographs.clear()
				micrographs.addAll(largeDataMsg.micrographs)
				updateStatistics()
				plotsTab?.loader?.setData(largeDataMsg)
				tableTab?.loader?.setData(largeDataMsg)
				galleryTab?.loader?.setData(largeDataMsg)
				micrographsTab?.loader?.setData(largeDataMsg)
				twoDClassesTab?.loader?.setData(largeDataMsg)
			} catch (t: Throwable) {
				t.reportError()
				Toast.error("An error occurred while loading the session large data.")
			}

			// wait for other updates from the server
			for (msgstr in input) {

				// run the message handler in a coroutine, so it doesn't block/abort the message loop
				AppScope.launch {
					try {
						when (val msg = RealTimeS2C.fromJson(msgstr)) {
							is RealTimeS2C.SessionDaemonSubmitted -> jobsMonitor?.daemonSubmitted(msg)
							is RealTimeS2C.SessionDaemonStarted -> {
								jobsMonitor?.daemonStarted(msg)
							}
							is RealTimeS2C.SessionDaemonFinished -> jobsMonitor?.daemonFinished(msg)
							is RealTimeS2C.SessionJobSubmitted -> jobsMonitor?.submitted(msg)
							is RealTimeS2C.SessionJobStarted -> jobsMonitor?.started(msg)
							is RealTimeS2C.SessionJobArrayStart -> jobsMonitor?.arrayStarted(msg)
							is RealTimeS2C.SessionJobArrayEnd -> jobsMonitor?.arrayFinished(msg)
							is RealTimeS2C.SessionJobFinished -> jobsMonitor?.finished(msg)
							is RealTimeS2C.SessionFilesystems -> opsTab?.filesystemMonitor?.update(msg)
							is RealTimeS2C.SessionTransferInit -> opsTab?.transferMonitor?.init(msg)
							is RealTimeS2C.SessionTransferWaiting -> opsTab?.transferMonitor?.waiting(msg)
							is RealTimeS2C.SessionTransferStarted -> opsTab?.transferMonitor?.started(msg)
							is RealTimeS2C.SessionTransferProgress -> opsTab?.transferMonitor?.progress(msg)
							is RealTimeS2C.SessionTransferFinished ->
								opsTab?.transferMonitor?.finished(msg)
							is RealTimeS2C.SessionMicrograph -> {

								// add or update the micrograph
								val index = micrographs.indexOfFirst { it.id == msg.micrograph.id }
								if (index >= 0) {
									micrographs[index] = msg.micrograph
								} else {
									micrographs.add(msg.micrograph)
								}

								updateStatistics()
								micrographsTab?.onMicrograph(index.takeIf { it >= 0 })
								plotsTab?.onMicrograph(msg)
								tableTab?.onMicrograph(msg.micrograph)
								scatterTab?.onMicrograph(msg.micrograph)
								galleryTab?.onMicrograph()
							}
							is RealTimeS2C.SessionTwoDClasses -> {
								sessionLargeDataSnapshot = sessionLargeDataSnapshot?.let {
									it.copy(twoDClasses = it.twoDClasses + listOf(msg.twoDClasses))
								}
								twoDClassesTab?.onTwoDClasses(msg)
							}
							is RealTimeS2C.SessionExport -> {
								opsTab?.exportsMonitor?.update(msg)
							}
							else -> Unit
						}
					} catch (t: Throwable) {
						t.reportError()
						Toast.error("An error occurred processing messages from the server.")
					}
				}
			}
		}
		this.connector = connector
		layout.barRight.add(header)
		header.add(WebsocketControl(connector))
		connector.connect()
	}

	private fun clearTwoDClassesSnapshotAndUi() {
		val snap = sessionLargeDataSnapshot
		if (snap != null) {
			sessionLargeDataSnapshot = snap.copy(twoDClasses = emptyList())
			twoDClassesTab?.loader?.replaceData(sessionLargeDataSnapshot!!)
		} else {
			twoDClassesTab?.clearTwoDClasses()
		}
	}

	private suspend fun clearDaemonUi(daemon: SessionDaemon) {
		when (daemon) {
			SessionDaemon.Pypd -> clearPreprocessingDaemonUi()
			SessionDaemon.Fypd -> clearTwoDClassesSnapshotAndUi()
			else -> Unit
		}
	}

	private suspend fun clearPreprocessingDaemonUi() {
		micrographs.clear()
		updateStatistics()
		plotsTab?.reloadPlotsIfLoaded()
		tableTab?.onMicrograph()
		scatterTab?.onMicrograph()
		galleryTab?.onMicrograph()
		micrographsTab?.onPreprocessingDataCleared()
	}

	private fun showMicrograph(index: Int, stopLive: Boolean) {

		sessionPage?.showTab(SessionPageTab.View)

		// make sure the micrographs tab is showing
		micrographsTabId?.let {
			viewTabs?.showTab(it)
		}

		micrographsTab?.listNav?.showItem(index, stopLive)
	}

	private inner class SettingsTab {

		fun show(elem: Container) {

			val inlineParameters = elem.hasCssClass("block-page-parameters")
			if (!inlineParameters) {
				elem.addCssClass("settings")
			}

			val body = Div(classes = setOf(if (inlineParameters) "block-args-body" else "settings-body"))
			val footer = Div(classes = setOf(if (inlineParameters) "block-args-footer" else "settings-footer"))
			elem.add(body)
			elem.add(footer)

			val newSession = session == null
			val writeable = session
				?.let { SessionPermission.Write in it.permissions }
				?: true

			AppScope.launch {

				val argsConfig = pypArgs.get()

				val nameText = Text().apply {
					disabled = !writeable
				}

				val folderInput = CreateFolderChooser(splitLayout = true).apply {
					enabled = writeable
						// The folder is only writable when creating a new session.
						// It can't be changed after the session is created
						&& session == null
				}
				val folderChooser = folderInput.control(null)

				val groupSelect = SelectRemote(
					serviceManager = SessionsServiceManager,
					function = ISessionsService::groupOptions,
				).apply {
					disabled = !writeable
					// HACKHACK: fix defaults on remote select controls
					lookupDefault { groupId ->
						Services.sessions.groupOptions(null, groupId, null)
					}
				}

				val nameRow = ArgFormFieldRow(
					name = "Name",
					control = nameText,
					isSpecified = { !nameText.value.isNullOrBlank() },
					wideControl = true,
				)
				wireArgFormFieldRowRefresh(nameRow, nameText)

				val locationRow = ArgFormFieldRow(
					name = "Location",
					control = folderInput.locationControl,
					isSpecified = { !folderInput.locationControl.value.isNullOrBlank() },
					wideControl = true,
				)
				wireArgFormFieldRowRefresh(locationRow, folderInput.locationControl, folderInput.locationPicker)

				val folderNameRow = ArgFormFieldRow(
					name = "Folder name",
					control = folderInput.folderNameText,
					isSpecified = { !folderInput.folderNameText.value.isNullOrBlank() },
					wideControl = true,
				)
				wireArgFormFieldRowRefresh(folderNameRow, folderInput.folderNameText)

				val groupRow = ArgFormFieldRow(
					name = "Group",
					control = groupSelect,
					isSpecified = { !groupSelect.value.isNullOrBlank() },
				)
				wireArgFormFieldRowRefresh(groupRow, groupSelect)

				val extraTab = ArgsForm.ExtraTab(
					"Session",
					ArgsForm.ExtraTab.Position.Before,
					classes = setOf("mainTab")
				) {
					div(classes = setOf("param-grid")) {
						add(nameRow)
						add(locationRow)
						add(folderNameRow)
						add(groupRow)
					}
				}

				val mdocScope = SessionMdocScope(argsConfig, enabled = writeable, tomography = false)
				val gainCheck = SessionGainCheck(argsConfig, enabled = writeable)

				val form = body.formPanel<SingleParticleSessionArgs> {
					add(SingleParticleSessionArgs::name, nameText.proxy(), required = true)
					add(SingleParticleSessionArgs::path, folderChooser.proxy(), required = true)
					add(SingleParticleSessionArgs::groupId, groupSelect.proxy(), required = true)
					add(SingleParticleSessionArgs::values, ArgsForm(
						argsConfig,
						enabled = writeable,
						extraTabs = listOf(extraTab, gainCheck.extraTab),
						groupTabExtras = listOf(mdocScope.scopeTabExtra),
						tabGroups = ArgsFormTabGroup.sessions,
						resourcesSectionMode = ResourcesSectionMode.Session,
					))
				}

				val argsForm = form.form.fields.values.filterIsInstance<ArgsForm>().single()
				wireExtraTabValidation(
					argsForm,
					extraTab,
					hasMissingRequired = {
						nameText.value.isNullOrBlank() ||
							folderInput.locationControl.value.isNullOrBlank() ||
							folderInput.folderNameText.value.isNullOrBlank() ||
							groupSelect.value.isNullOrBlank()
					},
					nameText,
					folderInput.locationControl,
					folderInput.locationPicker,
					folderInput.folderNameText,
					groupSelect,
				)

				fun refreshSessionFieldIcons() {
					nameRow.refreshIcon()
					locationRow.refreshIcon()
					folderNameRow.refreshIcon()
					groupRow.refreshIcon()
					argsForm.refreshParameterTabValidationStyles()
				}

				// sync folder name with session name using backend's toSafeFileName rule (when creating)
				if (session == null) {
					nameText.onEvent {
						input = {
							val name = nameText.value ?: ""
							AppScope.launch {
								if (name.isNotBlank()) {
									val suggested = Services.sessions.suggestFolderName(name)
									folderInput.setFolderName(suggested)
								} else {
									folderInput.setFolderName("")
								}
								refreshSessionFieldIcons()
							}
						}
					}
				}

				form.init(session?.args)
				refreshSessionFieldIcons()
				mdocScope.attach(argsForm)
				gainCheck.attach(argsForm, session?.sessionId)

				if (newSession) {

					// generate form defaults
					nameText.value = "New Session"
					AppScope.launch {
						folderChooser.value = Services.sessions.pickFolder()
						val suggested = Services.sessions.suggestFolderName(nameText.value ?: "")
						folderInput.setFolderName(suggested)
						refreshSessionFieldIcons()
					}
				}

				if (writeable) {
					if (session != null) {
						footer.add(SessionSettingsNotice().also { this@SingleParticleSessionView.settingsNotice = it })
					}
					footer.addSaveResetSettingsButtons(form, session?.args, showUnsaved = session != null) { args ->

						// save the changes
						val session = this@SingleParticleSessionView.session
						if (session == null) {
							createSession(args)
						} else {
							saveSession(session, args, form)
						}
					}
				}

				elem.refreshArgsFormResourcesTabAlignment()
			}
		}

		private fun createSession(args: SingleParticleSessionArgs) {

			AppScope.launch {

				val session = try {
					Services.singleParticleSessions.create(args)
				} catch (t: Throwable) {
					Toast.error(t.message ?: "(Unknown error)")
					t.reportError()
					return@launch
				}

				val vp = viewport ?: return@launch
				go(vp, session)
			}
		}

		private fun saveSession(session: SingleParticleSessionData, args: SingleParticleSessionArgs, form: FormPanel<*>) {

			AppScope.launch {

				try {
					Services.singleParticleSessions.edit(session.sessionId, args)
				} catch (t: Throwable) {
					Toast.error(t.message ?: "(Unknown error)")
					t.reportError()
					form.markSaveFailed()
					return@launch
				}

				// tell the real-time service we saved the session
				this@SingleParticleSessionView.sendSettingsSaved?.invoke()

				// the daemons use the args of the last start, restart or clear (the backend moves them to finished then)
				val differFromInUse = args != this@SingleParticleSessionView.session!!.args.finished
				this@SingleParticleSessionView.session!!.args.next = args
				updateStatistics()

				this@SingleParticleSessionView.settingsNotice?.saved(this@SingleParticleSessionView.jobsMonitor?.isSessionRunning() == true, differFromInUse)
			}
		}
	}

	private inner class PlotsTab(val session: SessionData?) : Div() {

		val loader = TabDataLoader<RealTimeS2C.SessionLargeData>()

		private val plots = session?.let { session ->
			PreprocessingPlots(
				micrographs,
				goto = { _, index ->
					showMicrograph(index, true)
				},
				tooltipImageUrl = { it.imageUrl(session, ImageSize.Small) }
			)
		}

		private var pendingReload = false

		init {
			if (session == null) {
				div(newSessionViewEmptyMessage(), classes = setOf("empty", "spaced"))
			} else {
				// start with a loading message
				loading("Loading micrographs ...", classes = setOf("spaced"))

				// wire up events
				loader.onData = {
					removeAll()
					add(plots!!)
					plots.load()
				}
				// if a reload was deferred while the tab was off-screen, do it now that it's showing
				loader.onActivate = {
					if (pendingReload) {
						pendingReload = false
						reloadPlotsNow()
					}
				}
			}
		}

		fun show(lazyTab: LazyTabPanel.LazyTab) {
			lazyTab.elem.add(this)
			if (session != null) {
				loader.init(lazyTab)
			}
		}

		fun onMicrograph(msg: RealTimeS2C.SessionMicrograph) {
			val plots = plots ?: return
			if (!loader.hasLoaded) {
				return
			}
			plots.update(msg.micrograph)
		}

		fun reloadPlotsIfLoaded() {
			if (plots == null || !loader.hasLoaded) {
				return
			}
			// the plots can only be (re)drawn while attached to the real DOM,
			// so defer the reload until the tab is shown again if it's currently off-screen
			if (loader.isInDom) {
				reloadPlotsNow()
			} else {
				pendingReload = true
			}
		}

		private fun reloadPlotsNow() {
			val plots = plots ?: return
			plots.close()
			plots.load()
		}

		fun close() {
			plots?.close()
		}
	}

	private inner class TableTab(val session: SessionData?) : Div() {

		val loader = TabDataLoader<RealTimeS2C.SessionLargeData>()

		private val table = session?.let { session ->
			FilterTable(
				"Micrograph",
				micrographs,
				MicrographProp.tableColumns,
				MicrographProp.filterProps,
				writable = SessionPermission.Write in session.permissions,
				showDetail = { elem, index, micrograph ->
					elem.add(SessionMicrographImage(session, micrograph).apply {
						loadParticles()
					})
					elem.add(SessionMicrograph1DPlot(session, micrograph).apply {
						loadData()
					})
					elem.add(SessionMicrograph2DPlot(session, micrograph))
				},
				onOpenDatum = { index, _ -> showMicrograph(index, true) },
				filterer = FilterTable.Filterer(
					save = { filter -> Services.sessions.saveFilter(session.sessionId, filter) },
					delete = { name -> Services.sessions.deleteFilter(session.sessionId, name) },
					names = { Services.sessions.listFilters(session.sessionId) },
					get = { name -> Services.sessions.getFilter(session.sessionId, name) },
					export = { name -> opsTab?.export(SessionExportRequest.Filter(name)) }
				)
			)
		}

		init {
			if (session == null) {
				div(newSessionViewEmptyMessage(), classes = setOf("empty", "spaced"))
			} else {
				// start with a loading message
				loading("Loading micrographs ...", classes = setOf("spaced"))

				// wire up events
				loader.onData = {
					removeAll()
					add(table!!)
					table.load()
					inclusion?.attachFilterTable(table)
				}
			}
		}

		fun show(lazyTab: LazyTabPanel.LazyTab) {
			lazyTab.elem.add(this)
			if (session != null) {
				loader.init(lazyTab)
			}
		}

		fun onMicrograph(changed: MicrographMetadata? = null) {
			val table = table ?: return
			if (!loader.hasLoaded) {
				return
			}
			table.update(changed)
		}
	}

	private inner class ScatterTab(val session: SessionData?) : Div() {

		private val scatter = session?.let { session ->
			sessionScatterSelect(
				micrographs,
				MicrographProp.tableColumns,
				writable = SessionPermission.Write in session.permissions,
				sessionId = session.sessionId,
				inclusion = inclusion,
				exportCombination = { name ->
					opsTab?.export(SessionExportRequest.Filter(name, PreprocessingFilterType.COMBO))
				},
			
			showDetail = { elem, index, micrograph ->
					elem.add(SessionMicrographImage(session, micrograph).apply {
						loadParticles()
					})
					elem.add(SessionMicrograph1DPlot(session, micrograph).apply {
						loadData()
					})
					elem.add(SessionMicrograph2DPlot(session, micrograph))
				},)
		}

		init {
			if (session == null) {
				div(newSessionViewEmptyMessage(), classes = setOf("empty", "spaced"))
			}
		}

		fun show(lazyTab: LazyTabPanel.LazyTab) {
			lazyTab.elem.add(this)
			val scatter = scatter ?: return
			if (scatter !in getChildren()) {
				add(scatter)
				scatter.load()
			}
		}

		fun onMicrograph(changed: MicrographMetadata? = null) {
			scatter?.update(changed)
		}
	}

	private inner class GalleryTab(val session: SessionData?) : Div() {

		val loader = TabDataLoader<RealTimeS2C.SessionLargeData>()

		private val gallery = session?.let { session ->
			HyperGallery(micrographs, ImageSizes.from(ImageSize.Small)).apply {
				html = { micrograph ->
					listenToImageSize(document.create.img(src = micrograph.imageUrl(session, ImageSize.Small)))
				}
				overlayLabel = { micrograph ->
					"${micrograph.numAutoParticles.formatWithDigitGroupsSeparator()} particle(s)"
				}
				linker = { _, index ->
					showMicrograph(index, true)
				}
			}
		}

		init {
			if (session == null) {
				div(newSessionViewEmptyMessage(), classes = setOf("empty", "spaced"))
			} else {
				// start with a loading message
				loading("Loading micrographs ...", classes = setOf("spaced"))

				// wire up events
				loader.onData = {
					removeAll()
					val gallery = gallery!!
					if (inclusion != null) {
						inclusion.installGallery(this@GalleryTab, gallery)
					} else {
						add(gallery)
					}
					gallery.update()
				}
			}
		}

		fun show(lazyTab: LazyTabPanel.LazyTab) {
			lazyTab.elem.add(this)
			if (session != null) {
				loader.init(lazyTab)
			}
		}

		fun onMicrograph() {
			val gallery = gallery ?: return
			if (!loader.hasLoaded) {
				return
			}
			gallery.update()
		}
	}

	private inner class MicrographsTab(val session: SessionData?) : Div(classes = setOf("live")) {

		val loader = TabDataLoader<RealTimeS2C.SessionLargeData>()

		private val micrographElem = Div()

		val listNav = BigListNav(micrographs, onSearch=micrographs::searchById) e@{ index ->

			val session = session ?: return@e

			// clear the previous contents
			micrographElem.clearNavContent()

			// get the indexed micrograph, if any
			val micrograph = micrographs.getOrNull(index)
			if (micrograph == null) {
				micrographElem.div("No micrographs to show", classes = setOf("empty"))
				return@e
			}

			fun addPreprocessingContent(container: Container) {
				container.addRearrangeablePanels(
					RearrangeablePanels.SP_MICROGRAPH,
					listOf(
						"micrograph" to SessionMicrographImage(session, micrograph).apply {
							loadParticles()
						},
						"motion" to SessionMicrographMotionPlot(session, micrograph).apply {
							loadData()
						},
						"ctf1d" to SessionMicrograph1DPlot(session, micrograph).apply {
							loadData()
						},
						"ctf2d" to SessionMicrograph2DPlot(session, micrograph)
					)
				)
			}

			micrographElem.flatLazyTabPanel {
				persistence = Storage::singleParticleSessionMicrographsSubTabIndex
				addTab(micrograph.id) { lazyTab ->
					addPreprocessingContent(lazyTab.elem)
				}
				addLogTab("Processed on ${Date(micrograph.timestamp).toLocaleString()}") {
					Services.sessions.dataLog(session.sessionId, micrograph.id)
				}
			}.also { panel ->
				inclusion?.wireDatumStatusTab(panel, 0, micrograph.id)
			}
		}

		init {
			if (session == null) {
				div(newSessionViewEmptyMessage(), classes = setOf("empty", "spaced"))
			} else {
				// start with a loading message
				loading("Loading micrographs ...", classes = setOf("spaced"))

				// wire up events
				loader.onData = {
					removeAll()
					if (inclusion != null) {
						inclusion.installLive(this@MicrographsTab, listNav, micrographs, "Micrograph")
					} else {
						add(listNav)
					}
					add(micrographElem)

					if (micrographs.isNotEmpty()) {
						listNav.showItem(micrographs.size - 1, false)
					} else {
						listNav.cleared()
						micrographElem.removeAll()
						micrographElem.div("No micrographs to show", classes = setOf("empty"))
					}
				}
			}
		}

		/** [replacedIndex] is set when a reprocessed micrograph replaced an existing entry. */
		fun onMicrograph(replacedIndex: Int?) {
			listNav.newItem()
			// in follow mode newItem() re-renders the current item already;
			// otherwise re-render it here if it's the one that was just reprocessed
			if (replacedIndex != null && !listNav.live && listNav.currentIndex == replacedIndex) {
				listNav.reshowLocal()
			}
		}

		fun onPreprocessingDataCleared() {
			if (!loader.hasLoaded) {
				return
			}
			listNav.cleared()
			micrographElem.removeAll()
			micrographElem.div("No micrographs to show", classes = setOf("empty"))
		}

		fun show(lazyTab: LazyTabPanel.LazyTab) {
			lazyTab.elem.add(this)
			if (session != null) {
				loader.init(lazyTab)
			}
		}
	}

	private fun newSessionViewEmptyMessage() =
		"No data yet. Save the session and run preprocessing to view this tab."

	private inner class TwoDClassesTab : Div(classes = setOf("twod-classes")) {

		val loader = TabDataLoader<RealTimeS2C.SessionLargeData>()

		private val list = ArrayList<TwoDClassesData>()
		private val descriptionElem = Div(classes = setOf("description"))
		private val gallery = SessionTwoDClassGallery()

		private val nav = BigListNav(
			items = list,
			has100 = false,
			onShow = { update() }
		)

		init {
			if (this@SingleParticleSessionView.session == null) {
				div(newSessionViewEmptyMessage(), classes = setOf("empty", "spaced"))
			} else {
				// start with a loading message
				loading("Loading 2D Classes ...", classes = setOf("spaced"))

				// wire up events
				loader.onData = { msg ->

					removeAll()

					// because kotlin DSLs are dumb sometimes
					val me = this

					// build the UI
					div(classes = setOf("controls")) {
						add(me.nav)
						add(me.descriptionElem)
					}
					add(me.gallery)

					// update the list nav
					list.clear()
					list.addAll(msg.twoDClasses.sortedBy { it.created })
					if (list.isEmpty()) {
						nav.cleared()
					} else {
						nav.showItem(list.size - 1, false)
					}
					update()
				}
			}
		}

		fun show(lazyTab: LazyTabPanel.LazyTab) {
			lazyTab.elem.add(this)
			if (this@SingleParticleSessionView.session != null) {
				loader.init(lazyTab)
			}
		}

		fun onTwoDClasses(msg: RealTimeS2C.SessionTwoDClasses) {
			list.add(msg.twoDClasses)
			nav.newItem()
		}

		private fun update() {

			descriptionElem.content = ""

			if (list.isEmpty()) {
				gallery.clearIterations()
				return
			}

			val currentIndex = nav.currentIndex
				?: run {
					gallery.clearDisplayed()
					return
				}
			val twoDClasses = list.getOrNull(currentIndex)
				?: run {
					gallery.clearDisplayed()
					return
				}

			descriptionElem.content = "Iteration ${currentIndex + 1} at ${Date(twoDClasses.created).toLocaleString()}"
			gallery.showIteration(twoDClasses)
		}

		fun clearTwoDClasses() {
			list.clear()
			gallery.clearIterations()
			nav.cleared()
			update()
		}
	}

	override fun close() {

		jobsDock?.close()
		jobsDock = null
		sessionActionsElem = null

		// cleanup the websocket connection
		connector?.disconnect()
		sendSettingsSaved = null

		plotsTab?.close()
	}

	private fun installSessionActions(session: SingleParticleSessionData, layout: JobsDockLayout) {
		val viewport = viewport ?: return
		val barRight = layout.barRight

		val actions = sessionActionsElem?.takeIf { it.parent == barRight } ?: run {
			sessionActionsElem?.parent?.remove(sessionActionsElem!!)
			barRight.getChildren()
				.toList()
				.filter { it.hasCssClass("block-view-actions") }
				.forEach { barRight.remove(it) }
			barRight.div(classes = setOf("block-view-actions")).also { sessionActionsElem = it }
		}
		actions.removeAll()

		val barActions = SessionActionsMenu.build(
			container = actions,
			viewport = viewport,
			session = session,
			onRenamed = { updated ->
				applySessionRenamed(updated as SingleParticleSessionData, layout)
			},
			onClearData = { daemon -> clearDaemonUi(daemon) },
			onFilesDeleted = { jobsMonitor?.clearAllJobs() },
			onDeleted = { SessionsView.go() },
		)
		jobsMonitor?.onRunningChanged = { running ->
			barActions.setRunning(running)
			settingsNotice?.runningChanged(running)
		}
		barActions.setRunning(jobsMonitor?.isSessionRunning() == true)
	}

	private fun applySessionRenamed(updated: SingleParticleSessionData, layout: JobsDockLayout) {
		session = updated
		viewport?.updateFocusJobName(updated.numberedName)
		installSessionActions(updated, layout)
		updateStatistics()
	}

	private fun updateStatistics() {

		val numMicrographs = micrographs.size
		val numParticles = micrographs.sumOf { it.numAutoParticles }

		AppScope.launch {

			val args = pypArgs.get()

			statsElem.removeAll()

			val session = session
				?: return@launch

			val argsValues = session.newestArgs?.values?.toArgValues(args)
			statsElem.div(classes = setOf("job-meta-info-group")) {
				div(classes = setOf("job-meta-info")) {
					content = listOf(
						"Total: ${numMicrographs.formatWithDigitGroupsSeparator()} micrograph(s)",
						"${numParticles.formatWithDigitGroupsSeparator()} particle(s)",
						"Radius: ${argsValues?.detectRad ?: "(unknown)"} A"
					).joinToString(", ")
				}
				add(PypStatsLine(PypStats.fromArgValues(argsValues)))
			}
		}
	}
}
