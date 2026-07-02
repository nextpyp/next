package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Disclosure
import edu.duke.bartesaghi.micromon.IconStyled
import edu.duke.bartesaghi.micromon.components.forms.enabled
import edu.duke.bartesaghi.micromon.onClick
import edu.duke.bartesaghi.micromon.views.*
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Widget
import io.kvision.html.Button
import io.kvision.html.Div
import io.kvision.html.Span
import io.kvision.html.div
import kotlin.js.Date


class RunningProject(
	val project: ProjectData,
	private val periods: RunningJobsPeriods,
) {

	private val jobs = HashMap<String, JobData>()
	private val runEntries = HashMap<Int, RunEntry>()
	private val periodSections = HashMap<JobsTimePeriod, ProjectPeriodSection>()
	private var connector: WebsocketConnector? = null
	private var newestRunTimestamp = 0L

	var runningJobCount: Int = 0
		private set
	var waitingJobCount: Int = 0
		private set
	var onCountsChanged: (() -> Unit)? = null

	init {

		val connector = WebsocketConnector(RealTimeServices.project) { signaler, input, output ->

			output.sendMessage(RealTimeC2S.ListenToProject(project.owner.id, project.projectId))

			init(input.receiveMessage<RealTimeS2C.ProjectStatus>())

			signaler.connected()

			for (msg in input.messages()) {
				when (msg) {
					is RealTimeS2C.ProjectRunInit -> runInit(msg)
					is RealTimeS2C.ProjectRunStart -> runStart(msg)
					is RealTimeS2C.JobStart -> jobStart(msg)
					is RealTimeS2C.JobFinish -> jobFinish(msg)
					is RealTimeS2C.ProjectRunFinish -> runFinish(msg)
					is RealTimeS2C.JobUpdate -> jobUpdate(msg)
					else -> Unit
				}
			}
		}
		this.connector = connector

		AppScope.launch {

			jobs.putAll(
				Services.projects.getJobs(project.owner.id, project.projectId)
					.map { JobData.deserialize(it) }
					.associateBy { it.jobId }
			)

			connector.connect()
		}
	}

	fun close() {
		connector?.disconnect()
		for (section in periodSections.values) {
			periods.disclosedElem(section.period).remove(section.projectDisclosure)
			periods.removeIfEmpty(section.period)
		}
		periodSections.clear()
		runEntries.clear()
	}

	private fun jobName(jobId: String) =
		jobs[jobId]?.numberedName ?: "???"

	private fun applyStatusClass(elem: Widget, status: RunStatus) {
		for (s in RunStatus.values()) {
			elem.removeCssClass("status-${s.name.lowercase()}")
		}
		elem.addCssClass("status-${status.name.lowercase()}")
	}

	private fun clearAll() {
		for (entry in runEntries.values.toList()) {
			removeRun(entry.runId)
		}
	}

	private fun sectionFor(timestamp: Long): ProjectPeriodSection {
		val period = periods.periodFor(timestamp)
		periods.ensurePeriod(period)
		return periodSections.getOrPut(period) {
			ProjectPeriodSection(period).also { section ->
				periods.disclosedElem(period).add(section.projectDisclosure)
			}
		}
	}

	private fun getOrCreateRunEntry(runId: Int, timestamp: Long): RunEntry {
		runEntries[runId]?.let { return it }

		val section = sectionFor(timestamp)
		val entry = RunEntry(runId, timestamp, section)
		runEntries[runId] = entry
		section.runsElem.add(entry.elem)
		section.updateEmptyState()
		section.projectDisclosure.open = true
		if (timestamp >= newestRunTimestamp) {
			newestRunTimestamp = timestamp
			periods.syncOpenPeriods()
		}
		return entry
	}

	private fun removeRun(runId: Int) {
		val entry = runEntries.remove(runId) ?: return
		entry.section.runsElem.remove(entry.elem)
		entry.section.updateEmptyState()
		if (entry.section.runsElem.getChildren().isEmpty()) {
			periods.disclosedElem(entry.section.period).remove(entry.section.projectDisclosure)
			periodSections.remove(entry.section.period)
			periods.removeIfEmpty(entry.section.period)
		}
	}

	private fun pruneInactiveRuns() {
		for (runId in runEntries.keys.toList()) {
			val entry = runEntries[runId] ?: continue
			if (entry.jobEntries.isEmpty() && entry.status !in activeRunStatuses) {
				removeRun(runId)
			}
		}
	}

	private fun updateCounts() {
		var running = 0
		var waiting = 0
		for (entry in runEntries.values) {
			for (job in entry.jobEntries.values) {
				when (job.status) {
					RunStatus.Running -> running++
					RunStatus.Waiting -> waiting++
					else -> Unit
				}
			}
		}
		runningJobCount = running
		waitingJobCount = waiting
		onCountsChanged?.invoke()
		for (section in periodSections.values) {
			section.updateStatusIcon()
		}
	}

	private fun updateEmptyState() {
		pruneInactiveRuns()
	}

	private fun openNewestPeriod() {
		periods.syncOpenPeriods()
		runEntries.values.maxByOrNull { it.timestamp }?.elem?.open = true
	}

	private fun init(msg: RealTimeS2C.ProjectStatus) {

		clearAll()
		newestRunTimestamp = 0L

		for (run in msg.recentRuns) {
			if (run.status !in activeRunStatuses) {
				continue
			}
			val entry = getOrCreateRunEntry(run.runId, run.timestamp)
			entry.load(run)
			entry.elem.open = true
		}

		openNewestPeriod()
		updateCounts()
		updateEmptyState()
	}

	private fun runInit(msg: RealTimeS2C.ProjectRunInit) {

		removeRun(msg.runId)

		val entry = getOrCreateRunEntry(msg.runId, msg.timestamp)
		entry.setStatus(RunStatus.Waiting)
		entry.jobsElem.removeAll()
		entry.jobEntries.clear()
		for (jobId in msg.jobIds) {
			entry.addJob(jobId, RunStatus.Waiting)
		}
		entry.elem.open = true
		periods.syncOpenPeriods()
		updateCounts()
		updateEmptyState()
	}

	private fun runStart(msg: RealTimeS2C.ProjectRunStart) {
		runEntries[msg.runId]?.setStatus(RunStatus.Running)
		updateCounts()
	}

	private fun jobStart(msg: RealTimeS2C.JobStart) {
		val entry = runEntries[msg.runId]
			?: getOrCreateRunEntry(msg.runId, Date.now().toLong())
		entry.jobEntries[msg.jobId]?.setStatus(RunStatus.Running)
			?: entry.addJob(msg.jobId, RunStatus.Running)
		entry.elem.open = true
		entry.section.projectDisclosure.open = true
		updateCounts()
		updateEmptyState()
	}

	private fun jobFinish(msg: RealTimeS2C.JobFinish) {
		val entry = runEntries[msg.runId] ?: return
		if (msg.status in activeJobStatuses) {
			entry.jobEntries[msg.jobId]?.setStatus(msg.status)
				?: entry.addJob(msg.jobId, msg.status)
		} else {
			entry.jobEntries.remove(msg.jobId)?.let { entry.jobsElem.remove(it.elem) }
		}
		updateCounts()
		updateEmptyState()
	}

	private fun runFinish(msg: RealTimeS2C.ProjectRunFinish) {
		val entry = runEntries[msg.runId] ?: return
		entry.setStatus(msg.status)
		if (msg.status !in activeRunStatuses) {
			removeRun(msg.runId)
		}
		updateCounts()
		updateEmptyState()
	}

	private fun jobUpdate(msg: RealTimeS2C.JobUpdate) {
		val job = msg.job()
		jobs[job.jobId] = job
		for (entry in runEntries.values) {
			entry.jobEntries[job.jobId]?.updateName(job.numberedName)
		}
	}

	private inner class ProjectPeriodSection(
		val period: JobsTimePeriod,
	) {

		val runsElem = Div(classes = setOf("running-project-runs"))
		val statusElem = IconStyled("", classes = setOf("status-icon"))
		val nameElem = Span(this@RunningProject.project.numberedName, classes = setOf("name"))
		val openButton = Button("Open", classes = setOf("jobs-action-btn")).apply {
			title = "Open project"
			onGoToProject(this@RunningProject.project)
			onClick { event -> event.stopPropagation() }
		}
		val emptyElem = Div(classes = setOf("running-project-empty"))

		val projectDisclosure = Disclosure(
			label = {
				add(statusElem)
				add(nameElem)
				add(openButton)
			},
			disclosed = {
				add(runsElem)
				add(emptyElem)
			},
			classes = setOf("running-project", "running-project-row", "jobs-tree-row")
		)

		init {
			emptyElem.content = "(nothing currently running)"
			emptyElem.visible = false
		}

		fun updateStatusIcon() {
			val status = when {
				runEntries.values.any { it.section === this && it.jobEntries.values.any { job -> job.status == RunStatus.Running } } ->
					RunStatus.Running
				runEntries.values.any { it.section === this && it.jobEntries.values.any { job -> job.status == RunStatus.Waiting } } ->
					RunStatus.Waiting
				runEntries.values.any { it.section === this && it.status == RunStatus.Running } ->
					RunStatus.Running
				runEntries.values.any { it.section === this && it.status == RunStatus.Waiting } ->
					RunStatus.Waiting
				else -> RunStatus.Canceled
			}
			statusElem.icon = status.toIcon()
			applyStatusClass(projectDisclosure, status)
		}

		fun updateEmptyState() {
			val hasRuns = runsElem.getChildren().isNotEmpty()
			emptyElem.visible = !hasRuns
			projectDisclosure.iconVisible = hasRuns || emptyElem.visible
		}
	}

	private inner class RunEntry(
		val runId: Int,
		val timestamp: Long,
		val section: ProjectPeriodSection,
	) {

		val jobEntries = HashMap<String, JobEntry>()
		val jobsElem = Div()

		var status: RunStatus = RunStatus.Waiting
			private set

		val statusElem = IconStyled("", classes = setOf("status-icon"))
		val runIdElem = Span("Run $runId", classes = setOf("run-id"))
		val metaElem = Span(formatRunMeta(timestamp), classes = setOf("meta"))

		val elem = Disclosure(
			label = {
				add(statusElem)
				div(classes = setOf("label")) {
					add(runIdElem)
					add(metaElem)
				}
			},
			disclosed = {
				add(jobsElem)
			},
			classes = setOf("run", "jobs-tree-row")
		)

		private fun formatRunMeta(timestamp: Long): String =
			JobsTimePeriod.formatStartMeta(section.period, Date(timestamp))

		fun setStatus(value: RunStatus) {
			status = value
			statusElem.icon = value.toIcon()
			applyStatusClass(elem, value)
		}

		fun load(data: ProjectRunData) {
			setStatus(data.status)
			jobsElem.removeAll()
			jobEntries.clear()
			for (jobData in data.jobs) {
				if (jobData.status in activeJobStatuses) {
					addJob(jobData.jobId, jobData.status)
				}
			}
			elem.iconVisible = jobEntries.isNotEmpty()
		}

		fun addJob(jobId: String, status: RunStatus) {
			val entry = JobEntry(jobId, status)
			jobEntries[jobId] = entry
			jobsElem.add(entry.elem)
			elem.iconVisible = true
		}
	}

	private inner class JobEntry(
		val jobId: String,
		status: RunStatus,
	) {

		var status: RunStatus = status
			private set

		val statusElem = IconStyled("", classes = setOf("status-icon"))
		val nameElem = Span(jobName(jobId), classes = setOf("name"))
		val blockButton = Button(
			"View",
			icon = "fas fa-cube",
			classes = setOf("jobs-action-btn"),
		).apply {
			title = "Open block page"
			onClick { event ->
				event.stopPropagation()
				openBlockPage()
			}
		}

		val elem = Div(classes = setOf("running-job", "jobs-tree-leaf", "jobs-tree-row")).apply {
			div(classes = setOf("label-row")) {
				add(statusElem)
				add(nameElem)
				add(blockButton)
			}
		}

		init {
			setStatus(status)
			updateBlockLink()
		}

		private fun openBlockPage() {
			if (jobs[jobId] == null) {
				return
			}
			BlockPaths.go(this@RunningProject.project, jobId, BlockPageTab.View)
		}

		private fun updateBlockLink() {
			blockButton.enabled = jobs[jobId] != null
		}

		fun setStatus(value: RunStatus) {
			status = value
			statusElem.icon = value.toIcon()
			applyStatusClass(elem, value)
		}

		fun updateName(name: String) {
			nameElem.content = name
			updateBlockLink()
		}
	}

	private companion object {
		val activeRunStatuses = setOf(RunStatus.Running, RunStatus.Waiting)
		val activeJobStatuses = setOf(RunStatus.Running, RunStatus.Waiting)
	}
}
