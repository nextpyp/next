package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.html.*
import io.kvision.panel.Side
import io.kvision.panel.dockPanel
import io.kvision.panel.stackPanel
import io.kvision.utils.px
import js.getHTMLElementOrThrow
import kotlinx.browser.document
import org.w3c.dom.events.Event
import org.w3c.dom.events.MouseEvent


/** Shared dock regions for views with a jobs panel on the right and a log dock at the bottom. */
class JobsDockLayout(
	/** Left side of the status bar (stats, metadata). */
	val bar: Div,
	/** Right-aligned controls in the status bar (block actions, websocket status, etc.). */
	val barRight: Div,
	val content: Div,
	val logArea: Div,
	val panelBottom: Div
)

/** Left-side chrome for a project block view once the jobs panel layout is installed. */
typealias ProjectJobsLayout = JobsDockLayout


/** Builds the jobs dock inside [viewRoot] and returns the main content regions. */
fun Container.installJobsDockLayout(
	panelBottom: Div,
	panelRight: Div? = null,
): JobsDockLayout {
	addCssClass("project-view")

	removeAll()

	val leftHost = if (panelRight != null) {
		val mainRow = div(classes = setOf("project-main-row"))
		add(mainRow)
		mainRow.div(classes = setOf("project-main-left"))
	} else {
		this
	}

	val bar = leftHost.div(classes = setOf("block-view-bar")).apply {
		onClick {
			ClusterJobLogViewer.closeCurrentAreaViewer()
			BlockArgsForm.closeCurrent()
		}
	}
	val barLeft = bar.div(classes = setOf("block-view-bar-left"))
	val barRight = bar.div(classes = setOf("block-view-bar-right"))

	val dock = leftHost.dockPanel(classes = setOf("panel-project"))
	val panelLeft = Div(classes = setOf("panel-project-left", "block-view-main")).also {
		dock.add(it, Side.CENTER)
	}

	val logAreaElem = panelLeft.div(classes = setOf("block-view-log-area", "project-log-area"))
	BlockArgsForm.area = logAreaElem
	val content = panelLeft.div(classes = setOf("block-view-content"))

	panelBottom.parent?.remove(panelBottom)
	panelLeft.add(panelBottom)

	if (panelRight != null) {
		val mainRow = leftHost.parent as? Div
			?: error("jobs dock layout missing main row")
		panelRight.parent?.remove(panelRight)
		mainRow.add(panelRight)
	}

	return JobsDockLayout(barLeft, barRight, content, logAreaElem, panelBottom)
}


/**
 * Shared Jobs panel + realtime connection for project block views.
 * The host is reused while navigating between blocks in the same project so the
 * panel stays visible and websocket state is preserved.
 */
