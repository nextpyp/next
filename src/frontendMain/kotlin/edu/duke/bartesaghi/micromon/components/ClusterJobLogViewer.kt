package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.pyp.toArgValues
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.form.spinner.SpinnerInput
import io.kvision.html.*
import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
import io.kvision.modal.Modal
import kotlin.js.Date
import js.destroyTouchSpins
import js.destroyOrphanedTouchSpins
import kotlinx.html.dom.append
import kotlinx.html.option


/**
 * Layout chrome for [ClusterJobLogViewer]. Each variant has its own header; Launch / Stream /
 * Complete job output tab bodies are shared.
 */
enum class ClusterJobLogChrome {
	/** Project diagram overlay: session-style tab row with pin/unpin/close (modal popup keeps plain tabs). */
	ProjectOverlay,
	/** Session bottom dock: segmented tabs, job label, and close on the tab row; no title header. */
	SessionDock,
}


class ClusterJobLogViewer(
	val clusterJobId: String,
	val name: String,
	val chrome: ClusterJobLogChrome,
	val panelBottom: Container? = null,
	/**
	 * When supplied with [ClusterJobLogChrome.ProjectOverlay], the logs fill this container
	 * (eg, the project main area) instead of a modal popup.
	 */
	val area: Container? = null,
	/** Block number/name shown in the project overlay tab-row label when known. */
	val blockLabel: String? = null,
	/** Epoch millis when the job started running; appended to the tab-row context label. */
	val startedAtMs: Long? = null,
) {

	private val usesTabBarChrome =
		chrome == ClusterJobLogChrome.SessionDock ||
			(chrome == ClusterJobLogChrome.ProjectOverlay && area != null)

	private val usesSegmentedTabs = usesTabBarChrome

	companion object {
		/** The in-area logs overlay, if one is open. */
		private var currentAreaViewer: ClusterJobLogViewer? = null

		/** The log viewer tucked into the bottom bar, if any. Only one may be pinned at a time. */
		private var currentPinnedViewer: ClusterJobLogViewer? = null

		/** Called when logs are pinned to the block page logs dock. */
		var onPinnedToDock: (() -> Unit)? = null

		/** Called when pinned logs are unpinned or the dock opens/closes. */
		var onDockStateChange: (() -> Unit)? = null

		/** True when a log viewer is pinned in the bottom dock. */
		fun hasPinnedViewer(): Boolean =
			currentPinnedViewer != null

		/** Cluster job id for the pinned viewer, if any. */
		fun pinnedClusterJobId(): String? =
			currentPinnedViewer?.clusterJobId

		/** Close the pinned logs viewer in the bottom dock, if one is open. */
		fun closeCurrentPinnedViewer() {
			currentPinnedViewer?.closeViewer()
		}

		/** Close the in-area logs overlay, if one is open. Pinned logs in the bottom bar are unaffected. */
		fun closeCurrentAreaViewer() {
			currentAreaViewer?.closeViewer()
		}

		/**
		 * Drop a pinned viewer whose dock DOM was removed during a layout rebuild.
		 * Keeps the shared [panelBottom] widget alive for remounting into the new Logs tab.
		 */
		fun prepareDockForLayoutRebuild(panelBottom: Div) {
			val viewer = currentPinnedViewer ?: return
			if ((viewer.panelBottom as? Div) !== panelBottom) {
				return
			}
			viewer.releasePinnedWithoutDom()
			currentPinnedViewer = null
		}
	}

	private val title =
		if (blockLabel != null) {
			"Logs for: $blockLabel · $name"
		} else {
			"Logs for: $name"
		}

	private val panelCssClasses: Set<String> = buildSet {
		add("cluster-job-logs")
		add("cluster-job-log-panel")
		when (chrome) {
			ClusterJobLogChrome.SessionDock -> {
				add("cluster-job-logs-chrome-dock")
				add("cluster-job-logs-chrome-session-dock")
				add("cluster-job-logs-segmented")
			}
			ClusterJobLogChrome.ProjectOverlay -> {
				add("cluster-job-logs-chrome-project")
				if (area != null) {
					add("cluster-job-logs-chrome-dock")
					add("cluster-job-logs-segmented")
				} else {
					add("cluster-job-log-modal")
				}
			}
		}
	}

	// show the logs either as a modal popup window, or as a panel filling the project area
	private val win: Modal? =
		if (chrome == ClusterJobLogChrome.ProjectOverlay && area == null) {
			Modal(
				caption = title,
				escape = true,
				closeButton = true,
				classes = setOf("dashboard-popup", "cluster-job-logs", "cluster-job-logs-popup", "max-height-dialog")
			)
		} else {
			null
		}

	private val panel: Div? =
		if (chrome == ClusterJobLogChrome.ProjectOverlay && area != null) {
			Div(classes = panelCssClasses)
		} else {
			null
		}

	/** Modal body content, or the in-area panel — the whole logs UI that can be pinned to the bottom bar. */
	private val dockableElem: Div = panel ?: Div(classes = panelCssClasses)

	// where loading/error indicators get added
	private val contentElem: Container = win ?: dockableElem

	private val tabs = LazyTabPanel(classes = setOf("tabs"))
	private val logsTabBar = Div(classes = setOf("cluster-job-logs-tab-bar"))
	private val dockContextLabel = Span(
		classes = setOf("cluster-job-logs-dock-label"),
	).apply {
		content = logsDockLabel(chrome, blockLabel, name, startedAtMs)
	}
	private val launchContentElem = Div(classes = setOf("launch-content"))
	private val launchElem = Div(classes = setOf("launch", "log-tab-body")).apply {
		add(launchContentElem)
	}
	private val streamElem = Div(classes = setOf("stream", "log-tab-body"))
	private val logsContentElem = Div(classes = setOf("logs-content"))
	private val logsElem = Div(classes = setOf("logs", "log-tab-body")).apply {
		add(logsContentElem)
	}

	private val logStreamer = LogStreamer(RealTimeC2S.ListenToStreamLog(clusterJobId))
		.apply {
			onEnd = {
				AppScope.launch {
					clusterJobLog = load()
					refreshLogsTab()
				}
			}
			streamElem.add(this)
		}

	private val pinButton: Button? =
		if (chrome == ClusterJobLogChrome.ProjectOverlay && panelBottom != null) {
			Button("", icon = "fas fa-chevron-down", classes = setOf("pin-button", "btn-primary-chip")).apply {
				title = "Tuck the logs panel to the bottom to keep it visible while working elsewhere."
				onClick {
					pinToProjectBottomBar()
				}
			}
		} else {
			null
		}

	private val unpinButton =
		Button("", icon = "fas fa-chevron-up", classes = setOf("unpin-button", "btn-primary-chip")).apply {
			visible = false
			title = "Untuck the logs panel back to the project area."
			onClick {
				unpinPanel()
			}
		}

	/** Close control on the classic project-area header; hidden in modals until pinned to the bottom bar. */
	private val dockedCloseButton: Button =
		Button("", icon = "fas fa-times", classes = setOf("close-button", "btn-primary-chip")).apply {
			visible = panel != null
			title = "Close these logs"
			onClick {
				closeViewer()
			}
		}

	/**
	 * Maximize / restore controls for the bottom logs dock. Only meaningful for the always-pinned
	 * session dock, where they toggle the dock between its normal height and the full available height.
	 * Mirrors the pin/unpin control pattern: two chevron chips that swap visibility.
	 */
	private var maximized = false
	private val maximizeButton: Button? =
		if (chrome == ClusterJobLogChrome.SessionDock) {
			Button("", icon = "fas fa-chevron-up", classes = setOf("maximize-button", "btn-primary-chip")).apply {
				title = "Maximize the logs panel to fill the available space."
				onClick {
					setMaximized(true)
				}
			}
		} else {
			null
		}
	private val restoreButton: Button? =
		if (chrome == ClusterJobLogChrome.SessionDock) {
			Button("", icon = "fas fa-chevron-down", classes = setOf("restore-button", "btn-primary-chip")).apply {
				visible = false
				title = "Restore the logs panel to its docked size."
				onClick {
					setMaximized(false)
				}
			}
		} else {
			null
		}

	/** Close control on the tab row (session dock and project in-area overlay). */
	private val tabRowCloseButton: Button? =
		if (chrome == ClusterJobLogChrome.SessionDock || (chrome == ClusterJobLogChrome.ProjectOverlay && area != null)) {
			Button("", icon = "fas fa-times", classes = setOf("close-button", "btn-primary-chip", "cluster-job-logs-close")).apply {
				title = "Close these logs"
				onClick {
					closeViewer()
				}
			}
		} else {
			null
		}

	private val dockTabRowEnd = Div(classes = setOf("cluster-job-logs-dock-row-end")).apply {
		div(classes = setOf("cluster-job-logs-dock-actions")) {
			if (chrome == ClusterJobLogChrome.ProjectOverlay && area != null) {
				pinButton?.let { add(it) }
				add(unpinButton)
			}
			maximizeButton?.let { add(it) }
			restoreButton?.let { add(it) }
			tabRowCloseButton?.let { add(it) }
		}
	}

	private var clusterJobLog: ClusterJobLog? = null
	private var pinned = false

	init {

		(panelBottom as? Div)?.let { makeDockedLogsPanelResizable(it) }

		val logTabs = buildSharedTabs()
		val launchTab = logTabs.launch
		val streamTab = logTabs.stream
		val logTab = logTabs.logs

		mountChrome()

		if (win != null) {

			win.add(dockableElem)

			// wire up events
			win.onEvent {

				// make sure to cleanly close the websocket connection when we close the popup
				hideBsModal = {
					if (!pinned) {
						closeViewer()
					}
				}
			}

		}

		val replacePinned = dismissOtherViewers()

		// Opening the logs may leave a Parameters form mounted (eg, a session's Parameters tab or
		// the block page inline form). KVision doesn't run TouchSpin's teardown, so sweep away any
		// orphaned ▲/▼ button artifacts before the logs take over the view.
		destroyOrphanedTouchSpins()

		when (chrome) {
			ClusterJobLogChrome.SessionDock -> pinPanel(notifyTabSwitch = false)
			ClusterJobLogChrome.ProjectOverlay -> openProjectLogsWithSavedLayout(replacePinned)
		}

		AppScope.launch {
			clusterJobLog = load()
			val log = clusterJobLog
			if (log != null) {
				val showLaunchTab = updateLaunch(log)
				val savedTab =
					if (usesSegmentedTabs) {
						Storage.clusterJobLogTabIndex?.let { id: Int ->
							listOf(launchTab, streamTab, logTab).find { it.id == id }
						}
					} else {
						null
					}
				val defaultTab = if (showLaunchTab) {
					launchTab
				} else if (log.resultType != null) {
					logTab
				} else {
					streamTab
				}
				tabs.initWithDefaultTab(savedTab ?: defaultTab, sync = true)
			} else {
				tabs.initWithDefaultTab(sync = true)
			}
		}
	}

	/**
	 * Close any other open log viewer. Returns true when a pinned viewer was replaced,
	 * so the new one should take over the bottom dock.
	 */
	private fun dismissOtherViewers(): Boolean {
		val hadPinned = currentPinnedViewer != null && currentPinnedViewer !== this
		currentPinnedViewer?.takeIf { it !== this }?.closeViewer()
		currentAreaViewer?.takeIf { it !== this }?.closeViewer()
		BlockArgsForm.closeOverlay()
		return hadPinned
	}

	/** Reveal the logs, either by showing the modal or attaching the panel to the project area. */
	private fun showWindow() {
		win?.show()
		panel?.let {
			val area = area ?: return@let
			area.destroyTouchSpins()
			currentAreaViewer = this
			area.add(dockableElem)
		}
	}

	/** Hide the logs, either by hiding the modal or detaching the panel from the project area. */
	private fun hideWindow() {
		win?.hide()
		panel?.let { area?.remove(dockableElem) }
	}

	/** Close the logs UI: tear down the websocket connection and remove the panel. */
	private fun closeViewer() {
		if (usesProjectLogsDock()) {
			saveLogsLayoutPreference(expanded = !pinned)
		}
		if (pinned) {
			panelBottom?.removeCssClass("docked-logs-open")
			panelBottom?.removeCssClass("docked-logs-maximized")
			panelBottom?.remove(dockableElem)
			dockableElem.removeCssClass("cluster-job-logs-pinned")
			maximized = false
			pinned = false
			if (chrome == ClusterJobLogChrome.ProjectOverlay) {
				pinButton?.visible = true
				unpinButton.visible = false
				if (panel == null) {
					dockedCloseButton.visible = false
				}
			}
		}
		close()
		hideWindow()
		if (currentAreaViewer === this) {
			currentAreaViewer = null
		}
		if (currentPinnedViewer === this) {
			currentPinnedViewer = null
		}
	}

	private suspend fun load(): ClusterJobLog? {

		// load initial info from the server
		val loading = contentElem.loading("Loading logs ...")
		try {
			return Services.clusterJobs.log(clusterJobId)
		} catch (t: Throwable) {
			contentElem.errorMessage(t)
			return null
		} finally {
			contentElem.remove(loading)
		}
	}

	private fun updateLaunch(clusterJobLog: ClusterJobLog): Boolean {

		// show the launch tab by default, since that's where the launch errors will be
		var showLaunchTab = true

		launchContentElem.removeAll()

		// show the launch info
		launchContentElem.h1("Launch Info")
		if (clusterJobLog.submitFailure != null) {

			launchContentElem.h2("Success:")
			launchContentElem.div(classes = setOf("section")) {
				content = "No"
			}
			launchContentElem.h2("Reason:")
			launchContentElem.div(classes = setOf("section")) {
				tag(TAG.PRE) {
					content = clusterJobLog.submitFailure
				}
			}

		} else if (clusterJobLog.launchResult != null) {

			launchContentElem.h2("Success:")
			launchContentElem.div(classes = setOf("section")) {
				content =
					if (clusterJobLog.launchResult.success) {
						// launch worked! show something else instead
						showLaunchTab = false
						"Yes"
					} else {
						"No"
					}
			}
			launchContentElem.h2("Command")
			launchContentElem.div(classes = setOf("commands", "section")) {
				content = clusterJobLog.launchResult.command ?: "(no launch command)"
			}
			launchContentElem.h2("Console Output")
			launchContentElem.div(classes = setOf("commands", "section")) {
				val log = clusterJobLog.launchResult.out
					.takeIf { it.isNotBlank() }
				if (log != null) {
					add(LogView.fromText(log))
				} else {
					span("(none)", classes = setOf("empty"))
				}
			}

		}
		
		// show waiting info, if any
		// NOTE: Always show waiting info, even if the job has launched (from the website),
		//       because the job could still be waiting inside the job scheduler (eg, SLURM).
		launchContentElem.h1("Waiting")
		val elem = launchContentElem.div()
		val loading = elem.loading("Checking ...")
		AppScope.launch {

			val reason = try {
				Services.clusterJobs.waitingReason(clusterJobId)
			} catch (t: Throwable) {
				launchContentElem.errorMessage(t)
				return@launch
			} finally {
				elem.remove(loading)
			}

			elem.content = reason
		}

		// show the commands
		launchContentElem.h1("Representative command").apply {
			title = "Cluster jobs may have many different commands. Shown here is one such command, as an example."
		}
		launchContentElem.div(classes = setOf("commands")) {
			content = clusterJobLog.representativeCommand
		}

		// show the params, if any
		launchContentElem.h1("Parameters")
		launchContentElem.div(classes = setOf("params")) {
			val params = clusterJobLog.commandParams
				?.takeIf { it.isNotBlank() }
			if (params != null) {

				// load the args for this job
				val paramsLoading = loading()
				AppScope.launch {
					val args = try {
						Args.fromJson(Services.jobs.getAllArgs())
					} finally {
						remove(paramsLoading)
					}

					// render the arg values
					table {
						for ((arg, value) in params.toArgValues(args).entries) {
							if (value == null) {
								continue
							}
							tr {
								td(arg.fullId, classes = setOf("name"))
								td(":")
								td(value.toString(), classes = setOf("value"))
							}
						}
					}
				}
			} else {
				content = "(none)"
			}
		}

		// show the full launch script
		launchContentElem.h1("Script")
		launchContentElem.div(classes = setOf("script")) {

			// show the chosen template, if any
			div("Template: ${clusterJobLog.template ?: "(none)"}")

			// show the launch script
			if (clusterJobLog.launchScript != null) {
				add(ScriptView.fromText(clusterJobLog.launchScript))
			} else {
				content = "(none)"
			}
		}

		return showLaunchTab
	}

	private fun resultGlyph(
		resultType: ClusterJobResultType?,
		exitCode: Int?,
	): Span =
		clusterJobResultGlyph(resultType, exitCode)

	private fun updateResultGlyph(
		glyph: Span,
		resultType: ClusterJobResultType?,
		exitCode: Int?,
	) {
		updateClusterJobResultGlyph(glyph, resultType, exitCode)
	}

	private fun showLogsPendingMessage() {
		logsContentElem.removeAll()
		logsContentElem.div(classes = setOf("logs-pending", "empty")) {
			content =
				"Logs will become available once the job finishes running. " +
				"Use the Stream tab to follow output live."
		}
	}

	private fun refreshLogsTab() {
		val log = clusterJobLog
		if (log == null) {
			showLogsPendingMessage()
			return
		}

		// Still running with nothing to show from the log API yet — stream tab has live output.
		val hasStaticLog = log.log != null || log.arraySize != null
		if (log.resultType == null && !hasStaticLog && !logStreamer.streamEnded) {
			showLogsPendingMessage()
			return
		}

		updateLogs(log)
	}

	private fun loadArrayLog(
		logView: LogView,
		arrayId: Int,
		resultGlyphElem: Span,
	) {
		AppScope.launch {
			val loading = logView.loading("Loading log ...")
			try {
				val arrayLog = Services.clusterJobs.arrayLog(clusterJobId, arrayId)
				logView.setLog(arrayLog.log)
				updateResultGlyph(resultGlyphElem, arrayLog.resultType, arrayLog.exitCode)
			} catch (t: Throwable) {
				logView.errorMessage(t)
			} finally {
				logView.remove(loading)
			}
		}
	}

	private fun updateLogs(clusterJobLog: ClusterJobLog) {
		logsContentElem.removeAll()

		if (clusterJobLog.arraySize == null) {
			val logView = LogView().apply {
				setLog(clusterJobLog.log)
			}
			logView.addTrailingControl(
				resultGlyph(clusterJobLog.resultType, clusterJobLog.exitCode)
			)
			logsContentElem.add(logView)
		} else {
			val logView = LogView()
			val arrayIdControl = Span(classes = setOf("array-id-control"))
			val resultGlyphElem = Span(classes = setOf("array-log-result"))
			val idPickerSlot = Span(classes = setOf("array-id-picker"))
			val totalLabel = Span(classes = setOf("array-id-total"))
			val arrayIdSpinner = SpinnerInput(
				value = 1,
				min = 1,
				max = clusterJobLog.arraySize
			)
			val failedArrayIdDropdown = LogArrayIdDropdown(
				clusterJobLog.failedArrayIds,
				clusterJobLog.failedArrayIds.firstOrNull(),
			)
			val failuresMsg = when (val num = clusterJobLog.failedArrayIds.size) {
				0 -> "no failures"
				1 -> "$num failure"
				else -> "$num failures"
			}
			val showOnlyFailuresPill = LogFilterPill(
				value = false,
				label = "Failed only",
				title = "Show only failed jobs ($failuresMsg)",
			).apply {
				enabled = clusterJobLog.failedArrayIds.isNotEmpty()
			}

			fun loadSelectedArrayLog() {
				val arrayId: Int? =
					if (showOnlyFailuresPill.value) {
						failedArrayIdDropdown.value
					} else {
						arrayIdSpinner.value?.toInt()
					}
				if (arrayId != null) {
					loadArrayLog(logView, arrayId, resultGlyphElem)
				}
			}

			fun updateVisibility() {
				idPickerSlot.removeAll()
				if (showOnlyFailuresPill.value) {
					idPickerSlot.add(failedArrayIdDropdown)
					totalLabel.content = "of ${clusterJobLog.failedArrayIds.size}"
					loadSelectedArrayLog()
				} else {
					idPickerSlot.add(arrayIdSpinner)
					totalLabel.content = "of ${clusterJobLog.arraySize}"
				}
			}

			arrayIdControl.apply {
				add(showOnlyFailuresPill)
				add(resultGlyphElem)
				add(idPickerSlot)
				add(totalLabel)
			}

			logView.addTrailingControl(arrayIdControl)

			arrayIdSpinner.onEvent {
				change = { loadSelectedArrayLog() }
			}
			failedArrayIdDropdown.onChange = { loadSelectedArrayLog() }
			showOnlyFailuresPill.onChange = { updateVisibility() }

			logsContentElem.add(logView)
			updateVisibility()
			loadArrayLog(logView, 1, resultGlyphElem)
		}
	}

	private fun close() {
		logStreamer.close()
	}

	/** Tear down streaming state without touching DOM nodes (after a layout rebuild). */
	private fun releasePinnedWithoutDom() {
		if (pinned) {
			(panelBottom as? Div)?.let { pb ->
				pb.removeCssClass("docked-logs-open")
				pb.removeCssClass("docked-logs-maximized")
				pb.remove(dockableElem)
				dockableElem.removeCssClass("cluster-job-logs-pinned")
			}
		}
		maximized = false
		pinned = false
		close()
	}

	private fun pinPanel(notifyTabSwitch: Boolean = true) {

		val panelBottom = panelBottom as? Div
			?: return

		currentPinnedViewer?.takeIf { it !== this }?.closeViewer()

		pinned = true
		hideWindow()

		dockableElem.parent?.remove(dockableElem)
		dockableElem.addCssClass("cluster-job-logs-pinned")
		ensureDockedLogsPanelHeight(panelBottom)
		panelBottom.addCssClass("docked-logs-open")
		panelBottom.add(dockableElem)
		currentPinnedViewer = this

		if (currentAreaViewer === this) {
			currentAreaViewer = null
		}

		if (logStreamer.autoScroll.value) {
			logStreamer.scrollToBottom()
		}

		tabs.reapplyTabLinkClasses()
		if (notifyTabSwitch) {
			onPinnedToDock?.invoke()
		}
		onDockStateChange?.invoke()
	}

	private fun usesProjectLogsDock(): Boolean =
		chrome == ClusterJobLogChrome.ProjectOverlay && panelBottom != null && area != null

	private fun saveLogsLayoutPreference(expanded: Boolean) {
		if (usesProjectLogsDock()) {
			Storage.clusterJobLogsExpanded = expanded
		}
	}

	/** Open project/block logs using the saved layout, defaulting to the bottom dock. */
	private fun openProjectLogsWithSavedLayout(replacePinned: Boolean) {
		when {
			panelBottom == null -> showWindow()
			replacePinned -> pinToProjectBottomBar()
			Storage.clusterJobLogsExpanded == true -> showWindow()
			else -> pinToProjectBottomBar()
		}
	}

	/** Tuck the classic project-area logs panel into the bottom bar. */
	private fun pinToProjectBottomBar() {

		val panelBottom = panelBottom as? Div
			?: return

		currentPinnedViewer?.takeIf { it !== this }?.closeViewer()

		saveLogsLayoutPreference(expanded = false)
		pinned = true
		hideWindow()
		pinButton?.visible = false
		unpinButton.visible = true
		if (panel == null) {
			dockedCloseButton.visible = true
		}

		dockableElem.parent?.remove(dockableElem)
		dockableElem.addCssClass("cluster-job-logs-pinned")
		ensureDockedLogsPanelHeight(panelBottom)
		panelBottom.addCssClass("docked-logs-open")
		panelBottom.add(dockableElem)
		currentPinnedViewer = this

		if (currentAreaViewer === this) {
			currentAreaViewer = null
		}

		if (logStreamer.autoScroll.value) {
			logStreamer.scrollToBottom()
		}

		tabs.reapplyTabLinkClasses()
	}

	private fun unpinPanel() {

		val panelBottom = panelBottom as? Div
			?: return

		saveLogsLayoutPreference(expanded = true)
		pinned = false
		panelBottom.removeCssClass("docked-logs-open")
		panelBottom.remove(dockableElem)
		dockableElem.removeCssClass("cluster-job-logs-pinned")
		pinButton?.visible = true
		unpinButton.visible = false
		if (panel == null) {
			dockedCloseButton.visible = false
		}
		if (currentPinnedViewer === this) {
			currentPinnedViewer = null
		}

		if (win != null) {
			win.add(dockableElem)
			win.show()
		} else {
			showWindow()
		}

		if (logStreamer.autoScroll.value) {
			logStreamer.scrollToBottom()
		}

		tabs.reapplyTabLinkClasses()
	}

	private data class LogTabHandles(
		val launch: LazyTabPanel.LazyTab,
		val stream: LazyTabPanel.LazyTab,
		val logs: LazyTabPanel.LazyTab,
	)

	/** Shared Launch / Stream / Complete job output tabs; only chrome and tab styling differ. */
	private fun buildSharedTabs(): LogTabHandles {
		val launchTab =
			if (usesSegmentedTabs) {
				tabs.addTab("Launch", icon = "fas fa-rocket") { tab ->
					tab.elem.add(launchElem)
				}
			} else {
				tabs.addTab("Launch") { tab ->
					tab.elem.add(launchElem)
				}
			}
		val streamTab =
			if (usesSegmentedTabs) {
				tabs.addTab("Stream", icon = "fas fa-broadcast-tower") { tab ->
					tab.elem.add(streamElem)
				}
			} else {
				tabs.addTab("Stream") { tab ->
					tab.elem.add(streamElem)
				}
			}
		logStreamer.onStreamLiveChange = { live ->
			AppScope.launch {
				tabs.setTabLinkClass(streamTab.id, "stream-tab-live", live)
			}
		}
		val logTab =
			if (usesSegmentedTabs) {
				tabs.addTab("Full job output", icon = "fas fa-file-alt") { tab ->
					tab.elem.add(logsElem)
					tab.onActivate = {
						activateLogsTab()
					}
				}
			} else {
				tabs.addTab("Logs") { tab ->
					tab.elem.add(logsElem)
					tab.onActivate = {
						activateLogsTab()
					}
				}
			}
		if (usesSegmentedTabs) {
			tabs.persistence = Storage::clusterJobLogTabIndex
			Storage.clusterJobLogTabIndex?.let { id ->
				tabs.presetActiveTab(id)
			}
		}
		return LogTabHandles(launchTab, streamTab, logTab)
	}

	private fun activateLogsTab() {
		AppScope.launch {
			// Reload while the job is still running so partial/array logs from the API are available
			// without waiting for the live stream to finish (or for another job's stream to end).
			if (clusterJobLog == null || clusterJobLog?.resultType == null) {
				clusterJobLog = load()
			}
			refreshLogsTab()
		}
	}

	private fun mountChrome() {
		when {
			usesTabBarChrome -> mountTabBarChrome()
			chrome == ClusterJobLogChrome.ProjectOverlay -> mountModalChrome()
		}
	}

	/** Segmented tab row: context label on the left, tabs and trailing actions on the right. */
	private fun mountTabBarChrome() {
		logsTabBar.add(dockContextLabel)
		logsTabBar.add(tabs)
		logsTabBar.add(dockTabRowEnd)
		dockableElem.add(logsTabBar)
	}

	private fun setMaximized(value: Boolean) {
		val panelBottom = panelBottom as? Div
			?: return
		maximized = value
		if (value) {
			// The overlay fill is driven by CSS (.docked-logs-maximized); no inline height needed.
			panelBottom.addCssClass("docked-logs-maximized")
		} else {
			panelBottom.removeCssClass("docked-logs-maximized")
			ensureDockedLogsPanelHeight(panelBottom)
		}
		maximizeButton?.visible = !value
		restoreButton?.visible = value
	}

	/** Modal popup: caption carries the title; pin/unpin in a compact header when tucking is available. */
	private fun mountModalChrome() {
		if (panelBottom != null) {
			dockableElem.div(classes = setOf("header")) {
				span(classes = setOf("title"))
				span(classes = setOf("header-actions")) {
					pinButton?.let { add(it) }
					add(unpinButton)
					add(dockedCloseButton)
				}
			}
		}
		dockableElem.add(tabs)
	}

}

