package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.ArgsForm
import edu.duke.bartesaghi.micromon.components.forms.enabled
import edu.duke.bartesaghi.micromon.pyp.MicromonArgs
import edu.duke.bartesaghi.micromon.pyp.toArgValues
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticleSessionView
import edu.duke.bartesaghi.micromon.views.TomographySessionView
import io.kvision.core.Component
import io.kvision.core.Container
import io.kvision.core.StringPair
import io.kvision.core.onEvent
import io.kvision.form.check.radioGroup
import io.kvision.form.select.select
import io.kvision.html.*
import io.kvision.modal.Modal
import io.kvision.toast.Toast
import io.kvision.utils.perc
import js.getHTMLElement
import js.plotly.Config
import js.plotly.Data
import js.plotly.Font
import js.plotly.Layout
import js.plotly.LayoutAxis
import js.plotly.Margin
import js.plotly.Plot
import js.plotly.PlotMarker
import js.plotly.Plots
import js.plotly.Shape
import js.plotly.ShapeLine
import js.plotly.plot
import kotlinext.js.jsObject
import kotlinx.browser.localStorage
import kotlinx.browser.window
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlin.js.Date
import kotlin.math.min
import kotlin.reflect.KClass


class SessionOps(val session: SessionData?, val panelBottom: Container? = null, val logArea: Container? = null) {

	val filesystemMonitor = SessionFilesystemMonitor()
	val transferMonitor = SessionTransferMonitor()
	val speedsMonitor = SessionSpeedsMonitor(session)
	val exportsMonitor = SessionExportsMonitor(session, panelBottom, logArea)

	init {
		transferMonitor.onTransferFinished = { speedsMonitor.transferFinished() }
		transferMonitor.onTransferSpeedSample = { gbps -> speedsMonitor.addSample(gbps) }
	}

	fun init(@Suppress("UNUSED_PARAMETER") msg: RealTimeS2C.SessionStatus) {
		if (session != null) {
			speedsMonitor.update()
		}
	}

	fun show(elem: Container) {

		if (session == null) {
			filesystemMonitor.showEmpty("No storage information yet")
			transferMonitor.showEmpty("No files are currently transferring")
		}

		elem.addCssClass("ops")

		// two-column dashboard: Storage and Exports stack in the left column; Transfer
		// Speeds and File Transfers stack in the right column. The File Transfers card
		// (whose height changes as transfers start/finish) is kept at the bottom of its
		// column so it never pushes the other cards around while data is streaming.
		elem.div(classes = setOf("ops-grid")) {

			div(classes = setOf("ops-col", "ops-col-left")) {

				opsCard(
					icon = "fas fa-hdd",
					title = "Storage",
					subtitle = "Capacity and usage of the session's filesystems",
				) {
					add(filesystemMonitor)
				}

				opsCard(
					icon = "fas fa-file-export",
					title = "Exports",
					subtitle = "Export session data for downstream processing",
				) {
					add(exportsMonitor)
				}
			}

			div(classes = setOf("ops-col", "ops-col-right")) {

				opsCard(
					icon = "fas fa-chart-line",
					title = "Transfer Speeds",
					subtitle = "Data-transfer throughput",
					bodyClasses = setOf("ops-card-body-speeds"),
				) {
					add(speedsMonitor)
				}

				opsCard(
					icon = "fas fa-exchange-alt",
					title = "File Transfers",
					subtitle = "Files currently being copied into the session",
					bodyClasses = setOf("ops-card-body-scroll"),
				) {
					add(transferMonitor)
				}
			}
		}
	}

	fun export(request: SessionExportRequest) {

		val display = request.display()

		val win = Modal(
			caption = "Export ${display.name}: ${display.detail}",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "transfer-form-popup")
		)

		win.add(display.elem)

		// add slurm settings
		win.h2("SLURM Parameters")
		val slurmForm = ArgsForm(MicromonArgs.args, emptyList(), true)
			.also { win.add(it) }

		val exportButton = Button("Export", icon = "fas fa-file-export")
		exportButton.onClick {

			if (!display.validate()) {
				return@onClick
			}

			// TODO: do we need to collect additional args here? eg
			// request.args = display.collectArgs()

			// collect the SLURM arg values
			val slurmValues = slurmForm.value ?: ""

			// show a success view in the popup
			win.removeAll()
			win.removeAllButtons()
			win.h2("Export started")
			win.div("The export has started. You can track progress and view the results on the Data I/O tab.")
			win.addButton(Button("Ok").apply {
				onClick { win.hide() }
			})

			val sessionId = session?.sessionId ?: run {
				Toast.error("Save the session before exporting")
				return@onClick
			}

			AppScope.launch {
				Services.sessions.export(sessionId, request.serialize(), slurmValues)
			}
		}
		win.addButton(exportButton)

		win.show()
	}
}


/** Builds a titled card (icon + heading + subtitle) that wraps a Data I/O monitor. */
private fun Container.opsCard(
	icon: String,
	title: String,
	subtitle: String,
	bodyClasses: Set<String> = emptySet(),
	body: Container.() -> Unit,
) {
	div(classes = setOf("ops-card")) {
		div(classes = setOf("ops-card-header")) {
			div(classes = setOf("ops-card-icon")) {
				iconStyled(icon)
			}
			div(classes = setOf("ops-card-heading")) {
				div(title, classes = setOf("ops-card-title"))
				div(subtitle, classes = setOf("ops-card-subtitle"))
			}
		}
		div(classes = setOf("ops-card-body") + bodyClasses) {
			body()
		}
	}
}


private const val SESSION_PAGE_RUN_BTN_STOP_CLASS = "block-page-run-btn-stop"

