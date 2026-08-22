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

	private val jobs = HashMap<String, String>()
	private val runEntries = HashMap<Int, RunEntry>()
	private val periodSections = HashMap<JobsTimePeriod, ProjectPeriodSection>()
	private var newestRunTimestamp = 0L
	private var attached = false

	var runningJobCount: Int = 0
		private set
	var waitingJobCount: Int = 0
		private set
	var onCountsChanged: (() -> Unit)? = null

	fun applySnapshot(snapshot: RunningProjectSnapshot) {
		for (name in snapshot.jobNames) {
			jobs[name.jobId] = name.name
		}
		init(snapshot.recentRuns)
	}

	fun applyJobNames(names: List<RunningJobName>) {
		for (name in names) {
			jobs[name.jobId] = name.name
			for (entry in runEntries.values) {
				entry.jobEntries[name.jobId]?.updateName(name.name)
			}
		}
	}

	fun applyJobName(jobId: String, name: String?) {
		if (name == null) {
			return
		}
		applyJobNames(listOf(RunningJobName(jobId, name)))
	}

	fun close() {
		detach()
		periodSections.clear()
		runEntries.clear()
	}

	fun setAttached(visible: Boolean) {
		if (visible == attached) {
			return
		}
		if (visible) {
			attach()
		} else {
			detach()
		}
	}

	private fun jobName(jobId: String) =
		jobs[jobId] ?: "???"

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

	private fun attach() {
		attached = true
		for (section in periodSections.values) {
			periods.ensurePeriod(section.period)
			periods.disclosedElem(section.period).add(section.projectDisclosure)
		}
		periods.syncOpenPeriods()
	}

	private fun detach() {
		attached = false
		for (section in periodSections.values) {
			periods.disclosedElem(section.period).remove(section.projectDisclosure)
			periods.removeIfEmpty(section.period)
		}
	}

	private fun sectionFor(timestamp: Long): ProjectPeriodSection {
		val period = periods.periodFor(timestamp)
		return periodSections.getOrPut(period) {
			if (attached) {
				periods.ensurePeriod(period)
			}
			ProjectPeriodSection(period).also { section ->
				if (attached) {
					periods.disclosedElem(period).add(section.projectDisclosure)
				}
			}
		}
	}

	private fun getOrCreateRunEntry(runId: Int, timestamp: Long): RunEntry {
		runEntries[runId]?.let { return it }

		val section = sectionFor(timestamp)
		val entry = RunEntry(runId, timestamp, section)
		runEntries[runId] = entry
		if (attached) {
			section.runsElem.add(entry.elem)
			section.updateEmptyState()
			section.projectDisclosure.open = true
			if (timestamp >= newestRunTimestamp) {
				newestRunTimestamp = timestamp
				periods.syncOpenPeriods()
			}
		} else {
			section.runsElem.add(entry.elem)
			section.updateEmptyState()
			if (timestamp >= newestRunTimestamp) {
				newestRunTimestamp = timestamp
			}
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

	private fun init(recentRuns: List<ProjectRunData>) {

		clearAll()
		newestRunTimestamp = 0L

		for (run in recentRuns) {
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

	fun runInit(runId: Int, timestamp: Long, jobIds: List<String>) {

		removeRun(runId)

		val entry = getOrCreateRunEntry(runId, timestamp)
		entry.setStatus(RunStatus.Waiting)
		entry.jobsElem.removeAll()
		entry.jobEntries.clear()
		for (jobId in jobIds) {
			entry.addJob(jobId, RunStatus.Waiting)
		}
		entry.elem.open = true
		if (attached) {
			periods.syncOpenPeriods()
		}
		updateCounts()
		updateEmptyState()
	}

	fun runStart(runId: Int) {
		runEntries[runId]?.setStatus(RunStatus.Running)
		updateCounts()
	}

	fun jobStart(runId: Int, jobId: String) {
		val entry = runEntries[runId]
			?: getOrCreateRunEntry(runId, Date.now().toLong())
		entry.jobEntries[jobId]?.setStatus(RunStatus.Running)
			?: entry.addJob(jobId, RunStatus.Running)
		entry.elem.open = true
		entry.section.projectDisclosure.open = true
		updateCounts()
		updateEmptyState()
	}

	fun jobFinish(runId: Int, jobId: String, status: RunStatus) {
		val entry = runEntries[runId] ?: return
		if (status in activeJobStatuses) {
			entry.jobEntries[jobId]?.setStatus(status)
				?: entry.addJob(jobId, status)
		} else {
			entry.jobEntries.remove(jobId)?.let { entry.jobsElem.remove(it.elem) }
		}
		updateCounts()
		updateEmptyState()
	}

	fun runFinish(runId: Int, status: RunStatus) {
		val entry = runEntries[runId] ?: return
		entry.setStatus(status)
		if (status !in activeRunStatuses) {
			removeRun(runId)
		}
		updateCounts()
		updateEmptyState()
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