private fun logsForJobDockLabel(jobName: String, startedAtMs: Long?): String {
	val timestamp = startedAtMs?.let { Date(it).toLocaleString() }
	return if (timestamp != null) {
		"Logs for $jobName started on $timestamp"
	} else {
		"Logs for $jobName"
	}
}

private fun logsDockLabel(
	chrome: ClusterJobLogChrome,
	blockLabel: String?,
	clusterJobName: String,
	startedAtMs: Long? = null,
): String =
	when (chrome) {
		ClusterJobLogChrome.SessionDock -> logsForJobDockLabel(clusterJobName, startedAtMs)
		ClusterJobLogChrome.ProjectOverlay -> {
			val jobName =
				if (blockLabel != null) {
					"$blockLabel - $clusterJobName"
				} else {
					clusterJobName
				}
			logsForJobDockLabel(jobName, startedAtMs)
		}
	}

internal fun clusterJobResultGlyph(
	resultType: ClusterJobResultType?,
	exitCode: Int?,
): Span =
	Span(classes = setOf("array-log-result")).also {
		updateClusterJobResultGlyph(it, resultType, exitCode)
	}

internal fun updateClusterJobResultGlyph(
	glyph: Span,
	resultType: ClusterJobResultType?,
	exitCode: Int?,
) {
	glyph.removeAll()
	val icon = when (resultType) {
		ClusterJobResultType.Success -> "fas fa-check-circle"
		ClusterJobResultType.Failure -> "fas fa-exclamation-triangle"
		ClusterJobResultType.Canceled -> "fas fa-ban"
		null -> null
	}
	if (icon != null) {
		glyph.iconStyled(icon, classes = setOf("icon"))
		glyph.title = buildString {
			append(resultType?.name ?: "Unknown")
			exitCode?.let { append(" (exit $it)") }
		}
	}
}
