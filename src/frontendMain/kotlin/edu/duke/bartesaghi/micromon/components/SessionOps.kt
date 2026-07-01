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
import io.kvision.modal.Confirm
import io.kvision.modal.Modal
import io.kvision.progress.Progress
import io.kvision.progress.progress
import io.kvision.progress.progressNumeric
import io.kvision.toast.Toast
import io.kvision.utils.perc
import js.plotly.plot
import kotlinext.js.jsObject
import kotlinx.browser.localStorage
import kotlinx.browser.window
import kotlinx.coroutines.delay
import kotlin.js.Date
import kotlin.math.min
import kotlin.reflect.KClass


class SessionOps(val session: SessionData?, val panelBottom: Container? = null, val logArea: Container? = null) {

	val filesystemMonitor = SessionFilesystemMonitor()
	val transferMonitor = SessionTransferMonitor()
	val speedsMonitor = SessionSpeedsMonitor(session)
	val exportsMonitor = SessionExportsMonitor(session, panelBottom, logArea)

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

		// layout the tab
		elem.div {

			div {
				h1("Exports")
				add(exportsMonitor)
			}

			div {
				h1("Storage")
				add(filesystemMonitor)
			}

			div {
				h1("Transfer Speeds")
				add(speedsMonitor)
			}

			div {
				h1("File Transfers")
				add(transferMonitor)
			}
		}
	}

	fun export(request: SessionExportRequest) {

		val display = request.display()

		val win = Modal(
			caption = "Export ${display.name}: ${display.detail}",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "args-form-popup")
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


/** Start/stop/cancel controls for session daemons, shown in the Daemons panel. */
class SessionDaemonControls(
	private val session: SessionData?,
	private val onClear: (SessionDaemon) -> Unit = {},
) {

	private val canWrite = session?.let { SessionPermission.Write in it.permissions } ?: true

	private val cancelButton = daemonButton("Cancel", classes = setOf("cancel")).apply {
		enabled = false
		title = "Cancels all daemons"
		onClick { cancel() }
	}

	private val startButtons = listOf(SessionDaemon.mainDaemon()).associateWith { daemon ->
		daemonButton("Start", classes = setOf("start")).apply {
			enabled = false
			onClick { startDaemon(daemon) }
		}
	}

	private val stopButtons = SessionDaemon.values().associateWith { daemon ->
		daemonButton("Stop", classes = setOf("stop")).apply {
			enabled = false
			onClick { stopDaemon(daemon) }
		}
	}

	private val restartButtons = SessionDaemon.subDaemons().associateWith { daemon ->
		daemonButton("Restart", classes = setOf("restart")).apply {
			enabled = false
			onClick { restartDaemon(daemon) }
		}
	}

	private val clearButtons = SessionDaemon.subDaemons().associateWith { daemon ->
		daemonButton("Clear", classes = setOf("clear")).apply {
			enabled = false
			onClick { clearDaemon(daemon) }
		}
	}

	private val controlsByDaemon = SessionDaemon.values().associateWith { daemon ->
		Div(classes = setOf("session-daemon-controls")).apply {
			onClick { e -> e.stopPropagation() }
			if (!canWrite) {
				return@apply
			}
			if (daemon.isMainDaemon) {
				add(startButtons.getValue(daemon))
				add(stopButtons.getValue(daemon))
				add(cancelButton)
			} else {
				add(restartButtons.getValue(daemon))
				add(clearButtons.getValue(daemon))
				add(stopButtons.getValue(daemon))
			}
		}
	}

	/** Daemons a stop was requested for but that have not yet reported finished. */
	private val stoppingDaemons = mutableSetOf<SessionDaemon>()

	private var canceling = false

	fun controlsFor(daemon: SessionDaemon): Div =
		controlsByDaemon.getValue(daemon)

	private fun updateMainStartButton() {
		val main = SessionDaemon.mainDaemon()
		val keepDisabled = stoppingDaemons.isNotEmpty() ||
			SessionDaemon.values().any { stopButtons.getValue(it).enabled }
		startButtons.getValue(main).enabled = !keepDisabled
	}

	fun init(msg: RealTimeS2C.SessionStatus) {
		stoppingDaemons.clear()
		clearCancelingState()
		for (daemon in SessionDaemon.values()) {
			stopButtons.getValue(daemon).enabled = msg.isRunning(daemon)
			restartButtons[daemon]?.enabled = msg.isRunning(daemon)
			clearButtons[daemon]?.enabled = msg.isRunning(daemon)
		}
		updateMainStartButton()
		updateCancelButton()
	}

	fun daemonStarted(msg: RealTimeS2C.SessionDaemonStarted) {
		stoppingDaemons.remove(msg.daemon)
		stopButtons.getValue(msg.daemon).enabled = true
		restartButtons[msg.daemon]?.enabled = true
		clearButtons[msg.daemon]?.enabled = true
		updateMainStartButton()
		updateCancelButton()
	}

	fun daemonFinished(msg: RealTimeS2C.SessionDaemonFinished) {
		stoppingDaemons.remove(msg.daemon)
		restartButtons[msg.daemon]?.enabled = false
		clearButtons[msg.daemon]?.enabled = false
		stopButtons.getValue(msg.daemon).enabled = false
		updateMainStartButton()
		updateCancelButton()
	}

	private fun clearCancelingState() {
		canceling = false
		cancelButton.removeCssClass("canceling")
		cancelButton.text = "Cancel"
		cancelButton.title = "Cancels all daemons"
	}

	private fun setCancelingState() {
		canceling = true
		cancelButton.addCssClass("canceling")
		cancelButton.text = "Canceling…"
		cancelButton.title = "Click to send the cancel signal again"
		cancelButton.enabled = true
	}

	private fun updateCancelButton() {
		val hasRunningDaemons = SessionDaemon.values().any { daemon ->
			stopButtons.getValue(daemon).enabled
		}

		if (!hasRunningDaemons && !canceling) {
			cancelButton.enabled = false
			return
		}

		if (!hasRunningDaemons) {
			clearCancelingState()
			cancelButton.enabled = false
			return
		}

		cancelButton.enabled = true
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

	private fun cancel() {
		val hasRunningDaemons = SessionDaemon.values().any { daemon ->
			stopButtons.getValue(daemon).enabled
		}

		if (!canceling && !hasRunningDaemons) {
			return
		}

		if (!canceling) {
			for (daemon in SessionDaemon.values()) {
				if (stopButtons.getValue(daemon).enabled) {
					stoppingDaemons.add(daemon)
					restartButtons[daemon]?.enabled = false
					clearButtons[daemon]?.enabled = false
					stopButtons.getValue(daemon).enabled = false
				}
			}
			updateMainStartButton()
		}

		setCancelingState()

		AppScope.launch {
			val sessionId = sessionIdOrWarn() ?: return@launch
			try {
				Services.sessions.cancel(sessionId)
			} catch (t: Throwable) {
				t.reportError()
				Toast.error("Failed to cancel session: " + t.message)
			}
		}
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
				arg.required && argValues[arg] == null
			}
			if (!argsValid) {
				Toast.error("Can't start session, missing some required arguments")
				return@launch
			}

			startButtons.getValue(daemon).enabled = false
			stopButtons.getValue(daemon).enabled = true
			updateMainStartButton()
			updateCancelButton()

			try {
				Services.sessions.start(session.sessionId, daemon)
			} catch (t: Throwable) {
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
			button.enabled = true
		}

		AppScope.launch {
			val sessionId = sessionIdOrWarn() ?: return@launch
			try {
				Services.sessions.restart(sessionId, daemon)
			} catch (t: Throwable) {
				t.reportError()
				Toast.error("Failed to restart session: " + t.message)
			}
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
			button.enabled = true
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
		stoppingDaemons.add(daemon)
		restartButtons[daemon]?.enabled = false
		clearButtons[daemon]?.enabled = false
		stopButtons.getValue(daemon).enabled = false
		updateMainStartButton()
		updateCancelButton()

		AppScope.launch {
			val sessionId = sessionIdOrWarn() ?: return@launch
			try {
				Services.sessions.stop(sessionId, daemon)
			} catch (t: Throwable) {
				stoppingDaemons.remove(daemon)
				stopButtons.getValue(daemon).enabled = true
				if (daemon.isSubDaemon) {
					restartButtons.getValue(daemon).enabled = true
					clearButtons.getValue(daemon).enabled = true
				}
				updateMainStartButton()
				updateCancelButton()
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

		// If paths share the same root, only show the shortest one
		val filesystems = msg.filesystems.filter { fs ->
			val p = fs.path.trimEnd('/')
			msg.filesystems.none { other ->
				val q = other.path.trimEnd('/')
				q != p && (p == q || p.startsWith("$q/"))
			}
		}

		table(classes = setOf("filesystems")) {
			thead {
				tr {
					td()
					td("Filesystem")
					td("Type")
					td("Total")
					td("Available")
					td("Used")
					td()
				}
			}
			tbody {
				for (fs in filesystems) {
					tr {
						td {
							icon("fas fa-folder")
						}
						td(fs.path) // filesystem
						td(fs.type)
						td(fs.bytes.toBytesString(), align=Align.RIGHT) // total
						td(fs.bytesAvailable.toBytesString(), align=Align.RIGHT) // available
						td("${fs.used.let { it*100.0 }.toFixed(1)}%", align=Align.RIGHT) // used
						td(classes = setOf("bar")) {
							progress(0, 100) {
								progressNumeric((fs.used*100.0).toInt())
							}
						}
					}
				}
			}
		}
	}
}

class SessionJobsMonitor(val session: SessionData?, var panelBottom: Container? = null, var logArea: Container? = null) : Div(classes = setOf("jobs-monitor", "session-jobs-monitor")) {

	var onClear: (SessionDaemon) -> Unit = {}

	private val daemonControls = SessionDaemonControls(session) { onClear(it) }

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
				updateTimingState()
				updateCount()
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
	private val statusFilters = mutableSetOf(RunStatus.Waiting, RunStatus.Running)
	private val filterStatuses = listOf<RunStatus?>(null, RunStatus.Waiting, RunStatus.Running, RunStatus.Succeeded, RunStatus.Failed, RunStatus.Canceled)
	private val filterPills = LinkedHashMap<RunStatus?, Span>()
	private val filterPillCounts = LinkedHashMap<RunStatus?, Span>()
	private val filterStorageKey = "sessionJobsMonitor.statusFilter:${session?.sessionId ?: "new"}"

	private lateinit var headerElem: Div

	private val collapsedTab = Div(classes = setOf("jobs-collapsed-tab")).apply {
		title = "Show daemons panel"
		visible = false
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
		emptyTextElem = span("Loading jobs ...")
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
		badge(RunStatus.Waiting, "waiting", "status-waiting", "fas fa-circle")
		badge(RunStatus.Running, "running", "status-running", "fas fa-dot-circle")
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
	}

	private fun updateStats() {
		statsElem.visible = panelOpen && !jobsLoading
		updateFilterCounts()
		updateFilterAvailability()
		if (!filtersDisabled()) {
			applyFilters()
		}
		updateEmpty()
	}

	private fun setPanelOpen(open: Boolean) {
		panelOpen = open
		if (open) {
			removeCssClass("collapsed")
			collapsedTab.visible = false
			panelDisclosure.visible = true
		} else {
			addCssClass("collapsed")
			collapsedTab.visible = true
			panelDisclosure.visible = false
		}
		syncJobsPanelRightCollapsed(this, collapsed = !open)
		statsElem.visible = panelOpen && !jobsLoading
	}

	private fun showLogs(info: Info) {
		val jobName = when (info.category) {
			SessionJobsCategory.PreprocessingJobs -> info.name
			else -> info.category.label
		}
		val dock = panelBottom
		ClusterJobLogViewer(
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

	private fun setEmptyState(icon: String, text: String) {
		emptyIcon.icon = icon
		emptyTextElem.content = text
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

	private suspend fun initJobs(jobs: List<RealTimeS2C.SessionRunningJob>) {
		jobsLoading = true
		statsElem.visible = false
		updateFilterAvailability()
		setEmptyState("fas fa-inbox", "Loading jobs ...")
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
				jobsLoading -> setEmptyState("fas fa-inbox", "Loading jobs ...")
				infos.isEmpty() -> setEmptyState("fas fa-inbox", "No jobs yet")
			}
			showEmptyElem()
		} else {
			hideEmptyElem()
		}
	}
}


class SessionTransferMonitor : Div(classes = setOf("session-transfer-monitor")) {

	private class Info(
		val filename: String,
		val bytesTotal: Long
	) {

		private val progress = Progress(0, 100) {
			progressNumeric(0)
		}

		val elem = Tr {
			td(filename, classes = setOf("file"))
			td(bytesTotal.toBytesString(), classes = setOf("size"))
			td(classes = setOf("bar")) {
				add(progress)
			}
		}

		var bytesTransferred: Long = 0
			set(value) {
				field = value

				// update the progress bar
				progress.getFirstProgressBar()?.value = (100f*value.toFloat()/bytesTotal.toFloat()).toInt()
			}
	}

	private val waitingCount = Span()
	private val transferringCount = Span()
	private val finishedCount = Span()
	private val transferRows = Tbody()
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

		// show the file counts in a table
		table(classes = setOf("counts")) {
			thead {
				tr {
					td("Waiting")
					td("Transferring")
					td("Finished")
				}
			}
			tbody {
				tr {
					td {
						add(this@SessionTransferMonitor.waitingCount)
					}
					td {
						add(this@SessionTransferMonitor.transferringCount)
					}
					td {
						add(this@SessionTransferMonitor.finishedCount)
					}
				}
			}
		}

		// show the transferring files
		table(classes = setOf("transfers")) {
			thead {
				tr {
					td("File")
					td("Size")
					td("Progress")
				}
			}
			add(this@SessionTransferMonitor.transferRows)
		}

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

		val info = Info(msg.filename,  msg.bytesTotal)
		infos[info.filename] = info
		transferRows.add(info.elem)

		counts.waiting = waitingFiles.size
		counts.transferring = infos.size

		updateEmpty()
	}

	fun progress(msg: RealTimeS2C.SessionTransferProgress) {

		val info = infos[msg.filename] ?: return
		info.bytesTransferred = msg.bytesTransferred
	}

	fun finished(msg: RealTimeS2C.SessionTransferFinished) {

		val info = infos[msg.filename] ?: return

		info.bytesTransferred = info.bytesTotal

		// cleanup the entry after a bit
		AppScope.launch {

			delay(5000)

			infos.remove(info.filename)
			transferRows.remove(info.elem)

			counts.transferring = infos.size
			counts.finished += 1
		}

		updateEmpty()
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

	init {
		div(
			if (session == null) "No speeds to show yet" else "Initializing ...",
			classes = setOf("empty"),
		)
	}

	companion object {
		const val updateDelaySeconds = 2
	}

	private var waitingToUpdate = false

	fun transferFinished() {

		// the file transfer is finished, but the speeds might not have been updated yet
		// so wait a bit before reloading them
		// but if lots of transfers finish at once, try to batch calls together so we don't spam the backend

		// drop this update if one is already scheduled
		if (waitingToUpdate) {
			return
		}

		// otherwise, schedule another update
		waitingToUpdate = true
		AppScope.launch {
			delay(updateDelaySeconds*1000L)
			try {
				update()
			} finally {
				waitingToUpdate = false
			}
		}
	}

	fun update() {

		AppScope.launch {

			val sessionId = session?.sessionId ?: return@launch

			val speeds = try {
				Services.sessions.speeds(sessionId)
			} catch (t: Throwable) {
				t.reportError("can't get session speeds")
				return@launch
			}

			removeAll()

			if (speeds.transfers.isEmpty()) {
				div("No speeds to show yet", classes = setOf("empty"))
				return@launch
			}

			// filter outliers from the speeds
			val gbpsMax = (speeds.transfers.median() ?: 1.0)*4
			val filteredGbps = speeds.transfers.filter { it <= gbpsMax }
			val outliers = speeds.transfers.filter { it > gbpsMax }

			// get the average speed
			val avgGbps = speeds.transfers.average()

			// show some stats
			val statMsgs = mutableListOf("Average speed = ${avgGbps.toFixed(1)} Gpbs")
			if (outliers.isNotEmpty()) {
				statMsgs.add("${outliers.size} outliers above ${gbpsMax.toFixed(1)} Gbps")
			}
			div(statMsgs.joinToString(", "))

			// show the speeds in plot
			plot(
				jsObject {
					y = filteredGbps.toTypedArray()
					mode = "markers"
					marker = jsObject {
						size = 6
						color = IntArray(filteredGbps.size) { it }
					}
					hovertemplate = "%{y} Gbps"
					type = "scattergl"
				},
				layout = jsObject {
					xaxis = jsObject {
						showspikes = false
						showticklabels = false
						showgrid = false
					}
					yaxis = jsObject {
						title = "Speed (Gbps)"
						titlefont = jsObject {
							size = 12
						}
						automargin = true
					}
					showlegend = false
					margin = jsObject {
						r = 0
						b = 0
						t = 20
					}
					hovermode = "closest"
					shapes = arrayOf(
						// show average line
						jsObject {
							type = "line"
							x0 = 0
							x1 = speeds.transfers.size - 1
							y0 = avgGbps
							y1 = avgGbps
							line = jsObject {
								width = 3
							}
						}
					)
				},
				config = jsObject {
					responsive = true
				},
				classes = setOf("speeds-plot")
			)
		}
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
			detail = request.name,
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

			removeAll()

			// show a logs button, or a waiting spinner
			val clusterJobId = export.clusterJobId
			if (clusterJobId != null) {
				button("", icon = "far fa-file-alt").apply {
					title = "Show logs"
					onClick {
						ClusterJobLogViewer(
							clusterJobId,
							"Export",
							chrome = ClusterJobLogChrome.ProjectOverlay,
							area = monitor.logArea,
						)
					}
				}
			} else {
				icon("fas fa-spinner fa-pulse")
			}

			val display = export.getRequest().display()

			// show the result, if any
			when (val result = export.getResult()) {

				null ->
					button("", icon = "fas fa-ban", classes = setOf("cancel")).apply {
						title = "Cancel export"
						onClick {
							cancel(this)
						}
					}

				is SessionExportResult.Canceled ->
					iconStyled("fas fa-ban", classes = setOf("icon")).apply {
						title = "This export was canceled"
					}

				is SessionExportResult.Failed ->
					iconStyled("fas fa-exclamation-triangle", classes = setOf("icon")).apply {
						title = "The export failed: ${result.reason}"
					}

				is SessionExportResult.Succeeded ->
					button("", icon = "fas fa-eye").apply {
						title = "Show the result"
						onClick {
							val session = monitor.session ?: return@onClick
							display.show(session, result.output)
						}
					}
			}

			// show a name for the export
			span("${display.name}: ${display.detail}", classes = setOf("name"))

			// show the timestamp
			span("on ${Date(export.created).toLocaleString()}")
		}

		private fun cancel(button: Button) {

			val display = export.getRequest().display()

			// confirm the cancelation
			Confirm.show(
				"Really cancel this export?",
				"Are you sure you want to cancel ${display.name}: ${display.detail}"
			) {

				// disable the button
				button.enabled = false
				button.icon = "fas fa-spinner fa-pulse"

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