class ProjectJobsPanelHost(
	val project: ProjectData
) {

	private val panelRight = Div(classes = setOf("panel-project-right"))
	private val panelBottom = Div(classes = setOf("panel-project-bottom"))
	private val stackPanel = panelRight.stackPanel(activateLast = false)
	private val jobsMonitorElem = Div(classes = setOf("jobs-monitor"))
	private lateinit var logArea: Div
	private var jobsById = HashMap<String, JobData>()

	private val jobsMonitor = JobsMonitor(
		panelBottom,
		project,
		elem = jobsMonitorElem,
		getJobs = { jobsById.values },
		area = null,
		runTabEnabled = false,
	)
	private var connector: WebsocketConnector? = null
	private val hiddenDiagramHost = Div(classes = setOf("project-block-context-diagram"))
	private var blockContext: ProjectBlockContext? = null
	private var blockActionsBuildJob: kotlinx.coroutines.Job? = null
	private var blockActionsToken = 0
	private var blockActionsElem: Div? = null
	private var blockActionsVisible = true
	private var currentBarRight: Div? = null
	private var currentContent: Div? = null
	private var blockStatusIcon: IconStyled? = null
	private var focusJobIdForStatus: String? = null
	private var latestProjectStatus: RealTimeS2C.ProjectStatus? = null

	init {
		stackPanel.add(jobsMonitorElem)
		panelRight.add(hiddenDiagramHost)
		makeJobsPanelResizable(panelRight)
		makeDockedLogsPanelResizable(panelBottom)
	}

	/** Mounts [panelRight] beside [leftColumn] in a persistent row that is not destroyed between block views. */
	fun attachPanelRight(leftColumn: Div, mainRow: Div) {
		leftColumn.parent?.remove(leftColumn)
		panelRight.parent?.remove(panelRight)

		mainRow.removeAll()
		mainRow.add(leftColumn)
		mainRow.add(panelRight)
	}

	/** Builds the dock layout inside [viewRoot] and returns the block-view regions. */
	fun installLayout(viewRoot: Container, focusJobId: String): ProjectJobsLayout {
		val layout = viewRoot.installJobsDockLayout(panelBottom)

		logArea = layout.logArea
		jobsMonitor.area = logArea
		jobsMonitor.filterByJob(focusJobId)
		currentBarRight = layout.barRight
		blockActionsElem = null
		blockActionsVisible = BlockArgsForm.currentHost == null
		currentContent = layout.content
		blockStatusIcon = null

		BlockArgsForm.onBlockActionsVisibilityChange = { visible ->
			setBlockActionsVisible(visible)
		}

		BlockArgsForm.onSaveAndRun = {
			BlockArgsForm.pendingSaveAndRun = false
			if (BlockArgsForm.collapseJobsTreeOnNextRun) {
				jobsMonitor.collapseJobsTree()
			}
			jobsMonitor.showJobsTab(openPanel = true)
		}

		return layout
	}

	private fun setBlockActionsVisible(visible: Boolean) {
		blockActionsVisible = visible
		blockActionsElem?.visible = visible
	}

	/** Populates block action buttons in the status bar. Call after [viewRoot] is in the DOM. */
	fun installBlockActions(viewport: Viewport, focusJobId: String) {
		val barRight = currentBarRight ?: return
		installBlockActions(viewport, barRight, focusJobId)
	}

	private fun installBlockActions(viewport: Viewport, barRight: Div, focusJobId: String) {
		blockActionsBuildJob?.cancel()
		focusJobIdForStatus = focusJobId
		val content = currentContent

		// Each rebuild gets a unique token; only the latest build may touch the bar.
		// This prevents an overlapping/stale async build (e.g. triggered by the
		// Runnable/Up-to-date buttons) from appending a second actions row.
		val token = ++blockActionsToken

		// Keep the existing actions row visible while reloading so the bar does not jump on every rebuild.
		val actions = blockActionsElem?.takeIf { it.parent == barRight } ?: run {
			blockActionsElem?.let { it.parent?.remove(it) }
			barRight.getChildren()
				.filter { it.hasCssClass("block-view-actions") }
				.forEach { barRight.remove(it) }

			barRight.div(classes = setOf("block-view-actions")).also { elem ->
				blockActionsElem = elem
				elem.visible = blockActionsVisible
			}
		}

		val context = blockContext ?: ProjectBlockContext(
			project,
			viewport,
			jobsMonitor,
			hiddenDiagramHost,
		).also { blockContext = it }

		blockActionsBuildJob = AppScope.launch {
			context.ensureLoaded(focusJobId) { node ->

				// a newer rebuild has superseded this one: don't touch the bar
				if (token != blockActionsToken) {
					return@ensureLoaded
				}

				latestProjectStatus?.let { context.applyProjectStatus(it) }
				actions.removeAll()
				if (node == null) {
					removeBlockStatusIcon()
					return@ensureLoaded
				}
				updateBlockStatusIcon(content, node)
				BlockActionsMenu.build(
					container = actions,
					project = project,
					node = node,
					onRename = { name ->
						BlockActionsMenu.defaultRename(node, name)
						applyJobRenamed(node.baseJob, viewport)
					},
					onRunnableStateChanged = {
						installBlockActions(viewport, barRight, focusJobId)
					},
					includeCopy = false,
				)
			}
		}
	}

	private fun updateBlockStatusIcon(content: Div?, node: Node) {
		val host = content ?: return
		val icon = blockStatusIcon
		if (icon != null && icon.parent == host) {
			BlockStatus.updateIcon(icon, node)
			return
		}
		removeBlockStatusIcon()
		blockStatusIcon = BlockStatus.renderIcon(host, node).apply {
			addCssClass("block-view-status-icon")
		}
	}

	private fun removeBlockStatusIcon() {
		val icon = blockStatusIcon ?: return
		icon.parent?.remove(icon)
		blockStatusIcon = null
	}

	private fun refreshFocusBlockStatus() {
		val jobId = focusJobIdForStatus ?: return
		val node = blockContext?.findNode(jobId) ?: return
		updateBlockStatusIcon(currentContent, node)
	}

	private fun applyJobRenamed(job: JobData, viewport: Viewport) {
		jobsById[job.jobId] = job
		jobsMonitor.updateJobName(job.jobId, job)
		viewport.updateFocusJobName(job.numberedName)
		blockContext?.onJobRenamed(job.jobId)
	}

	fun connect() {
		if (connector != null) {
			return
		}

		val connector = WebsocketConnector(RealTimeServices.project) { signaler, input, output ->

			output.sendMessage(RealTimeC2S.ListenToProject(project.owner.id, project.projectId))

			val msg = input.receiveMessage<RealTimeS2C.ProjectStatus>()
			latestProjectStatus = msg
			jobsMonitor.init(msg)
			blockContext?.applyProjectStatus(msg)
			refreshFocusBlockStatus()

			signaler.connected()

			for (realtimeMsg in input.messages()) {
				when (realtimeMsg) {
					is RealTimeS2C.ProjectRunInit -> {
						jobsMonitor.initRun(realtimeMsg)
						blockContext?.onRunInit(realtimeMsg.jobIds)
						refreshFocusBlockStatus()
					}
					is RealTimeS2C.ProjectRunStart -> jobsMonitor.startRun(realtimeMsg)
					is RealTimeS2C.JobStart -> {
						jobsMonitor.startJob(realtimeMsg)
						blockContext?.onJobStart(realtimeMsg.jobId)
						refreshFocusBlockStatus()
					}
					is RealTimeS2C.JobFinish -> {
						jobsMonitor.finishJob(realtimeMsg)
						blockContext?.onJobFinish(realtimeMsg)
						refreshFocusBlockStatus()
					}
					is RealTimeS2C.ProjectRunFinish -> jobsMonitor.finishRun(realtimeMsg)
					is RealTimeS2C.ClusterJobSubmit -> jobsMonitor.submitClusterJob(realtimeMsg)
					is RealTimeS2C.ClusterJobStart -> jobsMonitor.startClusterJob(realtimeMsg)
					is RealTimeS2C.ClusterJobArrayStart -> jobsMonitor.startClusterJobArray(realtimeMsg)
					is RealTimeS2C.ClusterJobArrayEnd -> jobsMonitor.finishClusterJobArray(realtimeMsg)
					is RealTimeS2C.ClusterJobEnd -> jobsMonitor.finishClusterJob(realtimeMsg)
					else -> Unit
				}
			}
		}
		this.connector = connector

		AppScope.launch {
			jobsById = HashMap(
				Services.projects.getJobs(project.owner.id, project.projectId)
					.map { JobData.deserialize(it) }
					.associateBy { it.jobId }
			)

			connector.connect()
		}
	}

	fun close() {
		BlockArgsForm.onBlockActionsVisibilityChange = null
		BlockArgsForm.onSaveAndRun = null
		blockActionsBuildJob?.cancel()
		blockActionsElem = null
		blockActionsVisible = true
		blockStatusIcon = null
		focusJobIdForStatus = null
		latestProjectStatus = null
		currentContent = null
		blockContext?.close()
		blockContext = null
		connector?.disconnect()
		connector = null
		jobsById.clear()
		jobsMonitor.area = null
	}
}