/** Status-bar Start/Cancel plus Daemons-panel pills for session daemons. */
class SessionDaemonControls(
	private val session: SessionData?,
	private val onClear: (SessionDaemon) -> Unit = {},
	var onRunningChanged: (Boolean) -> Unit = {},
	/** Called after a daemon was asked to restart with the saved parameters. */
	private val onRestart: (SessionDaemon) -> Unit = {},
	/** Called when the server says a daemon is gone, but the message that it finished never arrived here. */
	private val onDaemonGone: (SessionDaemon) -> Unit = {},
) {

	private val canWrite = session?.let { SessionPermission.Write in it.permissions } ?: true

	private val runningDaemons = mutableSetOf<SessionDaemon>()

	/** Daemons a stop was requested for but that have not yet reported finished. */
	private val stoppingDaemons = mutableSetOf<SessionDaemon>()

	private var canceling = false

	private var cancelWatch: Job? = null

	private var runButtonHost: Div? = null

	private var argsValid: Boolean? = null

	private val statusBarButton = Button(
		"Start",
		icon = "fas fa-play",
		classes = setOf("block-action-btn", "block-page-run-btn"),
	).apply {
		enabled = false
		onEvent { mousedown = { it.stopPropagation() } }
		onClick {
			it.stopPropagation()
			if (hasRunningDaemons || canceling) {
				confirmCancel()
			} else {
				startDaemon(SessionDaemon.mainDaemon())
			}
		}
	}

	private val stopButtons = SessionDaemon.values().associateWith { daemon ->
		daemonButton("Stop", classes = setOf("stop")).apply {
			enabled = false
			if (daemon.isMainDaemon) {
				visible = false
			}
			onClick { confirmStopDaemon(daemon) }
		}
	}

	private val restartButtons = SessionDaemon.subDaemons().associateWith { daemon ->
		daemonButton("Restart", classes = setOf("restart")).apply {
			enabled = false
			onClick { confirmRestartDaemon(daemon) }
		}
	}

	private val clearButtons = SessionDaemon.subDaemons().associateWith { daemon ->
		daemonButton("Clear", classes = setOf("clear")).apply {
			enabled = false
			onClick { confirmClearDaemon(daemon) }
		}
	}

	private val controlsByDaemon = SessionDaemon.values().associateWith { daemon ->
		Div(classes = setOf("session-daemon-controls")).apply {
			onClick { e -> e.stopPropagation() }
			if (!canWrite) {
				return@apply
			}
			if (daemon.isMainDaemon) {
				add(stopButtons.getValue(daemon))
			} else {
				add(restartButtons.getValue(daemon))
				add(clearButtons.getValue(daemon))
				add(stopButtons.getValue(daemon))
			}
		}
	}

	val isSessionRunning: Boolean
		get() = hasRunningDaemons

	private val hasRunningDaemons: Boolean
		get() = runningDaemons.isNotEmpty()

	fun controlsFor(daemon: SessionDaemon): Div =
		controlsByDaemon.getValue(daemon)

	fun mountRunButton(host: Div) {
		runButtonHost = host
		host.removeAll()
		if (session == null) {
			host.visible = false
			return
		}
		host.add(statusBarButton)
		host.visible = true
		refreshArgsValid()
		updateStatusBarButton()
	}

	fun init(msg: RealTimeS2C.SessionStatus) {
		runningDaemons.clear()
		stoppingDaemons.clear()
		canceling = false
		for (daemon in SessionDaemon.values()) {
			if (msg.isRunning(daemon)) {
				runningDaemons.add(daemon)
			} else if (msg.isCanceling(daemon)) {
				// Asked to cancel, but not known to have ended yet, so its job may still be alive.
				// Keep showing the cancel as underway, rather than offering to start the session again.
				runningDaemons.add(daemon)
				stoppingDaemons.add(daemon)
				canceling = true
			}
		}
		refreshArgsValid()
		updateControls()
		if (canceling) {
			watchCancel()
		}
	}

	fun daemonStarted(msg: RealTimeS2C.SessionDaemonStarted) {
		stoppingDaemons.remove(msg.daemon)
		runningDaemons.add(msg.daemon)
		updateControls()
	}

	fun daemonFinished(msg: RealTimeS2C.SessionDaemonFinished) {
		stoppingDaemons.remove(msg.daemon)
		runningDaemons.remove(msg.daemon)
		if (!hasRunningDaemons) {
			canceling = false
		}
		updateControls()
	}

	private fun updateControls() {
		updateSubDaemonButtons()
		updateFileTransferPill()
		updateStatusBarButton()
		onRunningChanged(hasRunningDaemons)
	}

	private fun updateSubDaemonButtons() {
		for (daemon in SessionDaemon.subDaemons()) {
			val running = daemon in runningDaemons
			val stopping = daemon in stoppingDaemons || canceling
			restartButtons.getValue(daemon).enabled = canWrite && running && !stopping
			clearButtons.getValue(daemon).enabled = canWrite && running && !stopping
			stopButtons.getValue(daemon).enabled = canWrite && running && !stopping
		}
	}

	private fun updateFileTransferPill() {
		val main = SessionDaemon.mainDaemon()
		val pill = stopButtons.getValue(main)
		val running = main in runningDaemons
		val stopping = main in stoppingDaemons
		val show = canWrite && (running || stopping)
		pill.visible = show
		pill.enabled = show
		pill.text = "Stop"
		if (stopping) {
			pill.title = "Click to send the stop signal again"
		} else {
			pill.title = "Stop file transfer"
		}
	}

	private fun updateStatusBarButton() {
		val host = runButtonHost
		if (session == null) {
			host?.visible = false
			return
		}
		host?.visible = true

		if (hasRunningDaemons || canceling) {
			val stopping = canceling
			statusBarButton.text = if (stopping) "Canceling…" else "Cancel"
			statusBarButton.icon = "fas fa-ban"
			statusBarButton.addCssClass(SESSION_PAGE_RUN_BTN_STOP_CLASS)
			statusBarButton.enabled = canWrite
			statusBarButton.title = if (stopping) {
				"Click to send the cancel signal again"
			} else {
				"Cancel this session"
			}
			return
		}

		statusBarButton.text = "Start"
		statusBarButton.icon = "fas fa-play"
		statusBarButton.removeCssClass(SESSION_PAGE_RUN_BTN_STOP_CLASS)
		val valid = argsValid == true
		statusBarButton.enabled = canWrite && valid
		statusBarButton.title = when {
			!canWrite -> "Start this session"
			argsValid == null -> "Loading parameters..."
			!valid -> "Can't start session, missing some required arguments"
			else -> "Start this session"
		}
	}

	private fun refreshArgsValid() {
		val session = session ?: return
		AppScope.launch {
			val args = try {
				when (session) {
					is SingleParticleSessionData -> SingleParticleSessionView.pypArgs.get()
					is TomographySessionData -> TomographySessionView.pypArgs.get()
				}
			} catch (t: Throwable) {
				argsValid = false
				updateStatusBarButton()
				return@launch
			}
			val argValues = session.newestArgs?.values?.toArgValues(args)
			argsValid = argValues != null && args.args.none { arg ->
				arg.isActivelyRequiredInSession(argValues) && argValues[arg] == null
			}
			updateStatusBarButton()
		}
	}

	private fun daemonButton(label: String, classes: Set<String> = emptySet()): Button =
		Button(label, classes = setOf("jobs-action-btn") + classes)

	private fun sessionIdOrWarn(): String? {
		val sessionId = session?.sessionId
		if (sessionId == null) {
			Toast.error("Save the session before managing daemons")
		}
		return sessionId
	}

	private fun confirmCancel() {
		val sessionName = session?.numberedName ?: "this session"
		confirmAction(
			caption = "Cancel $sessionName?",
			question = "Cancel every running cluster job for $sessionName, including its daemons and processing jobs? Completed results and raw data are kept.",
			confirmLabel = "Cancel session",
			cancelLabel = "Keep running",
			confirmStyle = ButtonStyle.DANGER,
		) {
			cancel()
		}
	}

	private fun confirmRestartDaemon(daemon: SessionDaemon) {
		confirmAction(
			caption = "Restart ${daemon.label}?",
			question = "Reload the session's saved parameters and restart the ${daemon.label} daemon's work? Existing session data is kept.",
			confirmLabel = "Restart daemon",
			cancelLabel = "Keep running",
		) {
			restartDaemon(daemon)
		}
	}

	private fun confirmClearDaemon(daemon: SessionDaemon) {
		val question = when (daemon) {
			SessionDaemon.Pypd ->
				"Permanently remove the session's pre-processing results, particle and filter records, and downstream 2D classes? Raw data is kept, and the daemon starts processing it again with the saved parameters."
			SessionDaemon.Fypd ->
				"Permanently remove the previous 2D classification results and classes, then start classification again from the session's pre-processed data? Raw and pre-processed data are kept."
			SessionDaemon.Streampyp -> return
		}
		confirmAction(
			caption = "Clear ${daemon.label}?",
			question = question,
			confirmLabel = "Clear results",
			cancelLabel = "Keep results",
			confirmStyle = ButtonStyle.DANGER,
		) {
			clearDaemon(daemon)
		}
	}

	private fun confirmStopDaemon(daemon: SessionDaemon) {
		confirmAction(
			caption = "Stop ${daemon.label}?",
			question = "Stop only the ${daemon.label} daemon gracefully? Other session daemons keep running, and no session data is deleted.",
			confirmLabel = "Stop daemon",
			cancelLabel = "Keep running",
			confirmStyle = ButtonStyle.DANGER,
		) {
			stopDaemon(daemon)
		}
	}

	private fun cancel() {
		if (!canceling && !hasRunningDaemons) {
			return
		}

		val wasCanceling = canceling
		val newlyStopping = if (wasCanceling) {
			emptySet()
		} else {
			runningDaemons - stoppingDaemons
		}
		stoppingDaemons.addAll(newlyStopping)
		canceling = true
		updateControls()

		// puts the controls back the way they were before this click
		fun undo() {
			if (!wasCanceling) {
				canceling = false
				stoppingDaemons.removeAll(newlyStopping)
				updateControls()
			}
		}

		AppScope.launch {

			val sessionId = sessionIdOrWarn()
			if (sessionId == null) {
				undo()
				return@launch
			}

			try {
				Services.sessions.cancel(sessionId)
			} catch (t: Throwable) {
				t.reportError()
				Toast.error("Failed to cancel session: " + t.message)

				// The cancel can fail after the server already marked the daemons as canceling,
				// so ask it, rather than assume the click did nothing.
				val status = try {
					Services.sessions.daemonsStatus(sessionId)
				} catch (t2: Throwable) {
					null
				}
				val cancelUnderway = status != null && SessionDaemon.values().any { status.canceling.getOrNull(it.ordinal) == true }
				if (!cancelUnderway) {
					undo()
					return@launch
				}
			}

			watchCancel()
		}
	}

	/**
	 * While a cancel is underway, asks the server every few seconds which daemons are still around,
	 * and drops the ones that aren't.
	 *
	 * The page normally hears about each daemon ending through the realtime connection, and that is
	 * all it takes. But a cancel only completes here once every daemon has been heard from, so a single
	 * missed message would leave the button on "Canceling…" for good. This check only ever removes
	 * daemons, so an answer that arrives late can't undo anything newer.
	 */
	private fun watchCancel() {

		if (cancelWatch != null) {
			return
		}
		val sessionId = session?.sessionId
			?: return

		cancelWatch = AppScope.launch {
			try {
				while (canceling) {

					val status = try {
						Services.sessions.daemonsStatus(sessionId)
					} catch (t: Throwable) {
						// the server may be restarting: try again later
						null
					}

					if (status != null && canceling) {
						val gone = runningDaemons.filter { !status.isActive(it) }
						if (gone.isNotEmpty()) {
							runningDaemons.removeAll(gone)
							stoppingDaemons.removeAll(gone)
							if (!hasRunningDaemons) {
								canceling = false
							}
							updateControls()
							for (daemon in gone) {
								onDaemonGone(daemon)
							}
						}
					}

					if (!canceling) {
						break
					}
					delay(CANCEL_WATCH_INTERVAL_MS)
				}
			} finally {
				cancelWatch = null
			}
		}
	}

	companion object {
		private const val CANCEL_WATCH_INTERVAL_MS = 5000L
	}

	private fun startDaemon(daemon: SessionDaemon) {
		if (!daemon.isMainDaemon) {
			return
		}

		AppScope.launch {
			val session = session ?: run {
				sessionIdOrWarn()
				return@launch
			}
			val args = when (session) {
				is SingleParticleSessionData -> SingleParticleSessionView.pypArgs.get()
				is TomographySessionData -> TomographySessionView.pypArgs.get()
			}
			val argValues = session.newestArgs?.values?.toArgValues(args)
			val argsValid = argValues != null && args.args.none { arg ->
				arg.isActivelyRequiredInSession(argValues) && argValues[arg] == null
			}
			if (!argsValid) {
				Toast.error("Can't start session, missing some required arguments")
				return@launch
			}

			runningDaemons.add(daemon)
			updateControls()

			try {
				Services.sessions.start(session.sessionId, daemon)
			} catch (t: Throwable) {
				runningDaemons.remove(daemon)
				updateControls()
				t.reportError()
				Toast.error("Failed to start session: " + t.message)
			}
		}
	}

	private fun restartDaemon(daemon: SessionDaemon) {
		if (!daemon.isSubDaemon) {
			return
		}

		AppScope.launch {
			val button = restartButtons.getValue(daemon)
			button.enabled = false
			delay(2000)
			button.enabled = daemon in runningDaemons && daemon !in stoppingDaemons && !canceling
		}

		AppScope.launch {
			val sessionId = sessionIdOrWarn() ?: return@launch
			try {
				Services.sessions.restart(sessionId, daemon)
			} catch (t: Throwable) {
				t.reportError()
				Toast.error("Failed to restart session: " + t.message)
				return@launch
			}
			onRestart(daemon)
		}
	}

	private fun clearDaemon(daemon: SessionDaemon) {
		if (!daemon.isSubDaemon) {
			return
		}

		AppScope.launch {
			val button = clearButtons.getValue(daemon)
			button.enabled = false
			delay(2000)
			button.enabled = daemon in runningDaemons && daemon !in stoppingDaemons && !canceling
		}

		AppScope.launch {
			val sessionId = sessionIdOrWarn() ?: return@launch
			try {
				Services.sessions.clear(sessionId, daemon)
			} catch (t: Throwable) {
				t.reportError()
				Toast.error("Failed to clear session: " + t.message)
				return@launch
			}
			onClear(daemon)
		}
	}

	private fun stopDaemon(daemon: SessionDaemon) {
		if (daemon !in runningDaemons && daemon !in stoppingDaemons) {
			return
		}
		stoppingDaemons.add(daemon)
		updateControls()

		AppScope.launch {
			val sessionId = sessionIdOrWarn() ?: return@launch
			try {
				Services.sessions.stop(sessionId, daemon)
			} catch (t: Throwable) {
				stoppingDaemons.remove(daemon)
				updateControls()
				t.reportError()
				Toast.error("Failed to stop session: " + t.message)
			}
		}
	}
}


