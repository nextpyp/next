package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.RunStatus
import edu.duke.bartesaghi.micromon.services.Services
import edu.duke.bartesaghi.micromon.services.SessionGainCheckStatus
import io.kvision.html.*
import io.kvision.panel.TabPanel
import io.kvision.toast.Toast
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.js.Date


/**
 * The session "Gain check" tab: runs a lightweight cluster job that previews the gain reference
 * correction on one random movie (or tilt-series), before the session is started, and shows the
 * same orientation/correction panels as the raw data import blocks.
 *
 * The job uses the current, possibly unsaved, form values. "Apply" writes the chosen orientation
 * back into the Gain reference parameters; the user saves the session as usual.
 */
class SessionGainCheck(
	private val pypArgs: Args,
	private val enabled: Boolean,
) {

	companion object {
		const val TAB_NAME = "Gain check"
		private const val POLL_MS = 3000L
	}

	private val runButton = Button("Run gain check", icon = "fas fa-play", classes = setOf("session-gain-check-run"))
	private val statusElem = Div(classes = setOf("session-gain-check-status"))
	private val hintElem = Div(classes = setOf("session-gain-check-hint"))
	private val content = Div(classes = setOf("session-gain-check-content"))

	/** The latest gain check job's log, streamed in place (live while it runs). */
	private val logsBody = Div(classes = setOf("session-gain-check-logs", "log-tab-body"))
	private var logStreamer: LogStreamer? = null
	private var logStreamerJobId: String? = null

	/** The latest gain check job's launch info: submission result, waiting reason, command, script. */
	// `cluster-job-logs` brings in the logs viewer's Launch tab styles (headings, commands, nested log views)
	private val launchBody = Div(classes = setOf("session-gain-check-launch", "cluster-job-logs"))
	private var launchPanel: ClusterJobLaunchPanel? = null
	private var launchPanelJobId: String? = null
	private var launchRequestId = 0

	private val tabs = TabPanel(classes = setOf("tabs", "tabs-nested", "session-gain-check-tabs")).apply {
		addTab("Preview", content, "far fa-image")
		// same tabs, in the same order and with the same icons, as the cluster job logs viewer
		addTab("Launch", launchBody, "fas fa-rocket")
		addTab("Logs", logsBody, "far fa-file-alt")
		// Launch and Logs go together at the right end of the strip
		getTabs()[1].addCssClass(TAB_ALIGN_RIGHT_CLASS)
	}

	private fun showPreviewTab() {
		tabs.activeIndex = 0
	}

	private fun showLogsTab() {
		tabs.activeIndex = 2
	}

	/** Put this in the ArgsForm's `extraTabs`; it is shown right after the Gain reference tab. */
	val extraTab = ArgsForm.ExtraTab(
		TAB_NAME,
		ArgsForm.ExtraTab.Position.After,
		classes = setOf("session-gain-check"),
		afterGroupId = "gain",
	) {
		div(classes = setOf("session-gain-check-bar")) {
			add(runButton)
			add(statusElem)
		}
		add(hintElem)
		add(tabs)
	}

	private var argsForm: ArgsForm? = null
	private var sessionId: String? = null
	private var status: SessionGainCheckStatus? = null
	private var launching = false
	private var pollJob: Job? = null

	/** EER frame count and "EER frames to average" suggestions, shown for EER movies. */
	private var eerFramesHint: EerFramesHint? = null

	/** Call after the form is built and initialized. [sessionId] is null for a session not created yet. */
	fun attach(argsForm: ArgsForm, sessionId: String?) {
		this.argsForm = argsForm
		this.sessionId = sessionId

		runButton.onClick { launch() }

		val prev = argsForm.onValuesChange
		argsForm.onValuesChange = {
			prev?.invoke()
			updateHint()
		}

		render()
		if (sessionId != null) {
			refresh()
		}

		// The tab panel only renders the selected tab, so this one leaves the page whenever another tab
		// is picked, and polling stops then (see [startPolling]). Catch up each time it comes back: a
		// run that finished meanwhile shows its previews, and one still running is followed again.
		extraTab.elem.addAfterInsertHook {
			refresh()
		}
	}

	private fun currentValues(): ArgValues? =
		argsForm?.value?.toArgValues(pypArgs)

	private fun refresh() {
		val sessionId = sessionId ?: return
		AppScope.launch {
			try {
				setStatus(Services.sessions.gainCheckStatus(sessionId))
			} catch (t: Throwable) {
				statusElem.content = "Could not load the gain check status: ${t.message ?: "(unknown error)"}"
			}
		}
	}

	private fun launch() {
		val sessionId = sessionId ?: return
		val values = argsForm?.value ?: return
		launching = true
		render()
		AppScope.launch {
			try {
				Services.sessions.gainCheckLaunch(sessionId, values)
				setStatus(Services.sessions.gainCheckStatus(sessionId))
				// follow the new job's log while it runs
				showLogsTab()
			} catch (t: Throwable) {
				Toast.error(t.message ?: "(Unknown error)")
			} finally {
				launching = false
				render()
			}
		}
	}

	private fun setStatus(newStatus: SessionGainCheckStatus) {
		updateStatus(newStatus)
		if (newStatus.isActive) {
			startPolling()
		}
	}

	private fun updateStatus(newStatus: SessionGainCheckStatus) {
		val old = status
		if (newStatus == old) {
			return
		}
		status = newStatus
		render()

		// a run that just succeeded: show its previews (a failure stays on the log, which says why)
		if (old?.isActive == true && newStatus.runStatus == RunStatus.Succeeded) {
			showPreviewTab()
		}
	}

	/** Point the Logs tab at the latest gain check job, replacing the stream of an earlier run. */
	private fun updateLogs() {
		val clusterJobId = status?.clusterJobId
		if (clusterJobId == logStreamerJobId) {
			return
		}
		logStreamer?.close()
		logStreamer = null
		logStreamerJobId = clusterJobId
		logsBody.removeAll()
		if (clusterJobId == null) {
			logsBody.div("No gain check has been run yet.", classes = setOf("session-gain-check-empty"))
		} else {
			// connects itself once it is on the page
			logStreamer = LogStreamer(clusterJobId).also { logsBody.add(it) }
		}
	}

	/** Reload the Launch tab for the latest job. Called whenever the status changes, so the waiting reason stays current. */
	private fun updateLaunch() {
		val clusterJobId = status?.clusterJobId
		if (clusterJobId != launchPanelJobId) {
			launchPanelJobId = clusterJobId
			launchBody.removeAll()
			launchPanel = if (clusterJobId == null) {
				launchBody.div("No gain check has been run yet.", classes = setOf("session-gain-check-empty"))
				null
			} else {
				ClusterJobLaunchPanel(clusterJobId).also { launchBody.add(it) }
			}
		}

		val panel = launchPanel ?: return
		val jobId = clusterJobId ?: return
		val id = ++launchRequestId
		AppScope.launch {
			val log = try {
				Services.clusterJobs.log(jobId)
			} catch (t: Throwable) {
				return@launch
			}
			// drop replies for an earlier status or job
			if (id == launchRequestId && panel === launchPanel) {
				panel.update(log)
			}
		}
	}

	private fun startPolling() {
		if (pollJob?.isActive == true) {
			return
		}
		val sessionId = sessionId ?: return
		pollJob = AppScope.launch {
			while (true) {
				delay(POLL_MS)

				// Stop while this tab is off the page: another tab is selected, or the settings were
				// rebuilt. Those look the same from here, so the insert hook in [attach] resumes polling
				// if the tab comes back. (The log streamer reconnects on its own when re-inserted.)
				if (extraTab.elem.getElement()?.isConnected != true) {
					logStreamer?.close()
					break
				}

				val newStatus = try {
					Services.sessions.gainCheckStatus(sessionId)
				} catch (t: Throwable) {
					continue
				}
				updateStatus(newStatus)
				if (!newStatus.isActive) {
					break
				}
			}
		}
	}

	private fun render() {
		val status = status
		val active = launching || status?.isActive == true

		runButton.disabled = !enabled || sessionId == null || active
		runButton.text = if (status?.runStatus != null) "Run again" else "Run gain check"

		statusElem.content = when {
			sessionId == null -> "Save the session first to check the gain reference."
			launching -> "Submitting..."
			status?.runStatus == null -> "Previews the gain correction on one random movie, without starting the session."
			status.runStatus == RunStatus.Waiting -> "Waiting for the cluster..."
			status.runStatus == RunStatus.Running -> "Running on one random movie..."
			status.runStatus == RunStatus.Failed -> "The gain check failed. See the Logs tab for details."
			status.runStatus == RunStatus.Canceled -> "The gain check was canceled."
			else -> "Checked ${status.finishedTimestamp?.let { Date(it).toLocaleString() } ?: ""}"
		}
		if (active) {
			statusElem.addCssClass("active")
		} else {
			statusElem.removeCssClass("active")
		}

		renderContent()
		updateLogs()
		updateLaunch()
		updateHint()
	}

	private fun renderContent() {
		content.removeAll()
		fun empty(msg: String) {
			content.div(msg, classes = setOf("session-gain-check-empty"))
		}

		val sessionId = sessionId
			?: return empty("Save the session first, then run the gain check to see previews here.")
		val status = status
			?.takeIf { it.runStatus != null }
			?: return empty("Run the gain check to see previews here.")
		when {
			status.isActive -> return empty("The previews will appear here when the gain check finishes. Follow its progress in the Logs tab.")
			status.runStatus == RunStatus.Failed -> return empty("The gain check failed, so there are no previews. See the Logs tab for details.")
			status.runStatus == RunStatus.Canceled -> return empty("The gain check was canceled.")
			!status.hasImages -> return empty("The gain check finished but wrote no previews. See the Logs tab for details.")
		}

		addEerFramesHint(status)

		val baseUrl = GainCheckPanels.sessionImageBaseUrl(sessionId)
		val query = "?v=${status.finishedTimestamp ?: 0}"

		// without a gain reference pyp applies no correction, so there's only the frame average to show
		if (!status.hadGainReference) {
			content.add(ImportDataGainCorrectedImage(baseUrl, title = "Frame Average", imageQuery = query))
			return
		}

		// start from the form's current orientation, so the user can verify what they already set
		val transform = currentValues()?.toGainTransform()
			?: GainTransform(status.gainFliph, status.gainFlipv, status.gainRotation)

		val onApply: (suspend (GainTransform) -> Boolean)? = if (enabled) {
			{ newTransform -> applyTransform(newTransform) }
		} else {
			null
		}

		content.add(GainCheckPanels(baseUrl, status.gainCheck, transform, onApply, imageQuery = query))
	}

	private fun currentEerFrames(): Int? =
		currentValues()?.let { values ->
			values.movieEerFrames
				?: (values.args.movieEerFrames?.default?.value as? Long)
		}?.toInt()

	/** For an EER movie, report its frame count and suggest factors for "EER frames to average". */
	private fun addEerFramesHint(status: SessionGainCheckStatus) {
		eerFramesHint = null
		val gainCheck = status.gainCheck ?: return
		val frames = gainCheck.frames?.takeIf { it > 1 } ?: return
		if (gainCheck.movie?.endsWith(".eer", ignoreCase = true) != true || pypArgs.movieEerFrames == null) {
			return
		}
		eerFramesHint = EerFramesHint(gainCheck.movie, frames, currentEerFrames(), enabled) { value ->
			applyEerFrames(value)
		}.also { content.add(it) }
	}

	private fun applyEerFrames(value: Int) {
		val form = argsForm ?: return
		val arg = pypArgs.movieEerFrames ?: return
		form.updateExternalArgValues { values ->
			values[arg] = value.toLong()
		}
		form.refreshControlValues()
		eerFramesHint?.setCurrent(value)
		Toast.success("Set EER frames to average to $value. Save the session to keep it.")
	}

	private fun applyTransform(transform: GainTransform): Boolean {
		val form = argsForm ?: return false
		if (currentValues()?.toGainTransform() == transform) {
			Toast.info("The session settings already have ${transform.describe()}.")
			return false
		}
		form.updateExternalArgValues { values ->
			values.gainFliph = transform.fliph
			values.gainFlipv = transform.flipv
			values.gainRotation = transform.rotation
		}
		form.refreshControlValues()
		Toast.success("Set ${transform.describe()}. Save the session to keep it.")
		return true
	}

	/** Warn when the settings that affect the previews changed since they were made. */
	private fun updateHint() {
		val status = status
		val values = currentValues()
		hintElem.content = when {
			status?.runStatus != RunStatus.Succeeded || values == null -> null
			values.hasGainReference != status.hadGainReference ->
				"The gain reference setting changed since this check was run. Run it again to update the previews."
			else -> null
		}
		hintElem.visible = hintElem.content != null
		// also runs on every form change: keep the highlighted EER value in step with the Frame alignment tab
		eerFramesHint?.setCurrent(currentEerFrames())
	}
}