/** Adds a vertical drag handle to the left edge of the right (jobs) panel. */
fun makeJobsPanelResizable(panelRight: Div) {

	val minWidth = 240
	val maxWidth = 1000

	panelRight.addCssClass("jobs-resizable")

	Storage.projectJobsPanelWidth?.let { w ->
		panelRight.width = w.coerceIn(minWidth, maxWidth).px
	}

	if (panelRight.getChildren().any { it.hasCssClass("jobs-resize-handle") }) {
		return
	}

	val handle = Div(classes = setOf("jobs-resize-handle"))
	panelRight.add(handle)

	var dragging = false
	var startX = 0.0
	var startWidth = 0

	fun currentWidth(): Int =
		panelRight.getHTMLElementOrThrow().offsetWidth

	lateinit var onMove: (Event) -> Unit
	lateinit var onUp: (Event) -> Unit

	onMove = onMove@{ ev ->
		if (!dragging) {
			return@onMove
		}
		val me = ev as MouseEvent
		val dx = me.clientX - startX
		val w = (startWidth - dx).toInt().coerceIn(minWidth, maxWidth)
		panelRight.width = w.px
	}

	onUp = onUp@{ _ ->
		if (!dragging) {
			return@onUp
		}
		dragging = false
		document.removeEventListener("mousemove", onMove)
		document.removeEventListener("mouseup", onUp)
		document.body?.style?.removeProperty("user-select")
		Storage.projectJobsPanelWidth = currentWidth()
	}

	handle.onEvent {
		mousedown = { me ->
			me.preventDefault()
			dragging = true
			startX = me.clientX.toDouble()
			startWidth = currentWidth()
			document.addEventListener("mousemove", onMove)
			document.addEventListener("mouseup", onUp)
			document.body?.style?.setProperty("user-select", "none")
		}
	}
}