class SessionFilesystemMonitor : Div(classes = setOf("session-filesystem-monitor")) {

	init {
		div("Initializing ...", classes = setOf("empty"))
	}

	fun showEmpty(message: String) {
		removeAll()
		div(message, classes = setOf("empty"))
	}

	fun update(msg: RealTimeS2C.SessionFilesystems) {

		removeAll()

		// hide internal micromon storage locations
		val visibleFilesystems = msg.filesystems.filter { fs -> "/micromon/" !in fs.path }

		// If paths share the same root, only show the shortest one
		val filesystems = visibleFilesystems.filter { fs ->
			val p = fs.path.trimEnd('/')
			visibleFilesystems.none { other ->
				val q = other.path.trimEnd('/')
				q != p && (p == q || p.startsWith("$q/"))
			}
		}

		if (filesystems.isEmpty()) {
			div("No storage information yet", classes = setOf("empty"))
			return
		}

		div(classes = setOf("fs-list")) {
			for (fs in filesystems) {
				val usedPct = (fs.used*100.0).coerceIn(0.0, 100.0)
				val level = when {
					usedPct >= 90.0 -> "level-high"
					usedPct >= 70.0 -> "level-medium"
					else -> "level-low"
				}
				div(classes = setOf("fs-item")) {
					div(classes = setOf("fs-item-head")) {
						iconStyled("fas fa-folder", classes = setOf("fs-icon"))
						span(fs.path, classes = setOf("fs-path")) {
							title = fs.path
						}
						span(fs.type, classes = setOf("fs-type"))
					}
					div(classes = setOf("fs-usage", level)) {
						div(classes = setOf("fs-usage-fill")) {
							width = usedPct.perc
						}
					}
					div(classes = setOf("fs-item-meta")) {
						span("${fs.bytesUsed.toBytesString()} of ${fs.bytes.toBytesString()} used", classes = setOf("fs-meta-main"))
						span("${fs.bytesAvailable.toBytesString()} free", classes = setOf("fs-meta-free"))
						span("${usedPct.toFixed(1)}%", classes = setOf("fs-meta-pct"))
					}
				}
			}
		}
	}
}

class SessionJobsMonitor(val session: SessionData?, var panelBottom: Container? = null, var logArea: Container? = null) : Div(classes = setOf("jobs-monitor", "session-jobs-monitor")) {

	var onClear: (SessionDaemon) -> Unit = {}
	var onRunningChanged: (Boolean) -> Unit = {}
	var onRestart: (SessionDaemon) -> Unit = {}

	private val daemonControls = SessionDaemonControls(
		session,
		onClear = { onClear(it) },
		onRunningChanged = { onRunningChanged(it) },
		onRestart = { onRestart(it) },
		onDaemonGone = { daemonGone(it) },
	)

	fun mountStatusBarRunButton(host: Div) {
		daemonControls.mountRunButton(host)
	}

	private val canWrite = session?.let { SessionPermission.Write in it.permissions } ?: false

	private fun RunStatus.isActive(): Boolean =
		this == RunStatus.Waiting || this == RunStatus.Running

	private val stopAllButton = Button(
		"Stop all",
		classes = setOf("jobs-action-btn", "stop"),
	).apply {
		visible = false
		enabled = false
		title = "Stop all waiting and running processing jobs"
		onClick { e ->
			e.stopPropagation()
			val numActive = infos.values.count {
				it.category == SessionJobsCategory.PreprocessingJobs && it.status.isActive()
			}
			if (numActive <= 0) {
				return@onClick
			}
			JobsMonitor.confirmStop(
				caption = "Stop all jobs?",
				question = "Stop all $numActive waiting and running processing ${if (numActive == 1) "job" else "jobs"}? This cannot be undone.",
			) {
				// re-read the list: some jobs may have ended while the dialog was open
				val active = infos.values.filter {
					it.category == SessionJobsCategory.PreprocessingJobs && it.status.isActive()
				}
				for (info in active) {
					info.stop()
				}
			}
		}
	}

	private fun updateStopAllButton() {
		val numActive = infos.values.count {
			it.category == SessionJobsCategory.PreprocessingJobs && it.status.isActive()
		}
		stopAllButton.visible = canWrite && numActive > 0
		stopAllButton.enabled = canWrite && numActive > 0
	}

	fun isSessionRunning(): Boolean =
		daemonControls.isSessionRunning

	private fun arraySizeFor(size: Int): Int? =
		size.takeIf { it > 1 }

	private fun addStatusBreakdown(container: Container, numSucceeded: Int, numFailed: Int, numCanceled: Int, total: Int) {
		container.div(classes = setOf("status-breakdown")) {

			fun chip(num: Int, statusClass: String, icon: String, label: String) {
				if (num <= 0) {
					return
				}
				span(classes = setOf("breakdown-chip", statusClass)) {
					title = "$num $label"
					iconStyled(icon, classes = setOf("chip-icon"))
					span("$num", classes = setOf("chip-count"))
				}
			}

			span(classes = setOf("breakdown-chip", "total")) {
				title = "$total total"
				iconStyled("fas fa-list", classes = setOf("chip-icon"))
				span("$total", classes = setOf("chip-count"))
			}
			chip(numSucceeded, "status-succeeded", JobsMonitor.IconSucceeded, "succeeded")
			chip(numFailed, "status-failed", JobsMonitor.IconFailed, "failed")
			chip(numCanceled, "status-canceled", JobsMonitor.IconCanceled, "canceled")
		}
	}

	private enum class SessionJobsCategory(val label: String) {
		FileTransfer("File transfer"),
		DataPreprocessing("Data pre-processing"),
		TwoDClassification("2D Classification"),
		PreprocessingJobs("Processing");

		val daemon: SessionDaemon? get() =
			when (this) {
				FileTransfer -> SessionDaemon.Streampyp
				DataPreprocessing -> SessionDaemon.Pypd
				TwoDClassification -> SessionDaemon.Fypd
				PreprocessingJobs -> null
			}

		companion object {
			fun forDaemon(daemon: SessionDaemon) =
				when (daemon) {
					SessionDaemon.Streampyp -> FileTransfer
					SessionDaemon.Pypd -> DataPreprocessing
					SessionDaemon.Fypd -> TwoDClassification
				}
		}
	}

	private inner class CategorySection(val category: SessionJobsCategory) {
		val jobsContainer = Div()
		private val countElem = Span("0", classes = setOf("jobs-category-count"))

		val elem = Disclosure(
			label = {
				div(classes = setOf("session-jobs-category-header")) {
					span(category.label, classes = setOf("jobs-period-label"))
					add(countElem)
					category.daemon?.let { add(this@SessionJobsMonitor.daemonControls.controlsFor(it)) }
					if (category == SessionJobsCategory.PreprocessingJobs) {
						div(classes = setOf("session-daemon-controls")) {
							onClick { e -> e.stopPropagation() }
							add(this@SessionJobsMonitor.stopAllButton)
						}
					}
				}
			},
			disclosed = {
				add(jobsContainer)
			},
			classes = setOf("jobs-period", "session-jobs-category")
		).apply {
			open = true
		}

		fun updateCount(count: Int) {
			countElem.content = "($count)"
			countElem.title = "$count ${if (count == 1) "job" else "jobs"}"
		}
	}

