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
import kotlinx.html.dom.append
import kotlinx.html.option


class ClusterJobLogViewer(
	val clusterJobId: String,
	val name: String,
	val panelBottom: Container? = null,
	/**
	 * When supplied, the logs are shown in-place filling this container (eg, the project area)
	 * instead of as a modal popup dialog.
	 */
	val area: Container? = null,
	/**
	 * The owning block's numbered name (eg, "B3-Particles"), shown in the title bar
	 * alongside the job type so docked logs are easy to tell apart.
	 */
	val blockName: String? = null
) {

	companion object {
		/** The in-area logs overlay, if one is open. */
		private var currentAreaViewer: ClusterJobLogViewer? = null

		/** The log viewer tucked into the bottom bar, if any. Only one may be pinned at a time. */
		private var currentPinnedViewer: ClusterJobLogViewer? = null

		/** Close the in-area logs overlay, if one is open. Pinned logs in the bottom bar are unaffected. */
		fun closeCurrentAreaViewer() {
			currentAreaViewer?.closeViewer()
		}
	}

	private val title =
		if (blockName != null) {
			"Logs for: $blockName · $name"
		} else {
			"Logs for: $name"
		}

	// show the logs either as a modal popup window, or as a panel filling the project area
	private val win: Modal? =
		if (area == null) {
			Modal(
				caption = title,
				escape = true,
				closeButton = true,
				classes = setOf("dashboard-popup", "cluster-job-logs", "max-height-dialog")
			)
		} else {
			null
		}

	private val panel: Div? =
		if (area != null) {
			Div(classes = setOf("cluster-job-logs", "cluster-job-log-panel"))
		} else {
			null
		}

	/** Modal body content, or the in-area panel — the whole logs UI that can be pinned to the bottom bar. */
	private val dockableElem: Div =
		panel ?: Div(classes = setOf("cluster-job-logs", "cluster-job-log-panel", "cluster-job-log-modal"))

	// where loading/error indicators get added
	private val contentElem: Container = win ?: dockableElem

	private val tabs = LazyTabPanel(classes = setOf("tabs"))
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
		if (panelBottom != null) {
			Button("", icon = "fas fa-chevron-down", classes = setOf("pin-button", "btn-primary-chip")).apply {
				title = "Tuck the logs panel to the bottom to keep it visible while working elsewhere."
				onClick {
					pinPanel()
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

	/** Close control on the dockable header; hidden in modals until pinned to the bottom bar. */
	private val dockedCloseButton: Button =
		Button("", icon = "fas fa-times", classes = setOf("close-button", "btn-primary-chip")).apply {
			visible = panel != null
			title = "Close these logs"
			onClick {
				closeViewer()
			}
		}

	private var clusterJobLog: ClusterJobLog? = null
	private var pinned = false

	init {

		(panelBottom as? Div)?.let { makeDockedLogsPanelResizable(it) }

		// layout the UI
		val launchTab = tabs.addTab("Launch") { tab ->
			tab.elem.add(launchElem)
		}
		val streamTab = tabs.addTab("Stream") { tab ->
			tab.elem.add(streamElem)
		}
		logStreamer.onStreamLiveChange = { live ->
			AppScope.launch {
				tabs.setTabLinkClass(streamTab.id, "stream-tab-live", live)
			}
		}
		val logTab = tabs.addTab("Logs") { tab ->
			tab.elem.add(logsElem)
			tab.onActivate = {
				AppScope.launch {
					if (clusterJobLog == null) {
						clusterJobLog = load()
					}
					refreshLogsTab()
				}
			}
		}

		dockableElem.div(classes = setOf("header")) {
			span(this@ClusterJobLogViewer.title, classes = setOf("title"))
			span(classes = setOf("header-actions")) {
				pinButton?.let { add(it) }
				add(unpinButton)
				add(dockedCloseButton)
			}
		}
		dockableElem.add(tabs)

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
		if (replacePinned && panelBottom != null) {
			pinPanel()
		} else {
			showWindow()
		}

		AppScope.launch {
			clusterJobLog = load()
			clusterJobLog?.let { log ->

				// show a default tab depending on the cluster job state
				val showLaunchTab = updateLaunch(log)
				tabs.initWithDefaultTab(if (showLaunchTab) {
					launchTab
				} else if (log.resultType != null) {
					logTab
				} else {
					streamTab
				})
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
		BlockArgsForm.closeCurrent()
		return hadPinned
	}

	/** Reveal the logs, either by showing the modal or attaching the panel to the project area. */
	private fun showWindow() {
		win?.show()
		panel?.let {
			val area = area ?: return@let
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
		if (pinned) {
			panelBottom?.removeCssClass("docked-logs-open")
			panelBottom?.remove(dockableElem)
			dockableElem.removeCssClass("cluster-job-logs-pinned")
			pinned = false
			pinButton?.visible = true
			unpinButton.visible = false
			if (panel == null) {
				dockedCloseButton.visible = false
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
		if (!logStreamer.streamEnded) {
			showLogsPendingMessage()
			return
		}
		if (clusterJobLog?.resultType == null) {
			AppScope.launch {
				clusterJobLog = load()
				clusterJobLog?.let { updateLogs(it) }
			}
			return
		}
		clusterJobLog?.let { updateLogs(it) }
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

	private fun pinPanel() {

		val panelBottom = panelBottom as? Div
			?: return

		currentPinnedViewer?.takeIf { it !== this }?.closeViewer()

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