private const val dockedLogsPanelMinHeight = 120
private const val dockedLogsPanelDefaultHeight = 400

private fun dockedLogsPanelMaxHeight(panelBottom: Div): Int {
	val parentHeight = panelBottom.getHTMLElementOrThrow().parentElement?.clientHeight ?: 800
	return (parentHeight * 0.85).toInt().coerceAtLeast(dockedLogsPanelMinHeight)
}

/** Apply stored (or default) height when tucking logs into the bottom dock. */
fun ensureDockedLogsPanelHeight(panelBottom: Div) {
	val maxHeight = dockedLogsPanelMaxHeight(panelBottom)
	val height = (Storage.dockedLogsPanelHeight ?: dockedLogsPanelDefaultHeight)
		.coerceIn(dockedLogsPanelMinHeight, maxHeight)
	panelBottom.height = height.px
}

/** Adds a horizontal drag handle on the top edge of the bottom dock (pinned logs) panel. */
fun makeDockedLogsPanelResizable(panelBottom: Div) {

	panelBottom.addCssClass("logs-panel-resizable")

	if (panelBottom.getChildren().any { it.hasCssClass("logs-resize-handle") }) {
		return
	}

	val handle = Div(classes = setOf("logs-resize-handle"))
	panelBottom.add(handle)

	var dragging = false
	var startY = 0.0
	var startHeight = 0

	fun currentHeight(): Int =
		panelBottom.getHTMLElementOrThrow().offsetHeight

	lateinit var onMove: (Event) -> Unit
	lateinit var onUp: (Event) -> Unit

	onMove = onMove@{ ev ->
		if (!dragging) {
			return@onMove
		}
		val me = ev as MouseEvent
		val dy = startY - me.clientY.toDouble()
		val h = (startHeight + dy).toInt()
			.coerceIn(dockedLogsPanelMinHeight, dockedLogsPanelMaxHeight(panelBottom))
		panelBottom.height = h.px
	}

	onUp = onUp@{ _ ->
		if (!dragging) {
			return@onUp
		}
		dragging = false
		document.removeEventListener("mousemove", onMove)
		document.removeEventListener("mouseup", onUp)
		document.body?.style?.removeProperty("user-select")
		Storage.dockedLogsPanelHeight = currentHeight()
	}

	handle.onEvent {
		mousedown = { me ->
			me.preventDefault()
			dragging = true
			startY = me.clientY.toDouble()
			startHeight = currentHeight()
			document.addEventListener("mousemove", onMove)
			document.addEventListener("mouseup", onUp)
			document.body?.style?.setProperty("user-select", "none")
		}
	}
}