	private inner class Info(
		val jobId: String,
		val name: String,
		val size: Int,
		val category: SessionJobsCategory,
		initialStatus: RunStatus,
		initialFinishedAt: Long? = null,
		initialArrayInfo: ClusterJobData.ArrayInfo? = null,
		initialLaunchedAt: Long? = null,
		initialFinishedTimestamp: Long? = null,
		initialSubmittedAt: Long? = null
	) {

		private val arraySize = arraySizeFor(size)

		private var submittedAt: Long? = initialSubmittedAt

		var numStarted = initialArrayInfo?.started ?: 0
			private set
		var numEnded = initialArrayInfo?.ended ?: 0
			private set
		var numCanceled = initialArrayInfo?.canceled ?: 0
			private set
		var numFailed = initialArrayInfo?.failed ?: 0
			private set

		private var startMs: Double? = initialLaunchedAt?.toDouble()
		private var endMs: Double? = initialFinishedTimestamp?.toDouble()

		val launchedAtMs: Long?
			get() = startMs?.toLong()
		private val ticker: () -> Unit = { updateTiming() }

		private val statusIcon = IconStyled(
			statusIconClass(initialStatus),
			classes = setOf("status-icon")
		)
		private val nameElem = Span(classes = setOf("name"))
		private val metaElem = Span(classes = setOf("meta"))
		private val timingElem = Span("", classes = setOf("timing")).apply {
			visible = false
			title = "Job runtime"
		}
		private val countElem = Div(classes = setOf("count"))

		val logsButton = Button(
			"Logs",
			icon = "far fa-file-alt",
			classes = setOf("jobs-action-btn")
		).apply {
			title = "Show the logs"
			onClick { e ->
				e.stopPropagation()
				showLogs(this@Info)
			}
		}

		/** A stop was requested for this job but it has not reported finished yet. */
		private var stopping = false

		val stopButton = Button(
			"Stop",
			classes = setOf("jobs-action-btn", "stop")
		).apply {
			visible = false
			onClick { e ->
				e.stopPropagation()
				confirmStop()
			}
		}

		/** Asks before stopping; a click while already stopping re-sends the signal without asking. */
		private fun confirmStop() {
			if (!status.isActive()) {
				return
			}
			if (stopping) {
				stop()
				return
			}
			val since = startMs
				?.takeIf { status == RunStatus.Running }
				?.let { " It has run for ${JobsMonitor.formatElapsedForConfirm(Date.now() - it)}." }
				?: " It has not started yet."
			JobsMonitor.confirmStop(
				caption = "Stop this job?",
				question = "Stop $name?$since This cannot be undone.",
			) {
				stop()
			}
		}

		fun stop() {
			if (!status.isActive()) {
				return
			}
			val sessionId = this@SessionJobsMonitor.session?.sessionId ?: return
			stopping = true
			updateStopButton()
			AppScope.launch {
				try {
					Services.sessions.cancelJob(sessionId, jobId)
				} catch (t: Throwable) {
					stopping = false
					updateStopButton()
					t.reportError()
					Toast.error("Failed to stop job: " + t.message)
				}
			}
		}

		private fun updateStopButton() {
			val show = this@SessionJobsMonitor.canWrite
				&& category == SessionJobsCategory.PreprocessingJobs
				&& status.isActive()
			stopButton.visible = show
			stopButton.enabled = show
			stopButton.text = if (stopping) "Stopping…" else "Stop"
			stopButton.title = if (stopping) {
				"Click to send the stop signal again"
			} else {
				"Stop this job"
			}
		}

		val elem = Div(classes = setOfNotNull(
			"cluster-job",
			"jobs-tree-leaf",
			statusClass(initialStatus),
			"array".takeIf { arraySize != null }
		)).apply {
			div(classes = setOf("label-row")) {
				add(statusIcon)
				add(nameElem)
				add(timingElem)
				add(metaElem)
				add(stopButton)
				add(logsButton)
			}
			add(countElem)
		}

		var status: RunStatus = initialStatus
			get() = field
			set(value) {
				field = value
				statusIcon.icon = statusIconClass(value)
				for (s in RunStatus.values()) {
					elem.removeCssClass(statusClass(s))
				}
				elem.addCssClass(statusClass(value))
				if (!value.isActive()) {
					stopping = false
				}
				updateTimingState()
				updateCount()
				updateStopButton()
			}

		var finishedAt: Long? = initialFinishedAt
			set(value) {
				field = value
				if (value != null && endMs == null) {
					endMs = value.toDouble()
				}
				updateRowLabels()
				updateTiming()
			}

		init {
			updateRowLabels()
			updateCount()
			updateTimingState()
			updateStopButton()
		}

		private fun bundleDateMs(): Long? =
			submittedAt ?: startMs?.toLong() ?: finishedAt

		fun processingLogCaption(): String {
			val dateLabel = bundleDateMs()?.let { Date(it).toLocaleString() } ?: "unknown date"
			return "${category.label}: $dateLabel"
		}

		private fun updateRowLabels() {
			if (category == SessionJobsCategory.PreprocessingJobs) {
				val dateLabel = bundleDateMs()?.let { Date(it).toLocaleString() }
				nameElem.content = dateLabel ?: "unknown date"
				metaElem.content = ""
				metaElem.visible = false
				return
			}

			nameElem.content = name
			metaElem.content = ""
			metaElem.visible = false
		}

		private fun markStarted(ms: Double) {
			if (startMs == null) {
				startMs = ms
				updateRowLabels()
			}
		}

		private fun updateTimingState() {
			when (status) {
				RunStatus.Running -> {
					markStarted(Date.now())
					this@SessionJobsMonitor.registerTicker(ticker)
				}
				RunStatus.Waiting -> {
					this@SessionJobsMonitor.unregisterTicker(ticker)
					updateTiming()
				}
				else -> {
					if (startMs != null && endMs == null) {
						endMs = finishedAt?.toDouble() ?: Date.now()
					}
					this@SessionJobsMonitor.unregisterTicker(ticker)
					updateTiming()
				}
			}
		}

		private fun updateTiming() {
			val start = startMs
			if (start == null) {
				timingElem.visible = false
				timingElem.content = ""
				return
			}

			val end = endMs
			if (end != null) {
				timingElem.addCssClass("ended")
				timingElem.content = JobsMonitor.formatDurationMs(end - start)
				timingElem.visible = true
				return
			}

			when (status) {
				RunStatus.Running -> {
					timingElem.removeCssClass("ended")
					timingElem.content = JobsMonitor.formatDurationMs(Date.now() - start)
					timingElem.visible = true
				}
				RunStatus.Waiting -> {
					timingElem.visible = false
					timingElem.content = ""
				}
				else -> {
					timingElem.addCssClass("ended")
					timingElem.content = JobsMonitor.formatDurationMs(Date.now() - start)
					timingElem.visible = true
				}
			}
		}

		fun applyArrayProgress(numStarted: Int, numEnded: Int, numCanceled: Int, numFailed: Int) {
			if (arraySize == null) {
				return
			}
			this.numStarted = numStarted
			this.numEnded = numEnded
			this.numCanceled = numCanceled
			this.numFailed = numFailed
			val total = arraySize
			if (startMs != null && endMs == null && numEnded >= total) {
				endMs = Date.now()
				this@SessionJobsMonitor.unregisterTicker(ticker)
				updateTiming()
			}
			updateStatusFromArrayProgress()
			updateCount()
		}

		private fun updateStatusFromArrayProgress() {
			if (arraySize == null) {
				return
			}
			if (status == RunStatus.Succeeded || status == RunStatus.Failed || status == RunStatus.Canceled) {
				return
			}
			val derived = when {
				numStarted <= 0 -> RunStatus.Waiting
				numEnded < numStarted -> RunStatus.Running
				numFailed > 0 -> RunStatus.Failed
				else -> RunStatus.Succeeded
			}
			if (derived != status) {
				status = derived
			}
		}

		private fun updateCount() {
			val total = arraySize
			if (total == null || total <= 0 || category != SessionJobsCategory.PreprocessingJobs) {
				countElem.visible = false
				return
			}

			val numRunning = numStarted - numEnded
			var numWaiting = total - numStarted
			val numSucceeded = numEnded - numFailed - numCanceled
			var numCanceledLocal = numCanceled

			if (status == RunStatus.Canceled) {
				numCanceledLocal += numWaiting
				numWaiting = 0
			}

			val numDone = numSucceeded + numFailed + numCanceledLocal
			val ended = status != RunStatus.Running && status != RunStatus.Waiting

			countElem.visible = true
			countElem.run {
				removeAll()

				if (ended) {
					this@SessionJobsMonitor.addStatusBreakdown(this, numSucceeded, numFailed, numCanceledLocal, total)
				} else {
					div(classes = setOf("array-bar")) {

						fun seg(num: Int, statusClass: String, label: String) {
							if (num <= 0) {
								return
							}
							div(classes = setOf("seg", statusClass)) {
								width = (num.toDouble()/total*100.0).perc
								title = "$label: $num"
							}
						}

						seg(numSucceeded, "status-succeeded", "Succeeded")
						seg(numRunning, "status-running", "Running")
						seg(numFailed, "status-failed", "Failed")
						seg(numCanceledLocal, "status-canceled", "Canceled")
					}

					val countTitle = buildList {
						if (numSucceeded > 0) add("$numSucceeded succeeded")
						if (numRunning > 0) add("$numRunning running")
						if (numWaiting > 0) add("$numWaiting waiting")
						if (numFailed > 0) add("$numFailed failed")
						if (numCanceledLocal > 0) add("$numCanceledLocal canceled")
					}.joinToString(", ")
					span("$numDone/$total", classes = setOf("array-progress-count")) {
						title = countTitle
					}
				}
			}
		}

		private fun statusIconClass(status: RunStatus) =
			when (status) {
				RunStatus.Waiting -> JobsMonitor.IconWaiting
				RunStatus.Running -> JobsMonitor.IconRunning
				RunStatus.Succeeded -> JobsMonitor.IconSucceeded
				RunStatus.Failed -> JobsMonitor.IconFailed
				RunStatus.Canceled -> JobsMonitor.IconCanceled
			}

		private fun statusClass(status: RunStatus) =
			"status-${status.name.lowercase()}"
	}

	private val infos = LinkedHashMap<String,Info>()
	private var emptyElem: Div
	private var emptyIcon: IconStyled
	private var emptyTextElem: Span
	private var jobsElem: Div
	private val statsElem = Div(classes = setOf("job-stats"))
	private val daemonsTabElem = Div(classes = setOf("jobs-tab"))
	private val panelContentElem = Div(classes = setOf("jobs-panel-content"))
	private val categorySections = SessionJobsCategory.values().associateWith { CategorySection(it) }

	private val tickers = HashSet<() -> Unit>()
	private var tickerInterval: Int? = null

	private fun registerTicker(ticker: () -> Unit) {
		tickers.add(ticker)
		ticker()
		if (tickerInterval == null) {
			tickerInterval = window.setInterval({
				for (t in tickers.toList()) {
					t()
				}
			}, 1000)
		}
	}

	private fun unregisterTicker(ticker: () -> Unit) {
		tickers.remove(ticker)
		if (tickers.isEmpty()) {
			tickerInterval?.let { window.clearInterval(it) }
			tickerInterval = null
		}
	}

	private fun clearAllTickers() {
		tickers.clear()
		tickerInterval?.let { window.clearInterval(it) }
		tickerInterval = null
	}

