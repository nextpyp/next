package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.IconStyled
import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
import edu.duke.bartesaghi.micromon.components.forms.enableClickIf
import edu.duke.bartesaghi.micromon.components.forms.enabled
import edu.duke.bartesaghi.micromon.components.forms.refreshInlineBlockFormActions
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.html.*
import io.kvision.modal.Modal
import io.kvision.moment.Moment
import io.kvision.toast.Toast
import io.kvision.utils.perc
import kotlinext.js.jsObject
import kotlinx.browser.localStorage
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import kotlin.js.Date


/**
 * Provides a UI for monitoring cluster jobs from e.g. SLURM
 */
class JobsMonitor(
	val panelBottom: Container,
	val project: ProjectData,
	val elem: Container,
	val getJobs: () -> Iterable<JobData>,
	/** When supplied, logs fill this container (eg, the project main area) instead of a modal popup. */
	var area: Container? = null,
	/** When false, only the Jobs tab is shown (e.g. project block views). */
	runTabEnabled: Boolean = true,
	/** When true, clicking a block name in a job row opens a menu of block actions (project page only). */
	linkBlockNames: Boolean = false,
) {

	private val linkBlockNames = linkBlockNames

	/**
	 * Graph actions to offer in the block name menu, below Open block. Rebuilt each time a menu
	 * opens, so the host can offer them only while the graph is on screen.
	 */
	var blockNameGraphActions: ((jobId: String) -> List<RowActionsMenu.Item>)? = null

	/** Whether the Run tab is available; can be toggled at runtime. */
	var runTabEnabled: Boolean = runTabEnabled
		private set

	companion object {
		const val IconWaiting = "fas fa-clock"
		const val IconRunning = "fas fa-play-circle job-running-indicator"
		const val IconSucceeded = "fas fa-check-circle"
		const val IconFailed = "fas fa-times-circle"
		const val IconCanceled = "fas fa-minus-circle"
		const val DefaultClusterJobName = "Job"
		const val DeletedLabel = "(block was deleted)"
		const val DeletedLogsText = "These logs are no longer available"
		const val BlockNameMenuTitle = "Show block options"
		const val StopBlockTitle = "Stop this block and any blocks waiting on it"

		/** Cluster-job rows above this stay collapsed and out of the DOM until the block row is opened. */
		const val ClusterJobsInlineLimit = 40

		private fun applyStatusClass(elem: Widget, status: RunStatus) {
			for (s in RunStatus.values()) {
				elem.removeCssClass("status-${s.name.lowercase()}")
			}
			elem.addCssClass("status-${status.name.lowercase()}")
		}

		/** Compact duration like "45s", "1m 23s", "2h 5m" */
		fun formatDurationMs(ms: Double): String {
			val totalSec = (ms/1000.0).toLong().coerceAtLeast(0)
			val h = totalSec/3600
			val m = (totalSec%3600)/60
			val s = totalSec%60
			return when {
				h > 0 -> "${h}h ${m}m"
				m > 0 -> "${m}m ${s}s"
				else -> "${s}s"
			}
		}

		/** "1 h 14 min", "14 min" or "42 s": how long a job has run, for a stop confirmation. */
		fun formatElapsedForConfirm(ms: Double): String {
			val totalSec = (ms/1000.0).toLong().coerceAtLeast(0)
			val h = totalSec/3600
			val m = (totalSec%3600)/60
			val s = totalSec%60
			return when {
				h > 0 -> "$h h $m min"
				m > 0 -> "$m min"
				else -> "$s s"
			}
		}

		/** Asks before a running job is stopped; [onConfirm] runs only on "Stop". */
		fun confirmStop(caption: String, question: String, onConfirm: () -> Unit) =
			confirmAction(
				caption = caption,
				question = question,
				confirmLabel = "Stop",
				cancelLabel = "Keep running",
				confirmStyle = ButtonStyle.DANGER,
				onConfirm = onConfirm,
			)
	}

	/** Per-status unit tally used to drive aggregate progress bars */
	private class Counts {
		var succeeded = 0
		var running = 0
		var failed = 0
		var canceled = 0
		var waiting = 0
		val total: Int get() = succeeded + running + failed + canceled + waiting
		val done: Int get() = succeeded + failed + canceled
		operator fun plusAssign(other: Counts) {
			succeeded += other.succeeded
			running += other.running
			failed += other.failed
			canceled += other.canceled
			waiting += other.waiting
		}
	}

	/**
	 * Render a terminal-state tally as icon chips, using the same status symbols as the
	 * header filter badges, followed by the total count.
	 */
	private fun Container.addStatusBreakdown(numSucceeded: Int, numFailed: Int, numCanceled: Int, total: Int, hoverOnly: Boolean = false) {
		div(classes = setOfNotNull("status-breakdown", "hover-only".takeIf { hoverOnly })) {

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

			// match the filter-bar ordering and symbols: total ("All") first, then the statuses
			span(classes = setOf("breakdown-chip", "total")) {
				title = "$total total"
				iconStyled("fas fa-list", classes = setOf("chip-icon"))
				span("$total", classes = setOf("chip-count"))
			}
			chip(numSucceeded, "status-succeeded", IconSucceeded, "succeeded")
			chip(numFailed, "status-failed", IconFailed, "failed")
			chip(numCanceled, "status-canceled", IconCanceled, "canceled")
		}
	}

	/** Drives all running-job elapsed/ETA timers from a single 1s interval */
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

	private inner class RunEntry(
		val runId: Int,
		val timestamp: Date
	) {

		val jobEntries = HashMap<String,JobEntry>()

		var status: RunStatus = RunStatus.Waiting
			private set

		val statusElem = IconStyled("", classes = setOf("status-icon"))
		val runIdElem = Span("Run", classes = setOf("run-id"))
		val metaElem = Span("", classes = setOf("meta"))
		val labelElem = Div(classes = setOf("label")) {
			add(runIdElem)
			add(metaElem)
		}
		val actionsElem = Div(classes = setOf("row-actions"))
		val cancelButton = Button(
			"Stop",
			classes = setOf("stop", "jobs-action-btn")
		).apply {
			title = "Cancel this run"
			enableClickIf(project.canWrite()) { event ->
				cancel()
				// prevent the disclosure from collapsing
				event.stopPropagation()
			}
		}
		val progressElem = Div(classes = setOf("run-progress"))
		val jobsElem = Div()

		val elem = Disclosure(
			label = {
				add(statusElem)
				add(labelElem)
				add(progressElem)
				add(actionsElem)
			},
			disclosed = {
				add(jobsElem)
			},
			classes = setOf("run", "jobs-tree-row")
		)

		private fun setStatus(value: RunStatus) {
			status = value
			statusElem.icon = value.toIcon()
			applyStatusClass(elem, value)
			updateProgress()
			if (value != RunStatus.Running) {
				clearStoppingState()
			}
		}

		private fun clearStoppingState() {
			elem.removeCssClass("stopping")
			cancelButton.removeCssClass("stopping")
			cancelButton.text = "Stop"
			cancelButton.title = "Cancel this run"
		}

		/** Aggregate progress across every cluster job (or the job itself if it has none yet) */
		fun updateProgress() {

			// once the run ends, replace the aggregate bar with a text tally of how many
			// blocks ended in each category (mirrors the per-job summary)
			if (status == RunStatus.Succeeded || status == RunStatus.Failed || status == RunStatus.Canceled) {

				val total = jobEntries.size
				progressElem.removeAll()
				if (total <= 0) {
					progressElem.visible = false
					return
				}

				var numSucceeded = 0
				var numFailed = 0
				var numCanceled = 0
				for (jobEntry in jobEntries.values) {
					when (jobEntry.status) {
						RunStatus.Succeeded -> numSucceeded++
						RunStatus.Failed -> numFailed++
						RunStatus.Canceled -> numCanceled++
						else -> Unit
					}
				}

				progressElem.visible = true
				progressElem.addStatusBreakdown(numSucceeded, numFailed, numCanceled, total, hoverOnly = true)
				return
			}

			// only show the aggregate bar while the run is actively running
			if (status != RunStatus.Running) {
				progressElem.removeAll()
				progressElem.visible = false
				return
			}

			val counts = Counts()
			for (jobEntry in jobEntries.values) {
				val cjobs = jobEntry.clusterJobEntries.values
				if (cjobs.isEmpty()) {
					counts += jobEntry.unitCount()
				} else {
					for (cjob in cjobs) {
						counts += cjob.counts()
					}
				}
			}

			val total = counts.total
			progressElem.visible = total > 0
			progressElem.removeAll()
			if (total <= 0) {
				return
			}

			progressElem.div(classes = setOf("array-bar")) {

				fun seg(num: Int, statusClass: String, label: String) {
					if (num <= 0) {
						return
					}
					div(classes = setOf("seg", statusClass)) {
						width = (num.toDouble()/total*100.0).perc
						title = "$label: $num"
					}
				}

				seg(counts.succeeded, "status-succeeded", "Succeeded")
				seg(counts.running, "status-running", "Running")
				seg(counts.failed, "status-failed", "Failed")
				seg(counts.canceled, "status-canceled", "Canceled")
			}
			progressElem.span(
				"${counts.done}/$total",
				classes = setOf("run-progress-count")
			)
		}

		fun init(msg: RealTimeS2C.ProjectRunInit) {

			jobsElem.removeAll()
			jobEntries.clear()

			val jobs = getJobs().associateBy { it.jobId }
			for (jobId in msg.jobIds) {

				// start a new job entry
				val entry = JobEntry(jobId, jobs[jobId])

				jobEntries[jobId] = entry
				jobsElem.add(entry.elem)
			}
			updateCancelable()
		}

		fun init(data: ProjectRunData, jobsById: Map<String, JobData>) {

			setStatus(data.status)

			jobsElem.removeAll()
			jobEntries.clear()

			for (jobData in data.jobs) {
				val entry = JobEntry(jobData.jobId, jobsById[jobData.jobId])
				jobEntries[jobData.jobId] = entry
				jobsElem.add(entry.elem)
				entry.init(jobData)
			}
			updateCancelable()
		}

		init {
			actionsElem.add(cancelButton)
			setStatus(RunStatus.Waiting)
		}

		fun start(@Suppress("UNUSED_PARAMETER") msg: RealTimeS2C.ProjectRunStart) {
			setStatus(RunStatus.Running)
		}

		fun finish(msg: RealTimeS2C.ProjectRunFinish) {
			setStatus(msg.status)
			updateCancelable()
		}

		fun updateCancelable() {
			cancelable = jobEntries.values.any { it.status == RunStatus.Waiting || it.status == RunStatus.Running }
		}

		var cancelable: Boolean
			get() = cancelButton.visible
			set(value) { cancelButton.visible = value }

		/** Earliest start among this run's cluster jobs, or null if none has started. */
		private fun startedAtMs(): Double? =
			jobEntries.values.mapNotNull { it.startedAtMs() }.minOrNull()

		/**
		 * Asks before stopping the run; a second click while it is already stopping
		 * re-sends the signal without asking again.
		 */
		fun cancel() {

			if (!cancelable) {
				return
			}
			if (elem.hasCssClass("stopping")) {
				sendCancel()
				return
			}

			val active = jobEntries.values.filter { it.status == RunStatus.Waiting || it.status == RunStatus.Running }
			val names = active.mapNotNull { it.job?.numberedName }
			val what = when {
				names.size == 1 -> "Stop Run $runId (${names[0]})?"
				names.isNotEmpty() -> "Stop Run $runId (${names.size} blocks: ${names.joinToString(", ")})?"
				else -> "Stop Run $runId?"
			}
			val since = startedAtMs()
				?.let { " It has run for ${formatElapsedForConfirm(Date.now() - it)}." }
				?: " It has not started yet."
			confirmStop(
				caption = "Stop this run?",
				question = "$what$since This cannot be undone.",
			) {
				sendCancel()
			}
		}

		private fun sendCancel() {

			if (!cancelable) {
				return
			}

			// switch to the "stopping" state, but keep the button clickable so the
			// user can re-issue the same cancel signal (eg, to nudge stuck jobs)
			val wasStopping = elem.hasCssClass("stopping")
			elem.addCssClass("stopping")
			cancelButton.addCssClass("stopping")
			cancelButton.text = "Stopping…"
			cancelButton.title = "Click to send the stop signal again"

			// Only refresh the inline Run/Stop chip when Parameters is actually open for
			// one of this run's blocks — never force a parameters form onto the project page.
			fun refreshInlineChip() {
				if (BlockArgsForm.inlineContainer != null) {
					BlockArgsForm.currentNode?.jobId?.let { jobId ->
						if (jobId in jobEntries) {
							refreshInlineBlockFormActions()
						}
					}
				}
			}

			AppScope.launch {
				try {
					Services.projects.cancelRun(project.owner.id, project.projectId, runId)
				} catch (t: Throwable) {
					t.reportError()
					Toast.error("Failed to stop the run: " + (t.message ?: "(unknown)"))
					// the server never got the stop signal from this click,
					// so don't keep saying a stop is underway unless an earlier click did get through
					if (!wasStopping) {
						clearStoppingState()
						refreshInlineChip()
					}
				}
			}

			refreshInlineChip()
		}

		fun jobDeleted(jobId: String): Boolean {

			val job = jobEntries.remove(jobId)
				?: return false

			jobsElem.remove(job.elem)
			return true
		}

		inner class JobEntry(
			val jobId: String,
			job: JobData?
		) {

			var job: JobData? = job
				private set

			var status: RunStatus = RunStatus.Waiting
				private set

			/** In submission order (Launch, Split, Merge), which the failed-run banner reads. */
			val clusterJobEntries = LinkedHashMap<String,ClusterJobEntry>()

			/** Why the block failed to launch, from the live [RealTimeS2C.JobFinish]; not kept across a reload. */
			var launchErrorMessage: String? = null
				private set

			/** False while a long cluster-job list is collapsed and its leaves are not in the DOM. */
			private var clusterJobsMounted = true

			/** True once this row has crossed [ClusterJobsInlineLimit] and leaves mount only while open. */
			private var lazyClusterJobs = false

			/** Avoids rescanning every cluster job on each Jobs-panel filter pass. */
			private var displayedStatusCache: RunStatus? = null

			val statusElem = IconStyled("", classes = setOf("status-icon"))
			val clusterJobsElem = Div(classes = setOf("cluster-jobs"))

			val blockNameLinkable = linkBlockNames && job != null

			val nameElem = Span(
				job?.numberedName ?: DeletedLabel,
				classes = setOf("name") + if (blockNameLinkable) setOf("jobs-block-name-link") else emptySet(),
			).apply {
				if (linkBlockNames) {
					if (blockNameLinkable) {
						title = BlockNameMenuTitle
					}
					// the handler outlives the deleted-block case: a row can gain its job later, via updateJob
					onClick { event ->
						event.stopPropagation()
						if (this@JobEntry.job == null) {
							return@onClick
						}
						val anchor = getElement() as? HTMLElement
							?: return@onClick
						RowActionsMenu.toggle(anchor, blockNameMenuItems())
					}
				}
			}

			val timingElem = Span("", classes = setOf("timing")).apply {
				visible = false
				title = "Total component runtime"
			}

			val stopButton = Button(
				"Stop",
				classes = setOf("stop", "jobs-action-btn")
			).apply {
				title = StopBlockTitle
				visible = false
				enableClickIf(project.canWrite()) { event ->
					cancel()
					// prevent the disclosure from toggling
					event.stopPropagation()
				}
			}
			val actionsElem = Div(classes = setOf("row-actions")).apply {
				add(stopButton)
			}

			/** True after a stop signal was sent for this block, until the block finishes */
			var stopping = false
				private set

			val elem = Disclosure(
				label = {
					add(statusElem)
					add(nameElem)
					add(timingElem)
					add(actionsElem)
				},
				disclosed = {
					add(clusterJobsElem)
				},
				classes = setOf("job", "jobs-tree-row") +
					if (blockNameLinkable) setOf("jobs-has-block-link") else emptySet(),
			)

			private fun blockNameMenuItems(): List<RowActionsMenu.Item> =
				buildList {
					add(RowActionsMenu.Item("Open block", "far fa-eye") {
						BlockPaths.go(project, jobId, BlockPageTab.View)
					})
					blockNameGraphActions?.let { addAll(it(jobId)) }
				}

			/** Tally for a job with no cluster jobs yet: a single unit in its current state */
			fun unitCount(): Counts =
				Counts().apply {
					when (status) {
						RunStatus.Waiting -> waiting = 1
						RunStatus.Running -> running = 1
						RunStatus.Succeeded -> succeeded = 1
						RunStatus.Failed -> failed = 1
						RunStatus.Canceled -> canceled = 1
					}
				}

			private fun setStatus(value: RunStatus) {
				status = value
				refreshDisplay()
				updateBlockTiming()
				updateStoppable()
				this@RunEntry.updateProgress()
			}

			private fun updateStoppable() {
				val active = status == RunStatus.Waiting || status == RunStatus.Running
				if (!active) {
					clearStoppingState()
				}
				stopButton.visible = active
			}

			private fun clearStoppingState() {
				stopping = false
				elem.removeCssClass("stopping")
				stopButton.removeCssClass("stopping")
				stopButton.text = "Stop"
				stopButton.title = StopBlockTitle
			}

			/**
			 * Stops just this block (and anything waiting downstream of it),
			 * leaving the other blocks in the run going.
			 */
			fun cancel() {

				if (status != RunStatus.Waiting && status != RunStatus.Running) {
					return
				}
				// a second click while stopping (this block or its whole run) just re-sends the signal: no need to ask again
				if (stopping || this@RunEntry.elem.hasCssClass("stopping")) {
					sendCancel()
					return
				}

				val name = job?.numberedName ?: "this block"
				val since = startedAtMs()
					?.takeIf { status == RunStatus.Running }
					?.let { " It has run for ${formatElapsedForConfirm(Date.now() - it)}." }
					?: " It has not started yet."
				confirmStop(
					caption = "Stop this block?",
					question = "Stop $name?$since Blocks waiting on it stop too. This cannot be undone.",
				) {
					sendCancel()
				}
			}

			/** Earliest start among this block's cluster jobs, or null if none has started. */
			fun startedAtMs(): Double? =
				clusterJobEntries.values.mapNotNull { it.launchedAtMs?.toDouble() }.minOrNull()

			private fun sendCancel() {

				if (status != RunStatus.Waiting && status != RunStatus.Running) {
					return
				}

				// switch to the "stopping" state, but keep the button clickable so the
				// user can re-issue the same cancel signal (eg, to nudge stuck jobs)
				val wasStopping = stopping
				stopping = true
				elem.addCssClass("stopping")
				stopButton.addCssClass("stopping")
				stopButton.text = "Stopping…"
				stopButton.title = "Click to send the stop signal again"

				fun refreshInlineChip() {
					if (BlockArgsForm.inlineContainer != null && BlockArgsForm.currentNode?.jobId == jobId) {
						refreshInlineBlockFormActions()
					}
				}

				AppScope.launch {
					try {
						Services.projects.cancelJob(project.owner.id, project.projectId, runId, jobId)
					} catch (t: Throwable) {
						t.reportError()
						Toast.error("Failed to stop the block: " + (t.message ?: "(unknown)"))
						// the server never got the stop signal from this click,
						// so don't keep saying a stop is underway unless an earlier click did get through
						if (!wasStopping) {
							clearStoppingState()
							refreshInlineChip()
						}
					}
				}

				refreshInlineChip()
			}

			/**
			 * Status shown on the Jobs tab for this block: queued cluster work stays
			 * Waiting even after the block process has launched.
			 *
			 * Cached until [refreshDisplay]. Filtering the Jobs panel reads this for every
			 * loaded block row, and a long cluster-job list must not be walked twice per click.
			 */
			fun displayedStatus(): RunStatus {
				displayedStatusCache?.let { return it }
				return computeDisplayedStatus().also { displayedStatusCache = it }
			}

			private fun computeDisplayedStatus(): RunStatus {
				if (status != RunStatus.Running) {
					return status
				}
				val cluster = clusterJobEntries.values
				if (cluster.isEmpty()) {
					return status
				}
				var anyRunning = false
				var anyWaiting = false
				for (cjob in cluster) {
					val counts = cjob.counts()
					if (counts.running > 0) {
						anyRunning = true
					}
					if (counts.waiting > 0 || cjob.status == RunStatus.Waiting) {
						anyWaiting = true
					}
				}
				return when {
					anyRunning -> RunStatus.Running
					anyWaiting -> RunStatus.Waiting
					else -> status
				}
			}

			fun refreshDisplay() {
				displayedStatusCache = null
				val shown = displayedStatus()
				statusElem.icon = shown.toIcon()
				applyStatusClass(elem, shown)
			}

			/** Sum of constituent component runtimes; shown once the block has finished */
			private fun updateBlockTiming() {
				if (status == RunStatus.Waiting || status == RunStatus.Running) {
					timingElem.visible = false
					timingElem.content = ""
					return
				}

				val totalMs = clusterJobEntries.values.sumOf { it.durationMs() ?: 0.0 }
				if (totalMs <= 0.0) {
					timingElem.visible = false
					timingElem.content = ""
					return
				}

				timingElem.addCssClass("ended")
				timingElem.content = formatDurationMs(totalMs)
				timingElem.visible = true
			}

			private fun updateDisclosureIcon() {

				// only show the disclosure icon if we have any cluster jobs
				elem.iconVisible = clusterJobEntries.isNotEmpty()
			}

			fun updateJob(job: JobData) {
				this.job = job
				nameElem.content = job.numberedName
				if (linkBlockNames) {
					nameElem.addCssClass("jobs-block-name-link")
					elem.addCssClass("jobs-has-block-link")
					nameElem.title = BlockNameMenuTitle
				}
			}

			fun init(data: JobRunData) {

				setStatus(data.status)

				clusterJobsElem.removeAll()
				clusterJobEntries.clear()
				lazyClusterJobs = false
				clusterJobsMounted = data.clusterJobs.size <= ClusterJobsInlineLimit
				elem.onOpenChanged = null

				for (cjob in data.clusterJobs) {
					val entry = ClusterJobEntry(
						cjob.clusterJobId,
						cjob.webName ?: DefaultClusterJobName,
						cjob.status,
						cjob.arrayInfo?.size,
						launchedMs = cjob.launchedTimestamp?.toDouble(),
						finishedMs = cjob.finishedTimestamp?.toDouble()
					)
					if (cjob.arrayInfo != null) {
						entry.numStarted = cjob.arrayInfo.started
						entry.arrayFinished(cjob.arrayInfo.ended, cjob.arrayInfo.canceled, cjob.arrayInfo.failed)
					}
					if (cjob.status == RunStatus.Running && cjob.launchedTimestamp == null) {
						entry.markStarted(this@RunEntry.timestamp.getTime())
					}
					addClusterJobEntry(entry)
				}

				if (!clusterJobsMounted) {
					lazyClusterJobs = true
					elem.onOpenChanged = { open -> syncClusterJobMount(open) }
					elem.open = false
				}

				updateDisclosureIcon()
				refreshDisplay()
				updateBlockTiming()
				this@RunEntry.updateProgress()
			}

			private fun addClusterJobEntry(entry: ClusterJobEntry) {
				if (entry.clusterJobId in clusterJobEntries) {
					return
				}
				clusterJobEntries[entry.clusterJobId] = entry
				if (clusterJobsMounted) {
					clusterJobsElem.add(entry.elem)
				}
			}

			/**
			 * Long cluster-job lists stay out of the vnode until the row is opened.
			 * Realtime updates still land in [clusterJobEntries] while the leaves are detached.
			 */
			private fun syncClusterJobMount(open: Boolean) {
				if (open) {
					if (clusterJobsMounted) {
						return
					}
					clusterJobsMounted = true
					val entries = clusterJobEntries.values.toList()
					clusterJobsElem.batch {
						for (entry in entries) {
							clusterJobsElem.add(entry.elem)
						}
					}
				} else {
					if (!clusterJobsMounted) {
						return
					}
					clusterJobsMounted = false
					clusterJobsElem.batch {
						clusterJobsElem.removeAll()
					}
				}
			}

			/** First time this row grows past [ClusterJobsInlineLimit], collapse it and detach the leaves. */
			private fun ensureLazyClusterJobs() {
				if (lazyClusterJobs || clusterJobEntries.size <= ClusterJobsInlineLimit) {
					return
				}
				lazyClusterJobs = true
				elem.onOpenChanged = { open -> syncClusterJobMount(open) }
				if (elem.open) {
					elem.open = false
				} else {
					syncClusterJobMount(false)
				}
			}

			fun submitClusterJob(msg: RealTimeS2C.ClusterJobSubmit) {
				if (msg.clusterJobId in clusterJobEntries) {
					return
				}
				addClusterJobEntry(
					ClusterJobEntry(
						msg.clusterJobId,
						msg.clusterJobName ?: DefaultClusterJobName,
						RunStatus.Waiting,
						msg.arraySize
					)
				)
				ensureLazyClusterJobs()
				updateDisclosureIcon()
				refreshDisplay()
				this@RunEntry.updateProgress()
			}

			fun startClusterJob(msg: RealTimeS2C.ClusterJobStart) {
				clusterJobEntries[msg.clusterJobId]?.apply {
					markStarted(Date.now())
					status = RunStatus.Running
				}
				refreshDisplay()
			}

			fun startClusterJobArray(msg: RealTimeS2C.ClusterJobArrayStart) {
				clusterJobEntries[msg.clusterJobId]?.apply {
					markStarted(Date.now())
					numStarted = msg.numStarted
				}
			}

			fun finishClusterJobArray(msg: RealTimeS2C.ClusterJobArrayEnd) {
				clusterJobEntries[msg.clusterJobId]?.arrayFinished(msg.numEnded, msg.numCanceled, msg.numFailed)
			}

			fun finishClusterJob(msg: RealTimeS2C.ClusterJobEnd) {
				clusterJobEntries[msg.clusterJobId]?.let { job ->

					job.status = when (msg.resultType) {
						ClusterJobResultType.Success -> RunStatus.Succeeded
						ClusterJobResultType.Failure -> RunStatus.Failed
						ClusterJobResultType.Canceled -> RunStatus.Canceled
					}

					// HACKHACK: sometimes we don't get finish events for each array job... I guess they get lost somehow
					// but since the whole cluster job is done, just mark all the array jobs done too
					job.arrayFinished(job.numStarted, job.numCanceled, job.numFailed)
				}
			}

			init {
				setStatus(RunStatus.Waiting)
			}

			fun start(@Suppress("UNUSED_PARAMETER") msg: RealTimeS2C.JobStart) {
				setStatus(RunStatus.Running)
			}

			fun finish(msg: RealTimeS2C.JobFinish) {
				launchErrorMessage = msg.errorMessage
				setStatus(msg.status)

				if (msg.errorMessage != null) {
					// add a button to show the error
					elem.labelElem.button("", icon = IconFailed, classes = setOf("jobs-action-btn", "error")).apply {
						title = "View job launch error message"
						onClick {
							val win = Modal(
								caption = "Job launch failed",
								escape = true,
								closeButton = true,
								classes = setOf("dashboard-popup")
							)
							win.div(msg.errorMessage)
							win.show()
						}
					}
				}
			}

			fun highlight() {

				// make sure the job entry is showing
				// ie, the ancestors are all disclosed
				this@JobsMonitor.periodElems.values
					.find { this@RunEntry.elem in it.disclosedElem.getChildren() }
					?.open = true
				this@RunEntry.elem.open = true
				elem.open = true

				// flash the whole block entry (label + cluster jobs) as one region
				elem.flash()
			}

			inner class ClusterJobEntry(
				val clusterJobId: String,
				val name: String,
				status: RunStatus,
				val arraySize: Int?,
				/** epoch millis the job started running, if known (e.g. loaded from history) */
				launchedMs: Double? = null,
				/** epoch millis the job finished, if known (e.g. loaded from history) */
				finishedMs: Double? = null
			) {

				var status = status
					set (value) {
						field = value
						updateStatus()
					}

				var numStarted = 0
					set (value) {
						field = value
						updateCount()
					}

				var numEnded = 0
					private set
				var numCanceled = 0
					private set
				var numFailed = 0
					private set

				fun arrayFinished(numEnded: Int, numCanceled: Int, numFailed: Int) {
					this.numEnded = numEnded
					this.numCanceled = numCanceled
					this.numFailed = numFailed
					// for split jobs, the span runs from the first element starting to the
					// last element ending: capture the end as soon as every element has ended
					val total = arraySize
					if (total != null && startMs != null && endMs == null && numEnded >= total) {
						endMs = Date.now()
						unregisterTicker(ticker)
					}
					updateCount()
				}

				val statusElem = IconStyled("", classes = setOf("status-icon"))
				val countElem = Div(null, classes = setOf("count"))
				val timingElem = Span("", classes = setOf("timing")).apply { visible = false }

				/** wall-clock start of this job (epoch ms); null until it starts */
				private var startMs: Double? = launchedMs

				val launchedAtMs: Long?
					get() = startMs?.toLong()
				/** wall-clock end of this job (epoch ms); null until it ends */
				private var endMs: Double? = finishedMs
				private val ticker: () -> Unit = { updateTiming() }

				val logsButton = Button(
					"Logs",
					icon = "far fa-file-alt",
					classes = setOf("jobs-action-btn")
				).apply {
					val job = job
					if (job != null) {
						title = "Show the logs"
						onClick { event ->
							event.stopPropagation()
							ClusterJobLogViewer.open(
								clusterJobId,
								name,
								chrome = ClusterJobLogChrome.ProjectOverlay,
								panelBottom = panelBottom,
								area = area,
								blockLabel = this@JobEntry.job?.numberedName,
								startedAtMs = launchedAtMs,
							)
						}
					} else {
						title = DeletedLogsText
						enabled = false
					}
				}

				val elem = Div(classes = setOfNotNull("cluster-job", "jobs-tree-leaf", "array".takeIf { arraySize != null })) {
					div(classes = setOf("label-row")) {
						add(statusElem)
						span(name, classes = setOf("name"))
						add(timingElem)
						add(logsButton)
					}
					add(countElem)
				}

				fun markStarted(ms: Double) {
					if (startMs == null) {
						startMs = ms
					}
				}

				/** Elapsed ms for this component; null if it never started */
				fun durationMs(): Double? {
					val start = startMs ?: return null
					val end = endMs ?: when (status) {
						RunStatus.Waiting -> return null
						RunStatus.Running -> Date.now()
						else -> Date.now()
					}
					return (end - start).coerceAtLeast(0.0)
				}

				/** Per-status unit tally for this cluster job (1 unit if not an array) */
				fun counts(): Counts {
					val c = Counts()
					val total = arraySize
					if (total == null) {
						when (status) {
							RunStatus.Waiting -> c.waiting = 1
							RunStatus.Running -> c.running = 1
							RunStatus.Succeeded -> c.succeeded = 1
							RunStatus.Failed -> c.failed = 1
							RunStatus.Canceled -> c.canceled = 1
						}
					} else {
						c.running = (numStarted - numEnded).coerceAtLeast(0)
						c.succeeded = (numEnded - numFailed - numCanceled).coerceAtLeast(0)
						c.failed = numFailed
						c.canceled = numCanceled
						var waiting = (total - numStarted).coerceAtLeast(0)
						if (status == RunStatus.Canceled) {
							c.canceled += waiting
							waiting = 0
						}
						c.waiting = waiting
					}
					return c
				}

				private fun updateStatus() {

					statusElem.icon = status.toIcon()
					applyStatusClass(elem, status)

					// drive the elapsed/ETA timer while running, stop it otherwise
					if (status == RunStatus.Running) {
						markStarted(Date.now())
						registerTicker(ticker)
					} else {
						unregisterTicker(ticker)
						// capture the moment the job finished so we can show its total runtime
						if (status != RunStatus.Waiting && startMs != null && endMs == null) {
							endMs = Date.now()
						}
						updateTiming()
					}

					this@JobEntry.refreshDisplay()
					this@JobEntry.updateBlockTiming()
					this@RunEntry.updateProgress()
				}

				private fun updateTiming() {

					val start = startMs
					if (start == null) {
						// we never observed this job start, so we can't time it
						timingElem.visible = false
						timingElem.content = ""
						return
					}

					// once we know the end (last element ended / job finished), freeze the
					// total span: from the first element starting to the last element ending
					val end = endMs
					if (end != null) {
						timingElem.addCssClass("ended")
						timingElem.content = formatDurationMs(end - start)
						timingElem.visible = true
						return
					}

					when (status) {

						RunStatus.Running -> {
							timingElem.removeCssClass("ended")
							timingElem.content = formatDurationMs(Date.now() - start)
							timingElem.visible = true
						}

						RunStatus.Waiting -> {
							timingElem.visible = false
							timingElem.content = ""
						}

						// terminal but we never captured an end time: fall back to now
						else -> {
							timingElem.addCssClass("ended")
							timingElem.content = formatDurationMs(Date.now() - start)
							timingElem.visible = true
						}
					}
				}

				private fun updateCount() {

					// only for array jobs
					val total = arraySize
					if (total == null || total <= 0) {
						countElem.visible = false
						return
					}

					val numRunning = numStarted - numEnded
					var numWaiting = total - numStarted
					val numSucceeded = numEnded - numFailed - numCanceled
					var numCanceled = numCanceled

					// HACKHACK: if the job was canceled, then all the waiting jobs are canceled too
					if (status == RunStatus.Canceled) {
						numCanceled += numWaiting
						numWaiting = 0
					}

					val numDone = numSucceeded + numFailed + numCanceled

					// once the job has ended, drop the live progress bar and just show a text tally
					val ended = status != RunStatus.Running && status != RunStatus.Waiting

					countElem.visible = true
					countElem.run {
						removeAll()

						if (ended) {

							// once the job ends, show a tally using the same status symbols as the filters
							addStatusBreakdown(numSucceeded, numFailed, numCanceled, total)

						} else {

							// inline segmented progress bar while the job is still active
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
								seg(numCanceled, "status-canceled", "Canceled")
							}

							val countTitle = buildList {
								if (numSucceeded > 0) add("$numSucceeded succeeded")
								if (numRunning > 0) add("$numRunning running")
								if (numWaiting > 0) add("$numWaiting waiting")
								if (numFailed > 0) add("$numFailed failed")
								if (numCanceled > 0) add("$numCanceled canceled")
							}.joinToString(", ")
							span("$numDone/$total", classes = setOf("array-progress-count")) {
								title = countTitle
							}
						}
					}

					// keep the elapsed/ETA and aggregate bar in sync with new counts
					updateTiming()
					this@JobEntry.refreshDisplay()
					this@RunEntry.updateProgress()
				}

				init {
					updateStatus()
				}

			} // ClusterJobEntry

		} // JobEntry

	} // RunEntry

	private val runEntries = HashMap<Int,RunEntry>()
	private val runFilterElem = Div(classes = setOf("job-stats", "jobs-run-filters"))
	private val runBodyElem = Div(classes = setOf("jobs-panel-scroll", "runs"))
	private val runFooterElem = Div(classes = setOf("jobs-run-panel-footer"))
	private val runPanelElem = Div(classes = setOf("jobs-run-tab")).apply {
		add(runFilterElem)
		add(runBodyElem)
		add(runFooterElem)
	}
	private val jobsTabElem = Div(classes = setOf("jobs-tab"))
	private val runsElem = Div(classes = setOf("jobs-panel-scroll", "runs"))
	private val panelContentElem = Div(classes = setOf("jobs-panel-content"))
	private var activeTabIndex = 0
	private lateinit var jobsTabHeader: Div
	private lateinit var runTabHeader: Div
	private val periodElems = HashMap<TimePeriod,Disclosure>()
	private lateinit var emptyIcon: IconStyled
	private lateinit var emptyTextElem: Span
	private lateinit var filterLabelElem: Span
	private val emptyMessage = Div(classes = setOf("empty", "jobs-empty-state")) {
		emptyIcon = iconStyled("fas fa-inbox")
		emptyTextElem = span("No jobs to display")
	}
	private val statsElem = Div(classes = setOf("job-stats"))

	/** whether the panel is currently expanded */
	private var panelOpen = true
	/** whether the filter badges should be visible in the header */
	private var statsHasBadges = false
	/** older runs exist but haven't been fetched yet (and no recent runs are loaded) */
	private var olderRunsPending = false
	/** an older-runs fetch is in progress */
	private var olderRunsLoading = false

	/** active status filters; empty = show all, the default, so finished and failed runs stay listed. null jobFilter = no block focus */
	private val statusFilters = mutableSetOf<RunStatus>()
	/** Selected block jobIds; null/empty means show every block. HashSet for O(1) membership. */
	private var jobFilter: Set<String>? = null
	/** the filter options offered by the header badges */
	private val filterStatuses = listOf<RunStatus?>(null, RunStatus.Waiting, RunStatus.Running, RunStatus.Succeeded, RunStatus.Failed, RunStatus.Canceled)
	private val filterPills = LinkedHashMap<RunStatus?, Span>()
	private val filterPillCounts = LinkedHashMap<RunStatus?, Span>()
	// v2: the old default (Running only) was saved per project, so a new key resets every saved filter once
	private val filterStorageKey = "jobsMonitor.statusFilter.v2:${project.owner.id}/${project.projectId}"
	private val panelOpenStorageKey = "jobsMonitor.panelOpen:${project.owner.id}/${project.projectId}"

	private lateinit var headerElem: Div

	var onRunTabActivated: (() -> Unit)? = null

	/** Fired after [filterByJobs] changes the block-selection filter (Jobs list and Run panel). */
	var onJobFilterChanged: (() -> Unit)? = null

	private val panelDisclosure = Disclosure(
		label = {
			headerElem = div(classes = setOf("jobs-panel-header")) {
				div(classes = setOf("jobs-panel-tab-bar")) {
					jobsTabHeader = div(classes = setOf("jobs-panel-title", "jobs-panel-tab", "active")) {
						span("Jobs", classes = setOf("title-text"))
					}
					runTabHeader = div(classes = setOf("jobs-panel-title", "jobs-panel-tab")) {
						span("Run", classes = setOf("title-text"))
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

	/** Full-height strip shown when the panel is collapsed; click to expand. */
	private val collapsedTab = Div(classes = setOf("jobs-collapsed-tab")).apply {
		title = "Show jobs panel"
		// Visibility is driven by the root `.collapsed` class so width/opacity can animate.
		onClick { setPanelOpen(true) }
		iconStyled("fas fa-chevron-left", classes = setOf("jobs-collapsed-icon"))
	}

	init {
		elem.addCssClass("jobs-panel-v2")

		jobsTabElem.add(statsElem)
		jobsTabElem.add(runsElem)
		panelContentElem.add(jobsTabElem)
		panelContentElem.add(runPanelElem)
		runPanelElem.visible = false

		jobsTabHeader.onClick { e ->
			e.stopPropagation()
			selectTab(0)
		}
		runTabHeader.onClick { e ->
			e.stopPropagation()
			selectTab(1)
		}

		if (!runTabEnabled) {
			runTabHeader.visible = false
		}

		loadPersistedFilter()
		loadPersistedPanelOpen()
		buildFilterBadges()

		// Drive the panel collapse ourselves with a CSS class on the root element.
		// We don't use the Disclosure's own visible-toggle because the panel's
		// `disclosure-disclosed` has a `display: flex` rule that overrides KVision's
		// hide, so toggling `visible` had no visual effect. Stop the click from
		// bubbling so the Disclosure's label handler doesn't fight our class.
		headerElem.onClick { e ->
			e.stopPropagation()
			setPanelOpen(!panelOpen)
		}

		elem.add(collapsedTab)
		elem.add(panelDisclosure)
	}

	fun isRunTabActive(): Boolean = activeTabIndex == 1

	fun runPanelContainer(): Container = runPanelElem

	fun runFilterContainer(): Container = runFilterElem

	fun runBodyContainer(): Container = runBodyElem

	fun runFooterContainer(): Container = runFooterElem

	private fun selectTab(index: Int) {
		if (index == 1 && !runTabEnabled) {
			return
		}

		// Already on this tab: keep existing content. Rebuilds are driven by
		// ProjectView when the runnable set actually changes.
		if (activeTabIndex == index) {
			return
		}

		activeTabIndex = index
		if (index == 0) {
			jobsTabElem.visible = true
			runPanelElem.visible = false
			jobsTabHeader.addCssClass("active")
			runTabHeader.removeCssClass("active")
		} else {
			jobsTabElem.visible = false
			runPanelElem.visible = true
			jobsTabHeader.removeCssClass("active")
			runTabHeader.addCssClass("active")
			onRunTabActivated?.invoke()
		}
		syncStatsVisibility()
	}

	fun showRunTab() {
		if (!runTabEnabled) {
			return
		}

		activeTabIndex = 1
		jobsTabElem.visible = false
		runPanelElem.visible = true
		jobsTabHeader.removeCssClass("active")
		runTabHeader.addCssClass("active")
		syncStatsVisibility()
		setPanelOpen(true)
		onRunTabActivated?.invoke()
	}

	fun showJobsTab(openPanel: Boolean = false) {
		activeTabIndex = 0
		jobsTabElem.visible = true
		runPanelElem.visible = false
		jobsTabHeader.addCssClass("active")
		runTabHeader.removeCssClass("active")
		syncStatsVisibility()
		if (openPanel) {
			setPanelOpen(true)
		}
	}

	fun closeRunPanel() {
		runFilterElem.removeAll()
		runBodyElem.removeAll()
		runFooterElem.removeAll()
		showJobsTab()
	}

	fun setRunTabEnabled(enabled: Boolean) {
		if (runTabEnabled == enabled) {
			return
		}
		runTabEnabled = enabled
		runTabHeader.visible = enabled
		if (!enabled && isRunTabActive()) {
			showJobsTab()
		}
	}

	/** Build the clickable status badges in the Jobs tab that double as filters. */
	private fun buildFilterBadges() {

		statsElem.removeAll()
		filterPills.clear()
		filterPillCounts.clear()

		filterLabelElem = statsElem.span(classes = setOf("jobs-filter-label")) {
			title = "Filters"
			iconStyled("fas fa-filter")
		}
		updateFilterLabel()

		// Compact icon + count chips: with this many filters, full text labels
		// are too wide for the header, so the status icon (matching the job tree
		// rows) carries the meaning and the text label lives in the tooltip.
		fun badge(status: RunStatus?, label: String, statusClass: String?, icon: String) {
			val classes = mutableSetOf("jobs-stat-badge", "jobs-stat-filter")
			if (statusClass != null) {
				classes.add(statusClass)
			}
			val btn = statsElem.span(classes = classes) {
				title = "Show $label jobs"
				onClick { e ->
					// don't let the click bubble up to the header and toggle the panel
					e.stopPropagation()
					toggleStatusFilter(status)
				}
				iconStyled(icon, classes = setOf("badge-icon"))
				val countElem = span("0", classes = setOf("count"))
				filterPillCounts[status] = countElem
			}
			filterPills[status] = btn
		}

		badge(null, "all", null, "fas fa-list")
		badge(RunStatus.Waiting, "waiting", "status-waiting", IconWaiting)
		badge(RunStatus.Running, "running", "status-running", IconRunning)
		badge(RunStatus.Succeeded, "completed", "status-succeeded", "fas fa-check-circle")
		badge(RunStatus.Failed, "failed", "status-failed", "fas fa-times-circle")
		badge(RunStatus.Canceled, "canceled", "status-canceled", "fas fa-minus-circle")

		updateFilterPills()
		updateFilterCounts()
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

	private fun hasLoadedJobs(): Boolean =
		runEntries.values.any { it.jobEntries.isNotEmpty() }

	private fun filtersDisabled(): Boolean =
		!hasLoadedJobs() && (olderRunsPending || olderRunsLoading)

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
				btn.title = if (olderRunsLoading) {
					"Loading job history ..."
				} else {
					"Load older runs to filter jobs"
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
			if (!btn.hasCssClass("disabled")) {
				btn.title = filterPillTitle(status)
			}
		}
	}

	/** True when [jobId] should appear under the current block-selection filter. */
	fun matchesJobFilter(jobId: String): Boolean {
		val filter = jobFilter
		return filter == null || jobId in filter
	}

	/** Selected block job IDs, or null when the Jobs/Run lists show every block. */
	fun currentJobFilter(): Set<String>? = jobFilter

	/** Show a per-status count on each filter badge (total on "All"). */
	private fun updateFilterCounts() {
		var all = 0
		var waiting = 0
		var running = 0
		var succeeded = 0
		var failed = 0
		var canceled = 0
		for (run in runEntries.values) {
			for ((jid, job) in run.jobEntries) {
				if (!matchesJobFilter(jid)) continue
				all++
				when (job.displayedStatus()) {
					RunStatus.Waiting -> waiting++
					RunStatus.Running -> running++
					RunStatus.Succeeded -> succeeded++
					RunStatus.Failed -> failed++
					RunStatus.Canceled -> canceled++
				}
			}
		}
		for ((status, countElem) in filterPillCounts) {
			countElem.content = when (status) {
				null -> all
				RunStatus.Waiting -> waiting
				RunStatus.Running -> running
				RunStatus.Succeeded -> succeeded
				RunStatus.Failed -> failed
				RunStatus.Canceled -> canceled
			}.toString()
		}
	}

	private fun updateFilterLabel() {
		if (!::filterLabelElem.isInitialized) {
			return
		}
		val filter = jobFilter
		filterLabelElem.title = when {
			filter == null -> "Filters"
			filter.size == 1 -> "Showing jobs for this block"
			else -> "Showing jobs for ${filter.size} selected blocks"
		}
		if (filter != null) {
			filterLabelElem.addCssClass("active")
		} else {
			filterLabelElem.removeCssClass("active")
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
			// localStorage may be unavailable (e.g. private mode); ignore
		}
	}

	private fun loadPersistedPanelOpen() {
		try {
			val raw = localStorage.getItem(panelOpenStorageKey) ?: return
			setPanelOpen(raw.toBoolean(), animate = false)
		} catch (t: Throwable) {
			// localStorage may be unavailable (e.g. private mode); ignore
		}
	}

	private fun persistPanelOpen() {
		try {
			localStorage.setItem(panelOpenStorageKey, panelOpen.toString())
		} catch (t: Throwable) {
			// localStorage may be unavailable (e.g. private mode); ignore
		}
	}

	private fun setJobsListPending(pending: Boolean) {
		if (pending) {
			runsElem.addCssClass("jobs-list-pending")
		} else {
			runsElem.removeCssClass("jobs-list-pending")
		}
	}

	/** Open the jobs panel so a transfer bar at the top of it is on screen. */
	fun reveal() {
		if (!panelOpen) {
			setPanelOpen(true)
		}
	}

	/** Expand or collapse the whole jobs panel. */
	private fun setPanelOpen(open: Boolean, animate: Boolean = true) {
		panelOpen = open
		if (open) {
			// Reveal content before sliding open so there is only the width motion.
			elem.removeCssClass("collapsed")
			syncJobsPanelRightCollapsed(elem, collapsed = false, animate = animate)
		} else if (animate) {
			// Slide closed while content clips; show the chevron strip only at the end.
			syncJobsPanelRightCollapsed(elem, collapsed = true, animate = true) {
				if (!panelOpen) {
					elem.addCssClass("collapsed")
				}
			}
		} else {
			elem.addCssClass("collapsed")
			syncJobsPanelRightCollapsed(elem, collapsed = true, animate = false)
		}
		syncStatsVisibility()
		persistPanelOpen()
	}

	private fun syncStatsVisibility() {
		statsElem.visible = statsHasBadges
	}

	private fun updateStats() {
		val hasJobs = hasLoadedJobs()
		statsHasBadges = hasJobs || olderRunsPending || olderRunsLoading
		syncStatsVisibility()

		// keep the filter badge counts and filter-driven visibility in sync
		updateFilterCounts()
		updateFilterAvailability()
		if (!filtersDisabled()) {
			applyFilters()
		}
	}

	fun init(msg: RealTimeS2C.ProjectStatus) {

		// clear current state
		runEntries.clear()
		runsElem.removeAll()
		periodElems.clear()
		olderRunsPending = false
		olderRunsLoading = false

		// stop any running timers from the previous state
		tickers.clear()
		tickerInterval?.let { window.clearInterval(it) }
		tickerInterval = null

		val now = Date()

		// show job history, if any
		if (msg.recentRuns.isNotEmpty() || msg.hasOlderRuns) {

			// add a button to show any older runs
			if (msg.hasOlderRuns) {
				val olderElem = TimePeriod.Older.elem.disclosedElem
				val loadOlderRunsButton = olderElem.button("Load older runs", classes = setOf("load-older-runs"))
				loadOlderRunsButton.onClick {
					AppScope.launch {

						olderRunsPending = false
						olderRunsLoading = true
						updateStats()

						// load the runs
						olderElem.remove(loadOlderRunsButton)
						val loading = olderElem.loading("Loading ...")
						val olderRuns = try {
							Services.projects.olderRuns(project.owner.id, project.projectId)
						} catch (t: Throwable) {
							olderElem.errorMessage(t)
							return@launch
						} finally {
							olderElem.remove(loading)
							olderRunsLoading = false
						}

						// display them
						if (olderRuns.isEmpty()) {
							Toast.info("No older runs to show")
						} else {
							addRuns(olderRuns, now)

							// open the most recent loaded run by default
							olderRuns.lastOrNull()?.let { lastRun ->
								runEntries[lastRun.runId]?.elem?.open = true
							}
						}

						updateStats()
					}
				}
			}

			olderRunsPending = msg.hasOlderRuns && msg.recentRuns.isEmpty()

			addRuns(msg.recentRuns, now)

			// collapse all time-period sections except the most recent populated one
			val mostRecentPeriod = periodElems.keys.minByOrNull { it.ordinal }
			for ((period, periodElem) in periodElems) {
				periodElem.open = period == mostRecentPeriod
			}

			// open the most recent run by default
			msg.recentRuns.lastOrNull()?.let { lastRun ->
				runEntries[lastRun.runId]?.elem?.open = true
			}

		} else {

			// no history, show a placeholder
			runsElem.add(emptyMessage)
		}

		updateStats()
	}

	private fun addRuns(runs: List<ProjectRunData>, now: Date) {
		setJobsListPending(true)
		try {
			val jobsById = getJobs().associateBy { it.jobId }
			for (run in runs) {

				// replace an existing run entry instead of stacking duplicates in the tree
				runEntries.remove(run.runId)?.let { oldEntry ->
					val periodElem = periodElems.entries
						.find { (_, elem) -> oldEntry.elem in elem.disclosedElem.getChildren() }
						?.value
					periodElem?.disclosedElem?.remove(oldEntry.elem)
				}

				val entry = RunEntry(run.runId, Date(run.timestamp))
				runEntries[run.runId] = entry
				entry.init(run, jobsById)

				// open the run if it's still runnung
				entry.elem.open = run.status in listOf(RunStatus.Waiting, RunStatus.Running)

				addRun(entry, now)
			}
			applyFilters()
		} finally {
			setJobsListPending(false)
		}
	}

	fun initRun(msg: RealTimeS2C.ProjectRunInit) {

		// clear the empty message if needed
		if (runEntries.isEmpty()) {
			runsElem.removeAll()
		}

		// replace an existing run entry instead of stacking duplicates in the tree
		runEntries.remove(msg.runId)?.let { oldEntry ->
			val periodElem = periodElems.entries
				.find { (_, elem) -> oldEntry.elem in elem.disclosedElem.getChildren() }
				?.value
			periodElem?.disclosedElem?.remove(oldEntry.elem)
		}

		val entry = RunEntry(msg.runId, Date(msg.timestamp))
		runEntries[msg.runId] = entry
		entry.init(msg)
		addRun(entry, Date())

		if (BlockArgsForm.collapseJobsTreeOnNextRun) {
			collapseJobsTreeExceptRun(msg.runId)
			BlockArgsForm.collapseJobsTreeOnNextRun = false
		} else {
			// a brand-new run is the most recent: expand its section and the run itself
			TimePeriod.from(Date(), entry.timestamp).elem.open = true
			entry.elem.open = true
		}

		updateStats()
	}

	/** Collapse every time-period section and run in the jobs tree. */
	fun collapseJobsTree() {
		for (periodElem in periodElems.values) {
			periodElem.open = false
		}
		for (entry in runEntries.values) {
			entry.elem.open = false
		}
	}

	/** Collapse the jobs tree to only the given run (and its time-period section). */
	fun collapseJobsTreeExceptRun(runId: Int) {
		val targetEntry = runEntries[runId]
			?: return

		val targetPeriod = periodElems.entries
			.find { (_, periodElem) -> targetEntry.elem in periodElem.disclosedElem.getChildren() }
			?.key

		for ((period, periodElem) in periodElems) {
			periodElem.open = period == targetPeriod
		}
		for ((id, entry) in runEntries) {
			entry.elem.open = id == runId
		}
	}

	private enum class TimePeriod(val display: String) {

		Future("The Future"),
		Today("Today"),
		Yesterday("Yesterday"),
		ThisWeek("This Week"),
		LastWeek("Last Week"),
		Older("Older");

		fun range(now: Date): IntRange =
			when (this) {
				Future -> unixInt(Moment(now).startOf("day").add(1, "day")) until Int.MAX_VALUE
				Today -> unixInt(Moment(now).startOf("day")) until unixInt(Moment(now).startOf("day").add(1, "day"))
				Yesterday -> unixInt(Moment(now).startOf("day").subtract(1, "days")) until unixInt(Moment(now).startOf("day"))
				ThisWeek -> unixInt(Moment(now).startOf("week")) until unixInt(Moment(now).startOf("week").add(1, "weeks"))
				LastWeek -> unixInt(Moment(now).startOf("week").subtract(1, "weeks")) until unixInt(Moment(now).startOf("week"))
				Older -> 0 until unixInt(Moment(now).startOf("week"))
			}

		companion object {

			private fun unixInt(thing: dynamic): Int =
				(thing.unix() as Number).toInt()

			fun from(now: Date, timestamp: Date): TimePeriod {
				val t = unixInt(Moment(timestamp))
				return values()
					.firstOrNull { t in it.range(now) }
					?: run {
						console.warn("timestamp somehow not in any range: ", timestamp, "now=", now)
						// this shouldn't be possible,
						// but just in case, return something semi-useful and don't crash
						Future
					}
			}
		}
	}

	private val TimePeriod.elem: Disclosure get() =
		periodElems.getOrPut(this) {
			runsElem.disclosure(label = { span(this@elem.display, classes = setOf("jobs-period-label")) })
			.apply {
				addCssClass("jobs-period")
				// collapsed by default; init() opens just the most recent section
				open = false
			}
		}

	private fun addRun(entry: RunEntry, now: Date) {

		// get the time period for the run entry
		val period = TimePeriod.from(now, entry.timestamp)

		// build the run label
		// see: https://www.w3schools.com/jsref/jsref_tolocalestring.asp
		val timeStr = entry.timestamp.toLocaleTimeString(options = jsObject {
			asDynamic().timeStyle = "short"
		})
		entry.runIdElem.content = "Run ${entry.runId}"
		entry.metaElem.content = when (period) {

			TimePeriod.Today,
			TimePeriod.Yesterday -> timeStr

			TimePeriod.ThisWeek -> entry.timestamp.toLocaleDateString(options = jsObject {
				weekday = "long"
			}) + ", " + timeStr

			else -> entry.timestamp.toLocaleDateString(options = jsObject {
				asDynamic().dateStyle = "medium"
			}) + ", " + timeStr
		}

		// add the run entry to the time period element
		period.elem.disclosedElem.add(entry.elem)
	}

	private fun removeRun(entry: RunEntry) {

		runEntries.remove(entry.runId)
			?: return

		// find the time period containing this run and remove it
		val period = periodElems.entries
			.find { (_, periodElem) -> entry.elem in periodElem.disclosedElem.getChildren() }
			?.key
			?: return
		val periodElem = period.elem
		periodElem.disclosedElem.remove(entry.elem)

		// if the time period is empty, remove that too
		if (periodElem.disclosedElem.getChildren().isEmpty()) {
			runsElem.remove(periodElem)
			periodElems.remove(period)
		}

		// if everything is empty, put the empty message back
		if (runsElem.getChildren().isEmpty()) {
			showEmptyMessage("fas fa-inbox", "No jobs to display")
		}
	}

	fun startRun(msg: RealTimeS2C.ProjectRunStart) {
		runEntries[msg.runId]?.start(msg)
	}

	fun startJob(msg: RealTimeS2C.JobStart) {
		runEntries[msg.runId]?.let { runEntry ->
			runEntry.jobEntries[msg.jobId]?.start(msg)
			runEntry.updateCancelable()
		}
		updateStats()
	}

	fun finishJob(msg: RealTimeS2C.JobFinish) {
		runEntries[msg.runId]?.let { runEntry ->
			runEntry.jobEntries[msg.jobId]?.finish(msg)
			runEntry.updateCancelable()
		}
		updateStats()
	}

	fun finishRun(msg: RealTimeS2C.ProjectRunFinish) {
		runEntries[msg.runId]?.finish(msg)
		updateStats()
	}

	fun submitClusterJob(msg: RealTimeS2C.ClusterJobSubmit) {
		runEntries[msg.runId]?.jobEntries?.get(msg.jobId)?.submitClusterJob(msg)
		updateStats()
	}

	fun startClusterJob(msg: RealTimeS2C.ClusterJobStart) {
		runEntries[msg.runId]?.jobEntries?.get(msg.jobId)?.startClusterJob(msg)
		updateStats()
	}

	fun startClusterJobArray(msg: RealTimeS2C.ClusterJobArrayStart) {
		runEntries[msg.runId]?.jobEntries?.get(msg.jobId)?.startClusterJobArray(msg)
		updateStats()
	}

	fun finishClusterJobArray(msg: RealTimeS2C.ClusterJobArrayEnd) {
		runEntries[msg.runId]?.jobEntries?.get(msg.jobId)?.finishClusterJobArray(msg)
		updateStats()
	}

	fun finishClusterJob(msg: RealTimeS2C.ClusterJobEnd) {
		runEntries[msg.runId]?.jobEntries?.get(msg.jobId)?.finishClusterJob(msg)
		updateStats()
	}

	fun jobDeleted(jobId: String) {

		val affectedRuns = runEntries.values.filter { it.jobDeleted(jobId) }

		// if the run is empty now, remove the run too
		for (run in affectedRuns) {
			if (run.jobEntries.isEmpty()) {
				removeRun(run)
			}
		}
		updateStats()
	}

	fun highlightJobRun(runId: Int, jobId: String) {
		val jobEntry = runEntries[runId]?.jobEntries?.get(jobId)
		if (jobEntry == null) {
			Toast.error("No logs to highlight, job run is too old")
			return
		}
		showJobsTab(openPanel = true)
		jobEntry.highlight()
	}

	/**
	 * Open the most recent cluster job logs for [jobId].
	 * Returns true when a viewer was opened or already shows this block's logs.
	 */
	fun openLatestLogsForBlock(jobId: String): Boolean {
		val clusterJob = findLatestClusterJob(jobId) ?: return false
		val blockLabel = runEntries.values.firstNotNullOfOrNull { run ->
			run.jobEntries[jobId]?.job?.numberedName
		}
		// already-open logs are brought to the focused pane rather than opened twice
		ClusterJobLogViewer.open(
			clusterJob.clusterJobId,
			clusterJob.name,
			chrome = ClusterJobLogChrome.ProjectOverlay,
			panelBottom = panelBottom,
			area = area,
			blockLabel = blockLabel,
			startedAtMs = clusterJob.launchedAtMs,
		)
		return true
	}

	private fun findJobIdForClusterJob(clusterJobId: String): String? {
		for (run in runEntries.values) {
			for ((jobId, jobEntry) in run.jobEntries) {
				if (clusterJobId in jobEntry.clusterJobEntries) {
					return jobId
				}
			}
		}
		return null
	}

	private fun findLatestClusterJob(jobId: String): RunEntry.JobEntry.ClusterJobEntry? {
		for (run in runEntries.values.sortedByDescending { it.runId }) {
			val jobEntry = run.jobEntries[jobId] ?: continue

			jobEntry.clusterJobEntries.values
				.firstOrNull { it.status == RunStatus.Running }
				?.let { return it }

			val lastElem = jobEntry.clusterJobsElem.getChildren().lastOrNull() ?: continue
			jobEntry.clusterJobEntries.values
				.firstOrNull { it.elem === lastElem }
				?.let { return it }
		}
		return null
	}

	fun updateJobName(jobId: String, job: JobData) {
		for (runEntry in runEntries.values) {
			runEntry.jobEntries[jobId]?.updateJob(job)
		}
	}

	/**
	 * The failure of [jobId]'s latest run, or null when that run did not fail (or is newer and still
	 * waiting or running), or the block has no loaded run.
	 */
	fun latestRunFailure(jobId: String): BlockRunFailure? {
		val run = runEntries.values
			.filter { jobId in it.jobEntries }
			.maxByOrNull { it.runId }
			?: return null
		val jobEntry = run.jobEntries[jobId] ?: return null
		if (jobEntry.status != RunStatus.Failed) {
			return null
		}
		fun RunEntry.JobEntry.ClusterJobEntry.ref() =
			BlockRunFailure.ClusterJobRef(clusterJobId, name, launchedAtMs, arraySize, numFailed, status)
		val all = jobEntry.clusterJobEntries.values.toList()
		return BlockRunFailure(
			runId = run.runId,
			blockLabel = jobEntry.job?.numberedName,
			launchError = jobEntry.launchErrorMessage,
			failedJobs = all
				.filter { it.status == RunStatus.Failed || it.numFailed > 0 }
				.map { it.ref() },
			lastJob = all.lastOrNull()?.ref(),
		)
	}

	/** Opens [clusterJobId]'s log the way the Jobs panel's Logs button does. */
	fun openClusterJobLog(clusterJobId: String, name: String, blockLabel: String?, startedAtMs: Long?) {
		ClusterJobLogViewer.open(
			clusterJobId,
			name,
			chrome = ClusterJobLogChrome.ProjectOverlay,
			panelBottom = panelBottom,
			area = area,
			blockLabel = blockLabel,
			startedAtMs = startedAtMs,
		)
	}

	/** Latest run status for [jobId] across all runs, or null if the block has no runs yet. */
	fun latestJobEntryStatus(jobId: String): RunStatus? {
		for (run in runEntries.values.sortedByDescending { it.runId }) {
			run.jobEntries[jobId]?.let { return it.status }
		}
		return null
	}

	/**
	 * Stop [jobId] in its active run, if any, along with the blocks waiting on it.
	 * Other blocks in the same run keep going.
	 */
	fun cancelActiveBlock(jobId: String): Boolean {
		for (run in runEntries.values.sortedByDescending { it.runId }) {
			val jobEntry = run.jobEntries[jobId] ?: continue
			if (jobEntry.status == RunStatus.Waiting || jobEntry.status == RunStatus.Running) {
				jobEntry.cancel()
				return true
			}
		}
		return false
	}

	/** True after a stop signal was sent for [jobId], or for a whole run that includes it. */
	fun isStoppingBlock(jobId: String): Boolean {
		for (run in runEntries.values.sortedByDescending { it.runId }) {
			val jobEntry = run.jobEntries[jobId] ?: continue
			if (jobEntry.stopping || run.elem.hasCssClass("stopping")) {
				return true
			}
		}
		return false
	}

	/**
	 * Status of [jobId] in its most recent run, or null if it is not in any loaded run.
	 * Prefer this over a cached [RealTimeS2C.ProjectStatus] snapshot — it stays current as jobs finish.
	 */
	fun latestStatusForJob(jobId: String): RunStatus? {
		var bestTime = Double.NEGATIVE_INFINITY
		var bestStatus: RunStatus? = null
		for (run in runEntries.values) {
			val job = run.jobEntries[jobId] ?: continue
			val time = run.timestamp.getTime()
			if (bestStatus == null || time >= bestTime) {
				bestTime = time
				bestStatus = job.displayedStatus()
			}
		}
		return bestStatus
	}

	/**
	 * Filter the Jobs panel to only show entries for the given jobId.
	 * Pass null to remove the filter and show all entries.
	 */
	fun filterByJob(jobId: String?) {
		filterByJobs(if (jobId == null) null else setOf(jobId))
	}

	/**
	 * Filter the Jobs panel to the given block job IDs.
	 *
	 * Null or empty shows every block. Project-page selection defers this call so the
	 * highlight can paint first. Label, counts, and row visibility update in one render.
	 */
	fun filterByJobs(jobIds: Collection<String>?) {
		if (jobIds.isNullOrEmpty()) {
			if (jobFilter == null) return
			jobFilter = null
		} else {
			val current = jobFilter
			if (current != null && current.size == jobIds.size && current.containsAll(jobIds)) {
				return
			}
			jobFilter = HashSet(jobIds)
		}
		elem.batch {
			updateFilterLabel()
			updateFilterCounts()
			applyFilters()
		}
		onJobFilterChanged?.invoke()
	}

	private fun setEmptyMessage(icon: String, text: String) {
		emptyIcon.icon = icon
		emptyTextElem.content = text
	}

	private fun hasVisibleJobs(): Boolean {
		for ((_, runEntry) in runEntries) {
			if (!runEntry.elem.visible) {
				continue
			}
			for ((_, jobEntry) in runEntry.jobEntries) {
				if (jobEntry.elem.visible) {
					return true
				}
			}
		}
		return false
	}

	private fun filtersActive(): Boolean =
		statusFilters.isNotEmpty() || jobFilter != null

	private fun statusFilterLabel(status: RunStatus): String =
		when (status) {
			RunStatus.Waiting -> "waiting"
			RunStatus.Running -> "running"
			RunStatus.Succeeded -> "completed"
			RunStatus.Failed -> "failed"
			RunStatus.Canceled -> "canceled"
		}

	private fun filteredEmptyMessage(): String {
		val statusPart = when {
			statusFilters.isEmpty() -> null
			statusFilters.size == 1 -> "No ${statusFilterLabel(statusFilters.first())} jobs"
			else -> "No jobs match the current filters"
		}
		val filter = jobFilter
		return when {
			filter != null && filter.size == 1 && statusPart != null -> "$statusPart for this block"
			filter != null && filter.size == 1 -> "No jobs for this block match the current filters"
			filter != null && statusPart != null -> "$statusPart for the selected blocks"
			filter != null -> "No jobs for the selected blocks match the current filters"
			statusPart != null -> statusPart
			else -> "No jobs match the current filters"
		}
	}

	private fun hideEmptyMessage() {
		emptyMessage.parent?.let { runsElem.remove(emptyMessage) }
	}

	private fun showEmptyMessage(icon: String, text: String) {
		setEmptyMessage(icon, text)
		if (emptyMessage.parent != runsElem) {
			runsElem.add(emptyMessage)
		}
		emptyMessage.visible = true
	}

	private fun updateEmptyMessage() {
		if (runsElem.hasCssClass("jobs-list-pending")) {
			return
		}

		if (!hasLoadedJobs()) {
			return
		}

		if (hasVisibleJobs()) {
			hideEmptyMessage()
			return
		}

		if (filtersActive()) {
			showEmptyMessage("fas fa-filter", filteredEmptyMessage())
		} else {
			showEmptyMessage("fas fa-inbox", "No jobs to display")
		}
	}

	/** Apply status and block-selection filters by toggling row visibility. */
	private fun applyFilters() {

		val jobIds = jobFilter
		val noFilters = statusFilters.isEmpty() && jobIds == null

		for ((_, runEntry) in runEntries) {

			var anyJobVisible = false
			for ((jid, jobEntry) in runEntry.jobEntries) {
				val matchesJob = jobIds == null || jid in jobIds
				val matchesStatus = statusFilters.isEmpty() || jobEntry.displayedStatus() in statusFilters
				val visible = matchesJob && matchesStatus
				if (jobEntry.elem.visible != visible) {
					jobEntry.elem.visible = visible
				}
				if (visible) {
					anyJobVisible = true
				}
			}

			// runs without any jobs only show when nothing is being filtered
			val runVisible = if (runEntry.jobEntries.isEmpty()) noFilters else anyJobVisible
			if (runEntry.elem.visible != runVisible) {
				runEntry.elem.visible = runVisible
			}
		}

		for ((_, periodElem) in periodElems) {
			val periodVisible = periodElem.disclosedElem.getChildren().any { (it as Widget).visible }
			if (periodElem.visible != periodVisible) {
				periodElem.visible = periodVisible
			}
		}

		updateEmptyMessage()
	}
}

fun RunStatus.toIcon() =
	when (this) {
		RunStatus.Waiting -> JobsMonitor.IconWaiting
		RunStatus.Running -> JobsMonitor.IconRunning
		RunStatus.Succeeded -> JobsMonitor.IconSucceeded
		RunStatus.Failed -> JobsMonitor.IconFailed
		RunStatus.Canceled -> JobsMonitor.IconCanceled
	}