	private var panelOpen = true
	private var jobsLoading = false
	// failed daemons are listed by default, so a session whose jobs all failed does not look idle
	private val statusFilters = mutableSetOf(RunStatus.Waiting, RunStatus.Running, RunStatus.Failed)
	private val filterStatuses = listOf<RunStatus?>(null, RunStatus.Waiting, RunStatus.Running, RunStatus.Succeeded, RunStatus.Failed, RunStatus.Canceled)
	private val filterPills = LinkedHashMap<RunStatus?, Span>()
	private val filterPillCounts = LinkedHashMap<RunStatus?, Span>()
	// v2: resets the filters saved with the old default (Waiting + Running) once
	private val filterStorageKey = "sessionJobsMonitor.statusFilter.v2:${session?.sessionId ?: "new"}"

	private lateinit var headerElem: Div

	private val collapsedTab = Div(classes = setOf("jobs-collapsed-tab")).apply {
		title = "Show daemons panel"
		// Visibility is driven by the root `.collapsed` class so width/opacity can animate.
		onClick { this@SessionJobsMonitor.setPanelOpen(true) }
		iconStyled("fas fa-chevron-left", classes = setOf("jobs-collapsed-icon"))
	}

	private val panelDisclosure = Disclosure(
		label = {
			headerElem = div(classes = setOf("jobs-panel-header")) {
				div(classes = setOf("jobs-panel-tab-bar")) {
					div(classes = setOf("jobs-panel-title", "jobs-panel-tab", "active")) {
						span("Daemons", classes = setOf("title-text"))
					}
				}
				iconStyled("fas fa-chevron-right", classes = setOf("jobs-panel-collapse-hint"))
			}
		},
		disclosed = {
			add(panelContentElem)
		},
		classes = setOf("jobs-panel-disclosure")
	)

	init {
		addCssClass("jobs-panel-v2")

		emptyIcon = iconStyled("fas fa-inbox")
		emptyTextElem = span("Loading jobs", classes = setOf("loading-label"))
		emptyElem = Div(classes = setOf("empty", "jobs-empty-state")) {
			add(this@SessionJobsMonitor.emptyIcon)
			add(this@SessionJobsMonitor.emptyTextElem)
		}
		jobsElem = div(classes = setOf("jobs-panel-scroll", "runs")) {
			add(this@SessionJobsMonitor.emptyElem)
		}

		loadPersistedFilter()
		buildFilterBadges()

		daemonsTabElem.add(statsElem)
		daemonsTabElem.add(jobsElem)
		panelContentElem.add(daemonsTabElem)

		headerElem.onClick { e ->
			e.stopPropagation()
			setPanelOpen(!panelOpen)
		}

		add(collapsedTab)
		add(panelDisclosure)

		if (session == null) {
			initNewSessionLayout()
		}
	}

	private fun initNewSessionLayout() {
		resetCategoryLayout()
		jobsLoading = false
		statsElem.visible = false
		setEmptyState("fas fa-inbox", "Save the session to manage daemons")
		showEmptyElem()
	}

	private fun buildFilterBadges() {
		this@SessionJobsMonitor.statsElem.removeAll()
		filterPills.clear()
		filterPillCounts.clear()

		this@SessionJobsMonitor.statsElem.span(classes = setOf("jobs-filter-label")) {
			title = "Filters"
			iconStyled("fas fa-filter")
		}

		fun badge(status: RunStatus?, label: String, statusClass: String?, icon: String) {
			val classes = mutableSetOf("jobs-stat-badge", "jobs-stat-filter")
			if (statusClass != null) {
				classes.add(statusClass)
			}
			val btn = this@SessionJobsMonitor.statsElem.span(classes = classes) {
				title = "Show $label jobs"
				onClick { e ->
					e.stopPropagation()
					this@SessionJobsMonitor.toggleStatusFilter(status)
				}
				iconStyled(icon, classes = setOf("badge-icon"))
				val countElem = span("0", classes = setOf("count"))
				this@SessionJobsMonitor.filterPillCounts[status] = countElem
			}
			this@SessionJobsMonitor.filterPills[status] = btn
		}

		badge(null, "all", null, "fas fa-list")
		badge(RunStatus.Waiting, "waiting", "status-waiting", JobsMonitor.IconWaiting)
		badge(RunStatus.Running, "running", "status-running", JobsMonitor.IconRunning)
		badge(RunStatus.Succeeded, "completed", "status-succeeded", "fas fa-check-circle")
		badge(RunStatus.Failed, "failed", "status-failed", "fas fa-times-circle")
		badge(RunStatus.Canceled, "canceled", "status-canceled", "fas fa-minus-circle")

		updateFilterPills()
		updateFilterCounts()
		updateFilterAvailability()
	}

	private fun toggleStatusFilter(status: RunStatus?) {
		if (filtersDisabled()) {
			return
		}
		if (status == null) {
			statusFilters.clear()
		} else if (status in statusFilters) {
			statusFilters.remove(status)
		} else {
			statusFilters.add(status)
		}
		persistFilter()
		updateFilterPills()
		applyFilters()
	}

	private fun filtersDisabled(): Boolean =
		jobsLoading || infos.isEmpty()

	private fun filterPillTitle(status: RunStatus?): String =
		when (status) {
			null -> if (statusFilters.isEmpty()) {
				"Showing all jobs"
			} else {
				"Show all jobs"
			}
			RunStatus.Waiting -> if (RunStatus.Waiting in statusFilters) {
				"Hide waiting jobs"
			} else {
				"Show waiting jobs"
			}
			RunStatus.Running -> if (RunStatus.Running in statusFilters) {
				"Hide running jobs"
			} else {
				"Show running jobs"
			}
			RunStatus.Succeeded -> if (RunStatus.Succeeded in statusFilters) {
				"Hide completed jobs"
			} else {
				"Show completed jobs"
			}
			RunStatus.Failed -> if (RunStatus.Failed in statusFilters) {
				"Hide failed jobs"
			} else {
				"Show failed jobs"
			}
			RunStatus.Canceled -> if (RunStatus.Canceled in statusFilters) {
				"Hide canceled jobs"
			} else {
				"Show canceled jobs"
			}
		}

	private fun updateFilterAvailability() {
		val disabled = filtersDisabled()
		for ((status, btn) in filterPills) {
			if (disabled) {
				btn.addCssClass("disabled")
				btn.title = if (jobsLoading) {
					"Loading jobs ..."
				} else {
					"No jobs to filter"
				}
			} else {
				btn.removeCssClass("disabled")
				btn.title = filterPillTitle(status)
			}
		}
	}

	private fun updateFilterPills() {
		for ((status, btn) in filterPills) {
			val active = when (status) {
				null -> statusFilters.isEmpty()
				else -> status in statusFilters
			}
			if (active) {
				btn.addCssClass("active")
			} else {
				btn.removeCssClass("active")
			}
		}
	}

	private fun updateFilterCounts() {
		val allJobs = infos.values.toList()
		for ((status, countElem) in filterPillCounts) {
			val count = if (status == null) {
				allJobs.size
			} else {
				allJobs.count { it.status == status }
			}
			countElem.content = count.toString()
		}
	}

	private fun loadPersistedFilter() {
		val raw = try {
			localStorage.getItem(filterStorageKey)
		} catch (t: Throwable) {
			null
		} ?: return

		statusFilters.clear()
		if (raw == "all") {
			return
		}

		val selectable = filterStatuses.filterNotNull().toSet()
		for (part in raw.split(",")) {
			val trimmed = part.trim()
			if (trimmed.isEmpty()) {
				continue
			}
			try {
				val status = RunStatus[trimmed]
				if (status in selectable) {
					statusFilters.add(status)
				}
			} catch (t: Throwable) {
				// ignore invalid segment
			}
		}
	}

	private fun persistFilter() {
		try {
			val value = if (statusFilters.isEmpty()) {
				"all"
			} else {
				statusFilters.joinToString(",") { it.id }
			}
			localStorage.setItem(filterStorageKey, value)
		} catch (t: Throwable) {
			// localStorage may be unavailable; ignore
		}
	}

	private fun applyFilters() {
		for ((_, info) in infos) {
			info.elem.visible = jobMatchesFilter(info.status)
		}
		updateCategoryCounts()
	}

	private fun updateCategoryCounts() {
		for ((category, section) in categorySections) {
			val count = infos.values.count { it.category == category }
			section.updateCount(count)
		}
		updateStopAllButton()
	}

	private fun updateStats() {
		updateStopAllButton()
		statsElem.visible = panelOpen && !jobsLoading
		updateFilterCounts()
		updateFilterAvailability()
		if (!filtersDisabled()) {
			applyFilters()
		}
		updateEmpty()
	}

	private fun setPanelOpen(open: Boolean, animate: Boolean = true) {
		panelOpen = open
		if (open) {
			removeCssClass("collapsed")
			syncJobsPanelRightCollapsed(this, collapsed = false, animate = animate)
		} else if (animate) {
			syncJobsPanelRightCollapsed(this, collapsed = true, animate = true) {
				if (!panelOpen) {
					addCssClass("collapsed")
				}
			}
		} else {
			addCssClass("collapsed")
			syncJobsPanelRightCollapsed(this, collapsed = true, animate = false)
		}
		statsElem.visible = panelOpen && !jobsLoading
	}

	private fun showLogs(info: Info) {
		val jobName = when (info.category) {
			SessionJobsCategory.PreprocessingJobs -> info.name
			else -> info.category.label
		}
		val dock = panelBottom
		ClusterJobLogViewer.open(
			clusterJobId = info.jobId,
			name = jobName,
			chrome = ClusterJobLogChrome.SessionDock,
			panelBottom = dock,
			startedAtMs = info.launchedAtMs,
		)
	}

	private fun resetCategoryLayout() {
		jobsElem.removeAll()
		for (section in categorySections.values) {
			section.jobsContainer.removeAll()
			jobsElem.add(section.elem)
		}
	}

	private fun showEmptyElem() {
		emptyElem.parent?.remove(emptyElem)
		jobsElem.add(emptyElem)
		emptyElem.visible = true
	}

	private fun hideEmptyElem() {
		emptyElem.parent?.remove(emptyElem)
	}

	private fun setJobsListPending(pending: Boolean) {
		if (pending) {
			jobsElem.addCssClass("jobs-list-pending")
		} else {
			jobsElem.removeCssClass("jobs-list-pending")
		}
	}

	private fun jobMatchesFilter(status: RunStatus): Boolean =
		statusFilters.isEmpty() || status in statusFilters

	private fun setEmptyState(icon: String, text: String, loading: Boolean = false) {
		emptyIcon.icon = icon
		emptyTextElem.content = text
		if (loading) {
			emptyTextElem.addCssClass("loading-label")
		} else {
			emptyTextElem.removeCssClass("loading-label")
		}
	}

	private fun addInfo(info: Info, prepend: Boolean = false) {
		infos[info.jobId] = info
		val container = categorySections.getValue(info.category).jobsContainer
		if (prepend) {
			val first = container.getChildren().firstOrNull()
			if (first != null) {
				container.addBefore(info.elem, first)
			} else {
				container.add(info.elem)
			}
		} else {
			container.add(info.elem)
		}
		info.elem.visible = jobMatchesFilter(info.status)
		updateCategoryCounts()
	}

	private fun resultStatus(resultType: ClusterJobResultType): RunStatus =
		when (resultType) {
			ClusterJobResultType.Success -> RunStatus.Succeeded
			ClusterJobResultType.Failure -> RunStatus.Failed
			ClusterJobResultType.Canceled -> RunStatus.Canceled
		}

	private suspend fun rebuildJobs(runningJobs: List<RealTimeS2C.SessionRunningJob>) {
		val sessionId = session?.sessionId ?: return

		setJobsListPending(true)
		hideEmptyElem()

		try {
			val runningById = runningJobs.associateBy { it.jobId }

			infos.clear()
			clearAllTickers()
			resetCategoryLayout()

			for (daemon in SessionDaemon.values()) {
				val logs = try {
					Services.sessions.logs(sessionId, daemon).logs
				} catch (t: Throwable) {
					t.reportError()
					emptyList()
				}
				for (log in logs) {
					addInfo(
						Info(
							jobId = log.clusterJobId,
							name = Date(log.timestamp).toLocaleString(),
							size = 1,
							category = SessionJobsCategory.forDaemon(daemon),
							initialStatus = log.status,
							initialFinishedAt = log.finishedTimestamp ?: log.timestamp,
							initialLaunchedAt = log.launchedTimestamp,
							initialFinishedTimestamp = log.finishedTimestamp
						)
					)
				}
			}

			val finishedJobs = try {
				Services.sessions.jobsLogs(sessionId).jobs
			} catch (t: Throwable) {
				t.reportError()
				emptyList()
			}

			for (job in runningJobs) {
				addInfo(
					Info(
						jobId = job.jobId,
						name = job.name,
						size = job.size,
						category = SessionJobsCategory.PreprocessingJobs,
						initialStatus = job.status,
						initialArrayInfo = job.arrayInfo,
						initialLaunchedAt = job.launchedTimestamp,
						initialFinishedTimestamp = job.finishedTimestamp,
						initialSubmittedAt = job.submittedTimestamp
					),
					prepend = true
				)
			}

			for (job in finishedJobs) {
				if (job.clusterJobId in runningById) {
					continue
				}
				addInfo(
					Info(
						jobId = job.clusterJobId,
						name = job.name,
						size = job.size,
						category = SessionJobsCategory.PreprocessingJobs,
						initialStatus = job.status,
						initialFinishedAt = job.timestamp,
						initialArrayInfo = job.arrayInfo,
						initialLaunchedAt = job.launchedTimestamp,
						initialFinishedTimestamp = job.finishedTimestamp,
						initialSubmittedAt = job.submittedTimestamp
					)
				)
			}
		} finally {
			jobsLoading = false
			updateStats()
			setJobsListPending(false)
		}
	}

	suspend fun init(status: RealTimeS2C.SessionStatus) {
		if (session == null) {
			return
		}
		daemonControls.init(status)
		initJobs(status.jobsRunning)
	}

	/** Remove every listed job and close open log viewers after files and data are wiped. */
	fun clearAllJobs() {
		infos.clear()
		clearAllTickers()
		resetCategoryLayout()
		jobsLoading = false
		updateStats()
		ClusterJobLogViewer.closeAll()
	}

	private suspend fun initJobs(jobs: List<RealTimeS2C.SessionRunningJob>) {
		jobsLoading = true
		statsElem.visible = false
		updateFilterAvailability()
		setEmptyState("fas fa-inbox", "Loading jobs", loading = true)
		showEmptyElem()
		rebuildJobs(jobs)
	}

	fun daemonSubmitted(msg: RealTimeS2C.SessionDaemonSubmitted) {
		if (msg.jobId in infos) {
			return
		}
		addInfo(
			Info(
				jobId = msg.jobId,
				name = Date.now().toLong().let { Date(it).toLocaleString() },
				size = 1,
				category = SessionJobsCategory.forDaemon(msg.daemon),
				initialStatus = RunStatus.Waiting
			),
			prepend = true
		)
		updateStats()
	}

	fun daemonStarted(msg: RealTimeS2C.SessionDaemonStarted) {
		daemonControls.daemonStarted(msg)
		val info = infos[msg.jobId]
		if (info != null) {
			info.status = RunStatus.Running
			updateStats()
		}
	}

	fun daemonFinished(msg: RealTimeS2C.SessionDaemonFinished) {
		daemonControls.daemonFinished(msg)
		val info = infos[msg.jobId]
		if (info != null) {
			info.status = RunStatus.Succeeded
			info.finishedAt = Date.now().toLong()
			updateStats()
		}
	}

	/**
	 * The server says this daemon is gone, but the message that it finished never arrived,
	 * so there's no job id to go by: finish whatever rows of the daemon are still open.
	 */
	private fun daemonGone(daemon: SessionDaemon) {
		val category = SessionJobsCategory.forDaemon(daemon)
		val open = infos.values.filter { it.category == category && it.status.isActive() }
		if (open.isEmpty()) {
			return
		}
		for (info in open) {
			info.status = RunStatus.Succeeded
			info.finishedAt = Date.now().toLong()
		}
		updateStats()
	}

	fun submitted(job: RealTimeS2C.SessionJobSubmitted) {
		if (job.jobId in infos) {
			return
		}
		addInfo(
			Info(
				jobId = job.jobId,
				name = job.name,
				size = job.size,
				category = SessionJobsCategory.PreprocessingJobs,
				initialStatus = RunStatus.Waiting,
				initialSubmittedAt = Date.now().toLong()
			),
			prepend = true
		)
		updateStats()
	}

	fun started(job: RealTimeS2C.SessionJobStarted) {
		val info = infos[job.jobId] ?: return
		info.status = RunStatus.Running
		updateStats()
	}

	fun arrayStarted(job: RealTimeS2C.SessionJobArrayStart) {
		val info = infos[job.jobId] ?: return
		info.applyArrayProgress(job.numStarted, info.numEnded, info.numCanceled, info.numFailed)
		if (info.status == RunStatus.Waiting) {
			info.status = RunStatus.Running
		}
		updateStats()
	}

	fun arrayFinished(job: RealTimeS2C.SessionJobArrayEnd) {
		val info = infos[job.jobId] ?: return
		info.applyArrayProgress(info.numStarted, job.numEnded, job.numCanceled, job.numFailed)
		updateStats()
	}

	fun finished(job: RealTimeS2C.SessionJobFinished) {
		val info = infos[job.jobId]
		if (info != null) {
			info.status = resultStatus(job.resultType)
			info.finishedAt = Date.now().toLong()
			updateStats()
			return
		}

		addInfo(
			Info(
				jobId = job.jobId,
				name = "(unknown)",
				size = 1,
				category = SessionJobsCategory.PreprocessingJobs,
				initialStatus = resultStatus(job.resultType),
				initialFinishedAt = Date.now().toLong(),
				initialSubmittedAt = Date.now().toLong()
			),
			prepend = true
		)
		updateStats()
	}

	private fun updateEmpty() {
		val showEmpty = jobsLoading || infos.isEmpty()
		if (showEmpty) {
			when {
				jobsLoading -> setEmptyState("fas fa-inbox", "Loading jobs", loading = true)
				infos.isEmpty() -> setEmptyState("fas fa-inbox", "No jobs yet")
			}
			showEmptyElem()
		} else {
			hideEmptyElem()
		}
	}
}


private fun Container.statChip(icon: String, statusClass: String, label: String, countElem: Span) {
	div(classes = setOf("xfer-stat", statusClass)) {
		iconStyled(icon, classes = setOf("xfer-stat-icon"))
		add(countElem)
		span(label, classes = setOf("xfer-stat-label"))
	}
}

class SessionTransferMonitor : Div(classes = setOf("session-transfer-monitor")) {

	/** Called after each file transfer completes so transfer-speed charts can refresh. */
	var onTransferFinished: (() -> Unit)? = null

	/**
	 * Called with a client-measured throughput (in Gbps) each time a transfer we observed
	 * from start to finish completes. Lets speed charts update live without depending on a
	 * backend-written speed file.
	 */
	var onTransferSpeedSample: ((Double) -> Unit)? = null

	private class Info(
		val filename: String,
		val bytesTotal: Long,
		/** True when we saw this file start (so start→finish timing is a valid speed sample). */
		val measurable: Boolean = false,
	) {

		val startMs: Double = Date.now()

		/**
		 * True once a progress message showed the file partly transferred. A file that finishes
		 * without one (eg a symlink) took no measurable time, so it gives no speed sample.
		 */
		var sawProgress: Boolean = false

		private val fill = Div(classes = setOf("xfer-fill"))
		private val pctElem = Span("0%", classes = setOf("xfer-pct"))

		val elem = Div(classes = setOf("xfer-item")).apply {
			div(classes = setOf("xfer-info")) {
				span(filename, classes = setOf("xfer-name")) {
					title = filename
				}
				span(bytesTotal.toBytesString(), classes = setOf("xfer-size"))
				add(pctElem)
			}
			div(classes = setOf("xfer-bar")) {
				add(fill)
			}
		}

		var bytesTransferred: Long = 0
			set(value) {
				field = value

				// update the progress bar
				val pct = if (bytesTotal > 0L) {
					(100.0*value.toDouble()/bytesTotal.toDouble()).coerceIn(0.0, 100.0)
				} else {
					0.0
				}
				fill.width = pct.perc
				pctElem.content = "${pct.toInt()}%"
			}
	}

	private val waitingCount = Span("0")
	private val transferringCount = Span("0")
	private val finishedCount = Span("0")
	private val transferRows = Div(classes = setOf("xfer-list"))
	private val emptyElem = Div("Initializing ...", classes = setOf("empty"))

	private inner class Counts {

		var waiting: Int = 0
			set(value) {
				field = value
				waitingCount.content = value.toString()
			}

		var transferring: Int = 0
			set(value) {
				field = value
				transferringCount.content = value.toString()
			}

		var finished: Int = 0
			set(value) {
				field = value
				finishedCount.content = value.toString()
			}
	}
	private val counts = Counts()

	private val waitingFiles = HashSet<String>()
	private val infos = HashMap<String,Info>()

	init {

		// show the file counts as a row of stat chips
		div(classes = setOf("xfer-stats")) {
			statChip("fas fa-clock", "waiting", "Waiting", this@SessionTransferMonitor.waitingCount)
			statChip("fas fa-sync-alt", "transferring", "Transferring", this@SessionTransferMonitor.transferringCount)
			statChip("fas fa-check", "finished", "Finished", this@SessionTransferMonitor.finishedCount)
		}

		// show the transferring files as a fluid list
		add(transferRows)

		add(emptyElem)
	}

	fun init(msg: RealTimeS2C.SessionTransferInit) {

		// init the counts
		val waiting = msg.files.filter { it.bytesTransfered == 0L }
		counts.waiting = waiting.size
		val transferring = msg.files.filter { it.bytesTransfered != 0L && it.bytesTransfered < it.bytesTotal }
		counts.transferring = transferring.size
		counts.finished = msg.files.count { it.bytesTransfered == it.bytesTotal }

		waitingFiles.clear()
		waitingFiles.addAll(waiting.map { it.filename })

		// show the transfers
		infos.clear()
		transferRows.removeAll()
		for (file in transferring) {
			val info = Info(file.filename, file.bytesTotal)
			infos[info.filename] = info
			transferRows.add(info.elem)
		}

		updateEmpty()
	}

	fun waiting(msg: RealTimeS2C.SessionTransferWaiting) {
		waitingFiles.add(msg.filename)
		counts.waiting = waitingFiles.size
	}

	fun started(msg: RealTimeS2C.SessionTransferStarted) {

		waitingFiles.remove(msg.filename)

		// a repeated start for the same file replaces its row, rather than orphaning the old one
		infos.remove(msg.filename)?.let { old -> transferRows.remove(old.elem) }

		val info = Info(msg.filename, msg.bytesTotal, measurable = true)
		infos[info.filename] = info
		transferRows.add(info.elem)

		counts.waiting = waitingFiles.size
		counts.transferring = infos.size

		updateEmpty()
	}

	fun progress(msg: RealTimeS2C.SessionTransferProgress) {

		val info = infos[msg.filename] ?: return
		info.bytesTransferred = msg.bytesTransferred
		if (msg.bytesTransferred < info.bytesTotal) {
			info.sawProgress = true
		}
	}

	fun finished(msg: RealTimeS2C.SessionTransferFinished) {

		val info = infos[msg.filename] ?: return

		info.bytesTransferred = info.bytesTotal

		// measure throughput client-side (start -> finish), so speed charts can update live
		if (info.measurable && info.sawProgress && info.bytesTotal > 0L) {
			val elapsedSec = (Date.now() - info.startMs)/1000.0
			if (elapsedSec > 0.0) {
				val gbps = info.bytesTotal.toDouble()*8.0/elapsedSec/1e9
				onTransferSpeedSample?.invoke(gbps)
			}
		}

		// cleanup the entry after a bit
		AppScope.launch {

			delay(5000)

			// only remove the entry if a newer start for the same file hasn't replaced it
			if (infos[info.filename] === info) {
				infos.remove(info.filename)
				counts.transferring = infos.size
			}
			transferRows.remove(info.elem)

			counts.finished += 1
			updateEmpty()
		}

		updateEmpty()
		onTransferFinished?.invoke()
	}

	fun showEmpty(message: String) {
		emptyElem.content = message
	}

	private fun updateEmpty() {
		emptyElem.content = if (infos.isEmpty()) {
			"No files are currently transferring"
		} else {
			""
		}
	}
}


class SessionSpeedsMonitor(val session: SessionData?) : Div(classes = setOf("session-speeds-monitor")) {

	private val statsElem = Div(classes = setOf("speeds-stats"))
	private val plotHost = Div(classes = setOf("speeds-plot-host"))
	private val emptyElem = Div(
		if (session == null) "No speeds to show yet" else "Initializing ...",
		classes = setOf("empty"),
	)

	/** Speed history read from the backend speed file (may be empty if the file isn't written). */
	private var backendSpeeds: List<Double> = emptyList()

	/**
	 * Speeds measured on the client from live transfer messages. Backed by a session-scoped cache
	 * (keyed by session id) so the samples persist when the user navigates off and back onto the
	 * page, which re-creates this component. Sessions without an id (eg the demo) get a throwaway list.
	 */
	private val liveSamples: MutableList<Double> =
		session?.sessionId?.let { id -> loadPersistedLiveSamples(id) }
			?: mutableListOf()

	private var updateJob: Job? = null
	private var plot: Plot? = null

	/** True when data changed but couldn't be drawn yet (e.g. the tab was hidden). */
	private var pendingDraw = false
	private var renderScheduled = false

	init {
		add(statsElem)
		add(plotHost)
		add(emptyElem)
		statsElem.visible = false
		plotHost.visible = false

		// show any samples that were measured before the user navigated away and back
		if (liveSamples.isNotEmpty()) {
			scheduleRender()
		}
	}

	companion object {
		const val updateDelaySeconds = 2
		private const val liveSamplesStoragePrefix = "session.transferSpeeds."

		/**
		 * Client-measured throughput samples, kept alive across page navigation for the lifetime of
		 * the browser session, keyed by session id.
		 */
		private val liveSamplesCache = HashMap<String, MutableList<Double>>()

		private fun liveSamplesStorageKey(sessionId: String): String =
			"$liveSamplesStoragePrefix$sessionId"

		private fun loadPersistedLiveSamples(sessionId: String): MutableList<Double> {
			liveSamplesCache[sessionId]?.let { return it }

			val samples = try {
				val raw = localStorage.getItem(liveSamplesStorageKey(sessionId)) ?: return mutableListOf()
				raw.split(",")
					.filter { it.isNotBlank() }
					.mapNotNull { it.toDoubleOrNull() }
					.filter { it.isFinite() && it > 0.0 }
					.toMutableList()
			} catch (t: Throwable) {
				mutableListOf()
			}

			liveSamplesCache[sessionId] = samples
			return samples
		}

		private fun persistLiveSamples(sessionId: String, samples: List<Double>) {
			try {
				localStorage.setItem(
					liveSamplesStorageKey(sessionId),
					samples.joinToString(","),
				)
			} catch (t: Throwable) {
				// localStorage may be unavailable; ignore
			}
		}
	}

	private fun allSpeeds(): List<Double> {
		if (backendSpeeds.isEmpty()) {
			return liveSamples
		}
		if (liveSamples.isEmpty()) {
			return backendSpeeds
		}
		// During active transfers the client may have newer samples than the last fetch.
		return if (liveSamples.size > backendSpeeds.size) {
			backendSpeeds + liveSamples.drop(backendSpeeds.size)
		} else {
			backendSpeeds
		}
	}

	/**
	 * Coalesce re-renders into at most one per animation frame, so a burst of completed
	 * transfers doesn't redraw the plot once per file.
	 */
	private fun scheduleRender() {
		if (renderScheduled) {
			return
		}
		renderScheduled = true
		window.requestAnimationFrame {
			renderScheduled = false
			renderSpeeds()
		}
	}

	/** Refresh backend speeds after a file transfer; debounced so rapid transfers batch together. */
	fun transferFinished() {
		scheduleFetch(updateDelaySeconds)
	}

	fun update() {
		scheduleFetch(0)
	}

	/** Append a client-measured throughput sample (Gbps) and re-render (batched). */
	fun addSample(gbps: Double) {
		if (gbps.isFinite() && gbps > 0.0) {
			liveSamples.add(gbps)
			session?.sessionId?.let { persistLiveSamples(it, liveSamples) }
			scheduleRender()
		}
	}

	/**
	 * Re-fit the plot when the Data I/O tab becomes visible. Plotly (WebGL) renders blank if
	 * it's created or sized inside a hidden (display:none) container, so draw any pending data
	 * now that we're on screen, then resize to the container's real width.
	 */
	fun refreshPlot() {
		if (pendingDraw) {
			renderSpeeds()
		}
		plot?.elem?.let { Plots.resize(it) }
	}

	private fun scheduleFetch(delaySeconds: Int) {
		updateJob?.cancel()
		updateJob = AppScope.launch {
			if (delaySeconds > 0) {
				delay(delaySeconds * 1000L)
			}
			fetchAndApply()
		}
	}

	private suspend fun fetchAndApply() {
		val sessionId = session?.sessionId ?: return

		val speeds = try {
			Services.sessions.speeds(sessionId)
		} catch (t: Throwable) {
			t.reportError("can't get session speeds")
			return
		}

		val fetched = speeds.transfers
		if (fetched.isNotEmpty()) {
			backendSpeeds = fetched
			// Backend speed file is the source of truth once it has caught up.
			if (liveSamples.size <= fetched.size) {
				liveSamples.clear()
				persistLiveSamples(sessionId, liveSamples)
			}
		}
		// When the fetch is empty, keep any speeds we already have (client samples or a
		// previous backend read). Overwriting with an empty list was clearing the plot
		// after transfers finished when the speed file wasn't available yet.

		scheduleRender()
	}

	private fun renderSpeeds() {
		val speeds = allSpeeds()
		if (speeds.isEmpty()) {
			showEmpty("No speeds to show yet")
			return
		}

		emptyElem.visible = false
		statsElem.visible = true
		plotHost.visible = true
		updateStats(speeds)

		// Plotly can't render into a zero-size (hidden) container; defer until the tab is shown.
		val host = plotHost.getHTMLElement()
		if (host == null || host.offsetWidth <= 0) {
			pendingDraw = true
			return
		}
		pendingDraw = false
		drawPlot(speeds)
	}

	/** Speeds above 4x the median are outliers (e.g. near-zero transfer times); they are left out of the plot and the average. */
	private fun outlierCutoff(speeds: List<Double>): Double =
		(speeds.median() ?: 1.0) * 4

	private fun updateStats(speeds: List<Double>) {
		val gbpsMax = outlierCutoff(speeds)
		val (values, outliers) = speeds.partition { it <= gbpsMax }

		val statMsgs = mutableListOf<String>()
		if (values.isNotEmpty()) {
			statMsgs.add("Average speed = ${values.average().toFixed(1)} Gbps")
		}
		if (outliers.isNotEmpty()) {
			statMsgs.add("${outliers.size} outliers above ${gbpsMax.toFixed(1)} Gbps (excluded)")
		}
		statsElem.content = statMsgs.joinToString(", ")
	}

	private fun drawPlot(speeds: List<Double>) {
		val values = speeds.filter { it <= outlierCutoff(speeds) }
		if (values.isEmpty()) {
			return
		}
		// average of the plotted points only: an outlier-inflated average stretches the y-axis
		val avgGbps = values.average()

		val trace = jsObject<Data> {
			y = values.toTypedArray()
			mode = "markers"
			// WebGL scatter: handles tens of thousands of points smoothly
			type = "scattergl"
			marker = jsObject<PlotMarker> {
				size = 6
				color = IntArray(values.size) { it }
			}
			hovertemplate = "%{y:.2f} Gbps<extra></extra>"
		}

		val layout = jsObject<Layout> {
			// no fixed height: autosize fills the flexible card/panel height
			autosize = true
			xaxis = jsObject<LayoutAxis> {
				showticklabels = false
				showgrid = false
				showspikes = false
			}
			yaxis = jsObject<LayoutAxis> {
				title = "Speed (Gbps)"
				titlefont = jsObject<Font> {
					size = 12
				}
				automargin = true
			}
			showlegend = false
			margin = jsObject<Margin> {
				l = 50
				r = 10
				b = 20
				t = 20
			}
			hovermode = "closest"
			shapes = arrayOf(
				jsObject<Shape> {
					type = "line"
					xref = "paper"
					yref = "y"
					x0 = 0
					x1 = 1
					y0 = avgGbps
					y1 = avgGbps
					line = jsObject<ShapeLine> {
						color = "#888"
						width = 2
						dash = "dash"
					}
				}
			)
		}

		val config = jsObject<Config> {
			responsive = true
			displayModeBar = true
			displaylogo = false
		}

		val existing = plot
		if (existing == null) {
			plotHost.removeAll()
			plot = plotHost.plot(trace, layout = layout, config = config, classes = setOf("speeds-plot"))
		} else {
			existing.react(trace, layout = layout, config = config)
		}

		// Plotly.plot runs before the DOM node is fully laid out; resize after layout settles.
		plot?.elem?.let { elem ->
			window.requestAnimationFrame {
				Plots.resize(elem)
			}
		}
	}

	private fun showEmpty(message: String) {
		plot?.purge()
		plot = null
		plotHost.removeAll()
		pendingDraw = false
		statsElem.visible = false
		plotHost.visible = false
		emptyElem.content = message
		emptyElem.visible = true
	}
}


private class ExportRequestDisplay(
	val name: String,
	val detail: String,
	val elem: Component,
	val validate: () -> Boolean,
	val show: (SessionData, SessionExportResult.Succeeded.Output) -> Unit
)

private val exportRequestDisplays = mapOf<KClass<out SessionExportRequest>,(SessionExportRequest) -> ExportRequestDisplay>(

	SessionExportRequest.Filter::class to { request ->
		request as SessionExportRequest.Filter
		ExportRequestDisplay(
			name = "Filter",
			detail = if (request.filterType == PreprocessingFilterType.COMBO) {
				"${request.name} (Combination)"
			} else {
				request.name
			},
			elem = Div(), // TODO: do we need to show UI to collect args here?
			validate = {
				true
				// TODO: need a function here to collect args? eg
				//fun collectArgs(): Filter.Args
			},
			show = { session, out ->
				out as SessionExportResult.Succeeded.Output.Filter
				val path = Paths.join(session.path, out.path)
				PathPopup.show("Path to exported Filter: ${request.name}", path)
			}
		)
	}
)

private fun SessionExportRequest.display(): ExportRequestDisplay {
	val factory = exportRequestDisplays[this::class]
		?: throw NoSuchElementException("no display defined for ${this::class.simpleName}")
	return factory(this)
}


class SessionExportsMonitor(val session: SessionData?, val panelBottom: Container? = null, val logArea: Container? = null) : Div(classes = setOf("session-exports-monitor")) {

	companion object {
		const val TopSize = 3
	}

	private val elems = HashMap<String,ExportElem>()

	inner class ExportElem(export: SessionExportData) : Div(classes = setOf("export")) {

		var export: SessionExportData = export
			set(value) {

				// make sure it's the same export, just in case
				if (field.exportId != value.exportId) {
					throw Error("Can't update with different export")
				}

				field = value
			}

		fun redraw() {

			val monitor = this@SessionExportsMonitor
			val self = this@ExportElem

			removeAll()

			val export = this.export
			val display = export.getRequest().display()

			// left: result status indicator (or cancel action while running)
			div(classes = setOf("export-status")) {
				when (val result = export.getResult()) {

					null ->
						button("", icon = "fas fa-ban", classes = setOf("cancel")).apply {
							title = "Cancel export"
							onClick {
								self.cancel(this)
							}
						}

					is SessionExportResult.Canceled ->
						iconStyled("fas fa-ban", classes = setOf("icon", "status-canceled")).apply {
							title = "This export was canceled"
						}

					is SessionExportResult.Failed ->
						iconStyled("fas fa-exclamation-triangle", classes = setOf("icon", "status-failed")).apply {
							title = "The export failed: ${result.reason}"
						}

					is SessionExportResult.Succeeded ->
						button("", icon = "fas fa-location-arrow", classes = setOf("view")).apply {
							title = "Show the exported location"
							onClick {
								val session = monitor.session ?: return@onClick
								display.show(session, result.output)
							}
						}
				}
			}

			// middle: name and timestamp (fluid, truncates)
			div(classes = setOf("export-info")) {
				span("${display.name}: ${display.detail}", classes = setOf("name")) {
					title = "${display.name}: ${display.detail}"
				}
				span("on ${Date(export.created).toLocaleString()}", classes = setOf("time"))
			}

			// right: logs button, or a waiting spinner
			div(classes = setOf("export-actions")) {
				val clusterJobId = export.clusterJobId
				if (clusterJobId != null) {
					button("", icon = "far fa-file-alt").apply {
						title = "Show logs"
						onClick {
							ClusterJobLogViewer.open(
								clusterJobId,
								"Export",
								chrome = ClusterJobLogChrome.SessionDock,
								panelBottom = monitor.panelBottom,
							)
						}
					}
				} else {
					loading("Waiting", inline = true).apply {
						title = "Waiting for job"
					}
				}
			}
		}

		private fun cancel(button: Button) {

			val display = export.getRequest().display()

			confirmAction(
				caption = "Cancel ${display.name}: ${display.detail}?",
				question = "Stop the active export job? No additional data will be exported, and any partial output may be incomplete.",
				confirmLabel = "Cancel export",
				cancelLabel = "Keep exporting",
				confirmStyle = ButtonStyle.DANGER,
			) {

				// disable the button
				button.enabled = false

				AppScope.launch {
					Services.sessions.cancelExport(export.exportId)
				}
			}
		}
	}

	init {
		redraw()
	}

	fun setData(msg: RealTimeS2C.SessionSmallData) {

		// load the initial exports
		for (export in msg.exports) {
			ExportElem(export)
				.also { elems[it.export.exportId] = it }
		}

		redraw()
	}

	fun update(msg: RealTimeS2C.SessionExport) {

		elems[msg.export.exportId]

			// if the elem already exists, update it
			?.let { it.export = msg.export }

			// otherwise, make a new one
			?: ExportElem(msg.export)
				.also { elems[it.export.exportId] = it }

		redraw()
	}

	private fun redraw() {

		removeAll()

		if (elems.isEmpty()) {
			div("Nothing exported yet", classes = setOf("empty", "spaced"))
			return
		}

		// show the newest N exports
		val newestElems = elems.values
			.sortedByDescending { it.export.created }
			.let { it.subList(0, min(it.size, TopSize)) }

		for (elem in newestElems) {
			elem.redraw()
			add(elem)
		}

		// add a button to show all the exports if needed
		if (elems.size > TopSize) {
			div {
				button("Show More").onClick {
					this@SessionExportsMonitor.showAll()
				}
			}
		}
	}

	private fun showAll() {

		val win = Modal(
			caption = "Session Exports",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "max-height-dialog", "session-exports-monitor")
		)

		// get the not-newest N exports
		val notNewestElems = elems.values
			.sortedByDescending { it.export.created }
			.let { it.subList(min(it.size, TopSize), it.size) }

		for (elem in notNewestElems) {
			elem.redraw()
			win.add(elem)
		}

		win.show()
	}
}
