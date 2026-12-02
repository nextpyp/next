package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
import edu.duke.bartesaghi.micromon.components.forms.refreshInlineBlockFormActions
import edu.duke.bartesaghi.micromon.components.forms.syncInlineFinishedBaselineFromCurrentForm
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.nodes.SingleParticleClassSelectionNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleClass3dSelectionNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRawDataNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionDataNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyClassSelectionNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyClass3dSelectionNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyRawDataNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyRelionDataNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographySvaClassifyNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographySvaMraNodeConfig
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.BlockViewContents
import edu.duke.bartesaghi.micromon.views.ProjectView
import edu.duke.bartesaghi.micromon.views.SingleParticleClassSelectionView
import edu.duke.bartesaghi.micromon.views.SingleParticleClass3dSelectionView
import edu.duke.bartesaghi.micromon.views.TomographyClassSelectionView
import edu.duke.bartesaghi.micromon.views.TomographyClass3dSelectionView
import edu.duke.bartesaghi.micromon.views.TomographySvaClassifyView
import edu.duke.bartesaghi.micromon.views.TomographySvaMraView
import edu.duke.bartesaghi.micromon.views.TomographySvaRefineView
import edu.duke.bartesaghi.micromon.views.Viewport
import kotlinx.coroutines.Job
import io.kvision.core.Component
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.core.onEvent
import io.kvision.html.*
import io.kvision.panel.Side
import io.kvision.panel.dockPanel
import io.kvision.panel.stackPanel
import io.kvision.utils.px
import js.getHTMLElement
import js.getHTMLElementOrThrow
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.events.Event
import org.w3c.dom.events.MouseEvent
import kotlin.math.roundToInt


/** Shared dock regions for views with a jobs panel on the right and a log dock at the bottom. */
class JobsDockLayout(
	/** Left side of the status bar (stats, metadata). */
	val bar: Div,
	/** Right-aligned controls in the status bar (block actions, websocket status, etc.). */
	val barRight: Div,
	/** Primary data-view region (first tab of [blockPage] or [sessionPage]). */
	val content: Div,
	val logArea: Div,
	val panelBottom: Div,
	val blockPage: BlockPage? = null,
	val sessionPage: SessionPage? = null,
	/** Slot under the bar for the failed-run banner (block pages only). */
	val failedRunBanner: Div? = null,
)

/** Left-side chrome for a project block view once the jobs panel layout is installed. */
typealias ProjectJobsLayout = JobsDockLayout


/** Builds the jobs dock inside [viewRoot] and returns the main content regions. */
fun Container.installJobsDockLayout(
	panelBottom: Div,
	panelRight: Div? = null,
	attachPanelBottom: Boolean = true,
	blockPageTabsInBar: Boolean = false,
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

	val bar = leftHost.div(classes = setOf("block-view-bar"))
	val barLeft = bar.div(classes = setOf("block-view-bar-left"))
	val barRight = bar.div(classes = setOf("block-view-bar-right"))

	// its own row under the bar, so it never takes width from the tabs and actions (issue 100)
	val failedRunBanner = leftHost.div(classes = setOf("failed-run-banner")).apply {
		visible = false
	}

	val dock = leftHost.dockPanel(classes = setOf("panel-project"))
	val panelLeft = Div(classes = setOf("panel-project-left", "block-view-main")).also {
		dock.add(it, Side.CENTER)
	}

	val logAreaElem = panelLeft.div(classes = setOf("block-view-log-area", "project-log-area"))
	BlockArgsForm.area = logAreaElem

	val blockPage = BlockPage(
		panelLeft.div(classes = setOf("block-view-content")),
		barLeft = if (blockPageTabsInBar) barLeft else null,
		barRight = if (blockPageTabsInBar) barRight else null,
	)
	val content = blockPage.viewContent

	bar.onClick {
		ClusterJobLogViewer.closeCurrentAreaViewer()
		if (!blockPageTabsInBar) {
			BlockArgsForm.closeCurrent()
		}
	}

	if (attachPanelBottom) {
		panelBottom.parent?.remove(panelBottom)
		panelLeft.add(panelBottom)
	}

	if (panelRight != null) {
		val mainRow = leftHost.parent as? Div
			?: error("jobs dock layout missing main row")
		panelRight.parent?.remove(panelRight)
		mainRow.add(panelRight)
	}

	val barMeta = if (blockPageTabsInBar) {
		blockPage.metaHost ?: error("block page missing metadata host")
	} else {
		barLeft
	}

	return JobsDockLayout(
		barMeta,
		barRight,
		content,
		logAreaElem,
		panelBottom,
		blockPage = blockPage,
		failedRunBanner = failedRunBanner,
	)
}


/** Builds the session jobs dock with Parameters / View / Data I/O tabs in the status bar. */
fun Container.installSessionJobsDockLayout(
	panelBottom: Div,
	panelRight: Div,
	sessionPageInitialTab: SessionPageTab? = null,
): JobsDockLayout {
	addCssClass("project-view")

	removeAll()

	val mainRow = div(classes = setOf("project-main-row"))
	add(mainRow)
	val leftHost = mainRow.div(classes = setOf("project-main-left"))

	val bar = leftHost.div(classes = setOf("block-view-bar"))
	val barLeft = bar.div(classes = setOf("block-view-bar-left"))
	val barRight = bar.div(classes = setOf("block-view-bar-right"))

	val dock = leftHost.dockPanel(classes = setOf("panel-project"))
	val panelLeft = Div(classes = setOf("panel-project-left", "block-view-main")).also {
		dock.add(it, Side.CENTER)
	}

	val logAreaElem = panelLeft.div(classes = setOf("block-view-log-area", "project-log-area"))
	BlockArgsForm.area = logAreaElem

	val sessionPage = SessionPage(
		panelLeft.div(classes = setOf("block-view-content")),
		barLeft = barLeft,
		barRight = barRight,
		initialTab = sessionPageInitialTab,
	)
	val content = sessionPage.viewContent

	panelBottom.parent?.remove(panelBottom)
	panelLeft.add(panelBottom)

	panelRight.parent?.remove(panelRight)
	mainRow.add(panelRight)
	applyProjectJobsPanelWidth(panelRight)

	return JobsDockLayout(
		bar = sessionPage.metaHost,
		barRight = barRight,
		content = content,
		logArea = logAreaElem,
		panelBottom = panelBottom,
		sessionPage = sessionPage,
	)
}


/**
 * Shared Jobs panel + realtime connection for project block views.
 * The host is reused while navigating between blocks in the same project so the
 * panel stays visible and websocket state is preserved.
 */
class ProjectJobsPanelHost(
	val project: ProjectData,
	private val panelRight: Div,
) {

	private val panelBottom = Div(classes = setOf("panel-project-bottom"))
	private val stackPanel = panelRight.stackPanel(activateLast = false).apply {
		addCssClass("block-jobs-panel-mount")
	}
	private val jobsMonitorElem = Div(classes = setOf("jobs-monitor"))
	private lateinit var logArea: Div
	private var jobsById = HashMap<String, JobData>()

	private val jobsMonitor = JobsMonitor(
		panelBottom,
		project,
		elem = jobsMonitorElem,
		getJobs = { collectKnownJobs().values },
		runTabEnabled = false,
		linkBlockNames = true,
	).also {
		// no graph on screen here, so the only graph action is going to it
		it.blockNameGraphActions = { jobId ->
			listOf(RowActionsMenu.Item("Focus in graph", "fas fa-crosshairs") {
				ProjectView.goToGraphBlock(project, jobId)
			})
		}
	}
	// After the Jobs tab, so the bar sits at the bottom of the panel.
	private val transfersMonitor = TransfersMonitor(panelBottom) { transfer ->
		transfer.userId == project.owner.id && transfer.projectId == project.projectId
	}.also { jobsMonitorElem.add(it) }
	private val failedRunBanner = FailedRunBanner(jobsMonitor)
	private var connector: WebsocketConnector? = null
	private val hiddenDiagramHost = Div(classes = setOf("project-block-context-diagram"))
	private var blockContext: ProjectBlockContext? = null
	private var blockActionsBuildJob: kotlinx.coroutines.Job? = null
	private var blockActionsToken = 0
	private var blockActionsElem: Div? = null
	private var blockActionsVisible = true
	private var currentBarRight: Div? = null
	private var currentContent: Div? = null
	private var focusJobIdForStatus: String? = null
	private var blockPage: BlockPage? = null
	/** False while the project diagram view is showing; host may stay connected for the shared jobs panel. */
	private var blockPageActive = false
	private var currentLayout: ProjectJobsLayout? = null
	private var pendingOpenLogs = false
	private var viewport: Viewport? = null
	private var blockViewReloadJob: Job? = null
	private var blockViewReloadToken = 0

	init {
		stackPanel.add(jobsMonitorElem)
		panelRight.add(hiddenDiagramHost)
		makeDockedLogsPanelResizable(panelBottom)
		makeJobsPanelResizable(panelRight)
	}

	/** Shows the block-view jobs monitor inside the shared right panel. */
	fun showJobsPanel() {
		stackPanel.visible = true
		transfersMonitor.sync()
	}

	/** Hides the block-view jobs monitor while the project diagram view is active. */
	fun hideJobsPanel() {
		stackPanel.visible = false
	}

	/**
	 * Tear down block-page form state before showing the project diagram view.
	 * Keeps the host alive so the shared jobs panel width and websocket state are preserved.
	 */
	fun prepareForProjectView() {
		AppScope.launch {
			SingleParticleClassSelectionView.flushActive()
			SingleParticleClass3dSelectionView.flushActive()
			TomographyClassSelectionView.flushActive()
			TomographyClass3dSelectionView.flushActive()
			TomographySvaClassifyView.flushActive()
			TomographySvaRefineView.flushActive()
		}
		hideJobsPanel()
		blockPageActive = false
		focusJobIdForStatus = null
		failedRunBanner.detach()
		pendingOpenLogs = false
		blockPage?.close()
		blockPage = null
		currentLayout = null
		BlockArgsForm.currentNode = null
		BlockArgsForm.onBlockActionsVisibilityChange = null
		BlockArgsForm.onSaveAndRun = null
		BlockArgsForm.onStopRunningBlock = null
		BlockArgsForm.isRunStoppingForBlock = null
	}

	/** Mounts [leftColumn] beside the persistent [panelRight] in [mainRow]. */
	fun attachPanelRight(leftColumn: Div, mainRow: Div) {
		leftColumn.parent?.remove(leftColumn)

		if (panelRight.parent != mainRow) {
			panelRight.parent?.remove(panelRight)
			mainRow.add(panelRight)
		}

		if (mainRow.getChildren().firstOrNull() != leftColumn) {
			mainRow.add(0, leftColumn)
		}
	}

	/** Builds the dock layout inside [viewRoot] and returns the block-view regions. */
	fun installLayout(viewRoot: Container, focusJobId: String): ProjectJobsLayout {
		val layout = viewRoot.installJobsDockLayout(
			panelBottom,
			blockPageTabsInBar = true,
		)

		logArea = layout.logArea
		jobsMonitor.area = logArea
		transfersMonitor.area = logArea
		jobsMonitor.filterByJob(focusJobId)
		focusJobIdForStatus = focusJobId
		currentBarRight = layout.barRight
		blockActionsElem = null
		blockActionsVisible = BlockArgsForm.currentHost == null
		currentContent = layout.content
		blockPage = layout.blockPage!!.also { it.prepareForFocus(focusJobId) }
		blockPageActive = true
		currentLayout = layout
		layout.failedRunBanner?.let { failedRunBanner.attach(it, focusJobId) }
		prepareLogsDockForLayoutRebuild(panelBottom)

		BlockArgsForm.onBlockActionsVisibilityChange = { visible ->
			setBlockActionsVisible(visible)
		}

		BlockArgsForm.onSaveAndRun = {
			BlockArgsForm.handleSaveAndRun(project, jobsMonitor)
		}

		BlockArgsForm.onStopRunningBlock = { jobId ->
			jobsMonitor.cancelActiveBlock(jobId)
		}
		BlockArgsForm.isRunStoppingForBlock = { jobId ->
			jobsMonitor.isStoppingBlock(jobId)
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
		this.viewport = viewport
		blockActionsBuildJob?.cancel()
		focusJobIdForStatus = focusJobId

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
		context.onFocusBlockDataWiped = { node -> refreshFocusBlockView(node) }
		context.onCopyFiles = {
			jobsMonitor.reveal()
			transfersMonitor.showPending("Copying files…")
		}
		context.onTransfer = { transfer ->
			jobsMonitor.reveal()
			transfersMonitor.update(transfer)
		}
		context.onCopyFailed = { message ->
			jobsMonitor.reveal()
			transfersMonitor.showError("Copy", message)
		}

		blockActionsBuildJob = AppScope.launch {
			context.ensureLoaded(focusJobId) { node ->

				// a newer rebuild has superseded this one: don't touch the bar
				if (token != blockActionsToken) {
					return@ensureLoaded
				}

				// Use live JobsMonitor status — a cached ProjectStatus snapshot can still show
				// finished blocks as Waiting/Running while other jobs in the same run continue.
				context.syncStatusFromJobsMonitor(jobsMonitor)
				actions.removeAll()
				if (node == null) {
					blockPage?.onParametersNodeUnavailable()
					return@ensureLoaded
				}
				bindBlockPage(node)
				WorkflowCatalog.prefetch()
				BlockActionsMenu.buildAddBlockDropdown(
					container = actions,
					project = project,
					node = node,
					onCreate = { inConfig, outNode, outData, inData ->
						context.createBlock(inConfig, outNode, outData, inData)
					},
					onCreateWorkflow = { workflow, outNode, outData, inData ->
						context.createWorkflow(workflow, outNode, outData, inData)
					},
				)
				BlockActionsMenu.build(
					container = actions,
					project = project,
					node = node,
					onRename = { name ->
						BlockActionsMenu.defaultRename(node, name)
						applyJobRenamed(node.baseJob, viewport)
					},
					onRunnableStateChanged = {
						refreshInlineBlockFormActions()
					},
					syncRunnableWithRun = true,
					includeEdit = false,
				)
				BlockArgsForm.currentNode = node
				refreshInlineBlockFormActions()
				syncJobsMonitorNames()
			}
		}
	}

	private fun bindBlockPage(node: Node) {
		if (!blockPageActive) {
			return
		}
		val page = blockPage ?: return
		page.bind(
			job = node.baseJob,
			node = node,
		)
	}

	/**
	 * Asks the server again for the images of the focused block's page that a run writes (loss
	 * plots, import previews), when that block's job updates or finishes. Their URLs stay the same
	 * when the files change, so without this a page opened before the run keeps showing the
	 * placeholder until it is reloaded. Unchanged images cost one 304 each.
	 */
	private fun revalidateFocusBlockImages(jobId: String) {
		if (!blockPageActive || jobId != focusJobIdForStatus) {
			return
		}
		currentLayout?.content?.revalidateDynamicImages()
	}

	/** Reloads the focused block's View tab after files and data are deleted. */
	fun refreshFocusBlockView(node: Node) {
		if (!blockPageActive) {
			return
		}
		val focusJobId = focusJobIdForStatus ?: return
		if (node.jobId != focusJobId) {
			return
		}

		val layout = currentLayout ?: return
		val viewport = viewport ?: return

		val token = ++blockViewReloadToken
		blockViewReloadJob?.cancel()
		SingleParticleClassSelectionView.discardActive()
		SingleParticleClass3dSelectionView.discardActive()
		TomographyClassSelectionView.discardActive()
		TomographyClass3dSelectionView.discardActive()
		TomographySvaClassifyView.discardActive()
		TomographySvaRefineView.discardActive()
		TomographySvaMraView.discardActive()
		blockViewReloadJob = AppScope.launch {
			clearBlockViewContent(layout)

			val content = layout.content
			val loadingElem = content.loading("Loading block ...")
			val job = try {
				delayAtLeast(200) {
					loadBlockJob(focusJobId)
				}
			} catch (t: Throwable) {
				content.errorMessage(t)
				return@launch
			} finally {
				content.remove(loadingElem)
			}

			if (token != blockViewReloadToken) {
				return@launch
			}

			node.baseJob = job
			rememberJob(job)

			val ctx = BlockContentContext(viewport, layout, project, job, node)
			if (!BlockViewContents.mount(ctx)) {
				layout.bar.clearBlockMetaBar()
				content.add(BlockDetailsPanel(project, job, job.clientInfo.config, node = node))
				layout.bar.setJobMetaInfo(job)
			}

			if (token != blockViewReloadToken) {
				return@launch
			}

			bindBlockPage(node)
			layout.blockPage?.refreshViewTab()
			refreshInlineBlockFormActions()
		}
	}

	private fun clearBlockViewContent(layout: ProjectJobsLayout) {
		focusJobIdForStatus?.let { FocusBlockStats.unregister(it) }
		layout.content.removeAll()
		layout.bar.clearBlockMetaBar()
		for (child in layout.barRight.getChildren().toList()) {
			if (child.hasCssClass("websocket-control")) {
				(child as? WebsocketControl)?.connector?.disconnect()
				layout.barRight.remove(child)
			}
		}
	}

	private suspend fun loadBlockJob(jobId: String): JobData {
		val jobs = Services.projects.getJobs(project.owner.id, project.projectId)
			.map { JobData.deserialize(it) }
		val base = jobs.find { it.jobId == jobId }
			?: throw NoSuchElementException("Block not found: $jobId")
		return base.clientInfo.getJob(jobId)
	}

	/** Open logs for the focused block once cluster job data is available. */
	fun requestOpenLogsForFocusJob() {
		pendingOpenLogs = true
		tryOpenPendingLogs()
	}

	private fun tryOpenPendingLogs(jobId: String? = null) {
		if (!pendingOpenLogs) {
			return
		}
		if (jobId != null && jobId != focusJobIdForStatus) {
			return
		}
		val focusJobId = focusJobIdForStatus ?: return
		if (jobsMonitor.openLatestLogsForBlock(focusJobId)) {
			pendingOpenLogs = false
		}
	}

	private fun refreshFocusBlockStatus(syncFinishedBaseline: Boolean = false) {
		if (!blockPageActive) {
			return
		}
		failedRunBanner.refresh()
		val jobId = focusJobIdForStatus ?: return
		val node = blockContext?.findNode(jobId) ?: return
		// JobsMonitor is authoritative once a job finishes mid-run; keep node.status in sync.
		blockContext?.syncNodeStatusFromJobsMonitor(node, jobsMonitor)
		// Rebind Parameters when edit mode changes (e.g. Running → Ended) so fields lock/unlock live.
		bindBlockPage(node)
		if (BlockArgsForm.currentNode?.jobId == jobId) {
			if (syncFinishedBaseline && BlockRunState.isServerUpToDate(node)) {
				syncInlineFinishedBaselineFromCurrentForm()
			}
			refreshInlineBlockFormActions()
		}
	}

	/** Retry opening logs when cluster job data arrives after a pending open request. */
	private fun retryOpenLogsForFocusJob(jobId: String? = null) {
		tryOpenPendingLogs(jobId)
	}

	private fun applyJobRenamed(job: JobData, viewport: Viewport) {
		rememberJob(job)
		jobsMonitor.updateJobName(job.jobId, job)
		viewport.updateFocusJobName(job.numberedName)
		blockContext?.onJobRenamed(job.jobId)
	}

	/**
	 * Merge the websocket job cache with the hidden block-context diagram and the
	 * focused inline form so [JobsMonitor] can resolve names for newly created blocks.
	 */
	private fun collectKnownJobs(): Map<String, JobData> {
		val map = HashMap(jobsById)
		for (job in blockContext?.diagramJobs() ?: emptyList()) {
			map[job.jobId] = job
		}
		BlockArgsForm.currentNode?.let { map[it.jobId] = it.baseJob }
		return map
	}

	private fun rememberJob(job: JobData) {
		jobsById[job.jobId] = job
	}

	/** Refresh any already-rendered job rows once more job data becomes available. */
	private fun syncJobsMonitorNames(jobIds: Iterable<String>? = null) {
		val jobs = collectKnownJobs()
		for (jobId in jobIds ?: jobs.keys) {
			val job = jobs[jobId] ?: continue
			rememberJob(job)
			jobsMonitor.updateJobName(jobId, job)
		}
	}

	fun connect() {
		if (connector != null) {
			return
		}

		// This connection has no indicator of its own and is opened only once per project,
		// so it has to get itself back after a disconnection.
		val connector = WebsocketConnector(RealTimeServices.project, autoReconnect = true) { signaler, input, output ->

			output.sendMessage(RealTimeC2S.ListenToProject(project.owner.id, project.projectId))

			val msg = input.receiveMessage<RealTimeS2C.ProjectStatus>()
			jobsMonitor.init(msg)
			syncJobsMonitorNames()
			blockContext?.applyProjectStatus(msg)
			refreshFocusBlockStatus()
			retryOpenLogsForFocusJob()

			signaler.connected()

			for (realtimeMsg in input.messages()) {
				when (realtimeMsg) {
					is RealTimeS2C.ProjectRunInit -> {
						jobsMonitor.initRun(realtimeMsg)
						syncJobsMonitorNames(realtimeMsg.jobIds)
						blockContext?.onRunInit(realtimeMsg.jobIds)
						refreshFocusBlockStatus()
						if (focusJobIdForStatus in realtimeMsg.jobIds) {
							retryOpenLogsForFocusJob()
						}
					}
					is RealTimeS2C.ProjectRunStart -> jobsMonitor.startRun(realtimeMsg)
					is RealTimeS2C.JobStart -> {
						jobsMonitor.startJob(realtimeMsg)
						blockContext?.onJobStart(realtimeMsg.jobId)
						refreshFocusBlockStatus()
						retryOpenLogsForFocusJob(realtimeMsg.jobId)
					}
					is RealTimeS2C.JobUpdate -> {
						val job = realtimeMsg.job()
						rememberJob(job)
						jobsMonitor.updateJobName(job.jobId, job)
						val node = blockContext?.findNode(job.jobId)
						// Mode 3 publishes the reference before alignments finish and notifies here.
						if (node?.config?.id == TomographySvaMraNodeConfig.ID) {
							node.refreshImagesOnNextJobUpdate = true
							TomographySvaMraView.refreshReference()
						}
						if (node?.config?.id == TomographySvaClassifyNodeConfig.ID && job.jobId == focusJobIdForStatus) {
							TomographySvaClassifyView.refreshParticles()
						}
						node?.refreshImagesOnNextJobUpdate = true
						node?.baseJob = job
						revalidateFocusBlockImages(job.jobId)
						if (job.jobId == focusJobIdForStatus) {
							FocusBlockStats.notify(job)
						}
					}
					is RealTimeS2C.JobFinish -> {
						jobsMonitor.finishJob(realtimeMsg)
						blockContext?.onJobFinish(realtimeMsg)
						revalidateFocusBlockImages(realtimeMsg.jobId)
						refreshFocusBlockStatus(syncFinishedBaseline = true)
						val focusId = focusJobIdForStatus
						if (focusId != null) {
							val focusNode = blockContext?.findNode(focusId)
							val upstreamFinished = focusNode?.getUpstreamNodes()
								?.any { it.jobId == realtimeMsg.jobId } == true
							if (realtimeMsg.jobId == focusId || upstreamFinished) {
								AppScope.launch {
									try {
										val job = loadBlockJob(focusId)
										focusNode?.baseJob = job
										FocusBlockStats.notify(job)
						if (realtimeMsg.jobId == focusId
							&& focusNode?.config?.id == TomographySvaMraNodeConfig.ID
						) {
							TomographySvaMraView.refreshReference()
						}
						if (realtimeMsg.jobId == focusId
							&& (focusNode?.config?.id == SingleParticleClassSelectionNodeConfig.ID
								|| focusNode?.config?.id == SingleParticleClass3dSelectionNodeConfig.ID
								|| focusNode?.config?.id == TomographyClassSelectionNodeConfig.ID
								|| focusNode?.config?.id == TomographyClass3dSelectionNodeConfig.ID
								|| focusNode?.config?.id == TomographySvaClassifyNodeConfig.ID
								// The data import views have no live connection of their own: they are
								// built once, from the block as it was when the page opened, so one
								// opened before the run goes on saying there is nothing to show.
								|| focusNode?.config?.id == SingleParticleRawDataNodeConfig.ID
								|| focusNode?.config?.id == SingleParticleRelionDataNodeConfig.ID
								|| focusNode?.config?.id == TomographyRawDataNodeConfig.ID
								|| focusNode?.config?.id == TomographyRelionDataNodeConfig.ID)
						) {
							refreshFocusBlockView(focusNode)
						}
									} catch (_: Throwable) {
										// leave stats as-is if refetch fails
									}
								}
							}
						}
					}
					is RealTimeS2C.ProjectRunFinish -> jobsMonitor.finishRun(realtimeMsg)
					is RealTimeS2C.ClusterJobSubmit -> {
						jobsMonitor.submitClusterJob(realtimeMsg)
						refreshFocusBlockStatus()
						retryOpenLogsForFocusJob(realtimeMsg.jobId)
					}
					is RealTimeS2C.ClusterJobStart -> {
						jobsMonitor.startClusterJob(realtimeMsg)
						refreshFocusBlockStatus()
						retryOpenLogsForFocusJob(realtimeMsg.jobId)
					}
					is RealTimeS2C.ClusterJobArrayStart -> {
						jobsMonitor.startClusterJobArray(realtimeMsg)
						refreshFocusBlockStatus()
					}
					is RealTimeS2C.ClusterJobArrayEnd -> {
						jobsMonitor.finishClusterJobArray(realtimeMsg)
						refreshFocusBlockStatus()
					}
					is RealTimeS2C.ClusterJobEnd -> {
						jobsMonitor.finishClusterJob(realtimeMsg)
						refreshFocusBlockStatus()
					}
					is RealTimeS2C.ProjectTransferUpdate -> {
						jobsMonitor.reveal()
						transfersMonitor.update(realtimeMsg.transfer)
						val transfer = realtimeMsg.transfer
						if (transfer.status == ProjectTransferStatus.Canceled && transfer.kind != ProjectTransferKind.Export) {
							val removed = transfer.jobIds.toSet()
							blockContext?.removeNodes(removed)
							for (jobId in removed) {
								jobsById.remove(jobId)
								jobsMonitor.jobDeleted(jobId)
							}
							val focus = focusJobIdForStatus
							if (blockPageActive && focus != null && focus in removed) {
								viewport?.setView(ProjectView(project))
							}
						} else {
							val label = if (transfer.isActive()) {
								"${transfer.progress.phase} ${transfer.progress.percent()}%"
							} else {
								null
							}
							for (jobId in transfer.jobIds) {
								val node = blockContext?.findNode(jobId) ?: continue
								node.indicateTransfer(label, export = transfer.kind == ProjectTransferKind.Export)
								if (transfer.status == ProjectTransferStatus.Finished && jobId == focusJobIdForStatus) {
									refreshFocusBlockView(node)
								}
							}
						}
					}
					else -> Unit
				}
			}
		}
		this.connector = connector

		AppScope.launch {

			// Connect even if the blocks can't be loaded: the names are a nicety, the connection isn't.
			// A failure here used to leave the panel with a connector that never connected and couldn't be retried.
			try {
				jobsById = HashMap(
					Services.projects.getJobs(project.owner.id, project.projectId)
						.mapNotNull { serialized ->
							try {
								JobData.deserialize(serialized)
							} catch (t: Throwable) {
								console.warn("Skipping a block that failed to deserialize", t)
								null
							}
						}
						.associateBy { it.jobId }
				)
			} catch (t: Throwable) {
				t.reportError()
			}

			// close() may have run while the blocks were loading
			if (this@ProjectJobsPanelHost.connector === connector) {
				connector.connect()
			}
		}
	}

	fun close() {
		BlockArgsForm.onBlockActionsVisibilityChange = null
		BlockArgsForm.onSaveAndRun = null
		blockViewReloadJob?.cancel()
		viewport = null
		blockActionsBuildJob?.cancel()
		blockActionsElem = null
		blockActionsVisible = true
		blockPageActive = false
		focusJobIdForStatus = null
		failedRunBanner.detach()
		currentContent = null
		blockContext?.close()
		blockContext = null
		blockPage?.close()
		blockPage = null
		currentLayout = null
		pendingOpenLogs = false
		connector?.disconnect()
		connector = null
		jobsById.clear()
		jobsMonitor.area = null
		transfersMonitor.area = null
	}
}


const val defaultProjectJobsPanelWidth = 360
const val jobsPanelCollapsedWidth = 28
private const val projectJobsPanelMinWidth = 240
private const val projectJobsPanelMaxWidth = 1000
/** Keep in sync with `--jobs-panel-collapse-duration` in micromon.css */
private const val jobsPanelCollapseDurationMs = 220

fun resolvedProjectJobsPanelWidth(): Int =
	(Storage.projectJobsPanelWidth ?: defaultProjectJobsPanelWidth)
		.coerceIn(projectJobsPanelMinWidth, projectJobsPanelMaxWidth)

fun applyProjectJobsPanelWidth(panelRight: Container) {
	setProjectJobsPanelWidth(panelRight, resolvedProjectJobsPanelWidth())
}

private fun Container.findJobsPanelRight(): Container? {
	var node: Container? = this
	while (node != null) {
		if (node.hasCssClass("panel-project-right")) {
			return node
		}
		node = node.parent
	}
	return null
}

private var panelWidthTransitionEnd: ((Event) -> Unit)? = null
private var panelWidthTransitionTimeout: Int? = null

/** Keep the resizable right column in sync when the Jobs/Run or Daemons panel collapses. */
fun syncJobsPanelRightCollapsed(
	panelHost: Container,
	collapsed: Boolean,
	animate: Boolean = true,
	onComplete: (() -> Unit)? = null,
) {
	val panelRight = panelHost.findJobsPanelRight()
	if (panelRight == null) {
		notifyContentAreaResized()
		onComplete?.invoke()
		return
	}

	val el = panelRight.getHTMLElement()
	panelWidthTransitionEnd?.let { listener ->
		el?.removeEventListener("transitionend", listener)
	}
	panelWidthTransitionEnd = null
	panelWidthTransitionTimeout?.let { window.clearTimeout(it) }
	panelWidthTransitionTimeout = null

	if (!animate) {
		el?.classList?.add("jobs-panel-no-transition")
	}

	if (collapsed) {
		setProjectJobsPanelWidth(panelRight, jobsPanelCollapsedWidth)
	} else {
		applyProjectJobsPanelWidth(panelRight)
	}

	fun finish() {
		notifyContentAreaResized()
		onComplete?.invoke()
	}

	if (!animate) {
		// Force layout so the next frame re-enables transitions from the final width.
		el?.offsetWidth
		el?.classList?.remove("jobs-panel-no-transition")
		finish()
		return
	}

	// Only notify after the width slide finishes — an early resize makes the
	// main column reflow mid-animation and reads as a second phase.
	if (el == null) {
		finish()
		return
	}

	lateinit var onEnd: (Event) -> Unit
	onEnd = onEnd@{ ev ->
		val propertyName = ev.asDynamic().propertyName as? String ?: return@onEnd
		if (propertyName != "width" && propertyName != "flex-basis" && propertyName != "max-width") {
			return@onEnd
		}
		el.removeEventListener("transitionend", onEnd)
		if (panelWidthTransitionEnd === onEnd) {
			panelWidthTransitionEnd = null
		}
		panelWidthTransitionTimeout?.let { window.clearTimeout(it) }
		panelWidthTransitionTimeout = null
		finish()
	}
	panelWidthTransitionEnd = onEnd
	el.addEventListener("transitionend", onEnd)
	panelWidthTransitionTimeout = window.setTimeout({
		if (panelWidthTransitionEnd === onEnd) {
			el.removeEventListener("transitionend", onEnd)
			panelWidthTransitionEnd = null
			panelWidthTransitionTimeout = null
			finish()
		}
	}, jobsPanelCollapseDurationMs + 80)
}

private var contentAreaResizePending = false
private var contentAreaResizeIdleTimeout: Int? = null

/**
 * Changing the jobs panel width (collapse/expand or drag-resize) widens the content column, but
 * Plotly's responsive charts (e.g. the Plots tab) only re-fit on the window `resize` event. Nudge
 * them by dispatching a synthetic resize once the browser has applied the new panel width. Calls
 * are coalesced to one dispatch per frame so a burst of them doesn't pile up.
 */
private fun notifyContentAreaResized() {
	contentAreaResizeIdleTimeout?.let { window.clearTimeout(it) }
	contentAreaResizeIdleTimeout = null
	if (contentAreaResizePending) {
		return
	}
	contentAreaResizePending = true
	window.requestAnimationFrame {
		contentAreaResizePending = false
		window.dispatchEvent(Event("resize"))
	}
}

/** Long enough to outlast a drag's stream of mouse-moves, short enough to feel like a consequence of it. */
private const val contentAreaResizeIdleMs = 150

/**
 * Same, but held back until the width stops changing.
 *
 * What listens for that resize is far more expensive than one frame: the Plots tab relayouts every
 * chart on it synchronously, which is the whole reason the event is dispatched at all. Sending one
 * per frame of a drag therefore costs more than a frame each time, and the panel edge falls a long
 * way behind the pointer - the drag is the interaction being served here, so it gets the frames, and
 * the charts re-fit in the first lull instead of on every step of the way there.
 */
private fun notifyContentAreaResizedWhenIdle() {
	if (contentAreaResizePending) {
		return
	}
	contentAreaResizeIdleTimeout?.let { window.clearTimeout(it) }
	contentAreaResizeIdleTimeout = window.setTimeout({
		contentAreaResizeIdleTimeout = null
		notifyContentAreaResized()
	}, contentAreaResizeIdleMs)
}

private fun setProjectJobsPanelWidth(panelRight: Container, width: Int) {
	val widthPx = "${width}px"
	// The panel may not be in the DOM yet (e.g. during Viewport construction).
	panelRight.getHTMLElement()?.style?.let { style ->
		style.width = widthPx
		style.flexBasis = widthPx
		style.minWidth = widthPx
		style.maxWidth = widthPx
	}
}

/** Adds a vertical drag handle to the left edge of the right (jobs) panel. */
fun makeJobsPanelResizable(panelRight: Container) {

	val minWidth = projectJobsPanelMinWidth
	val maxWidth = projectJobsPanelMaxWidth

	panelRight.addCssClass("jobs-resizable")
	applyProjectJobsPanelWidth(panelRight)

	val existingHandle = panelRight.getChildren().firstOrNull { it.hasCssClass("jobs-resize-handle") }
	if (existingHandle != null) {
		// Keep the handle after stack-panel mounts so it stays clickable.
		panelRight.remove(existingHandle)
		panelRight.add(existingHandle)
		return
	}

	// Added, not given to the constructor, so the lookup above finds it - see the note on the logs
	// dock handle below.
	val handle = Div().apply { addCssClass("jobs-resize-handle") }
	panelRight.add(handle)

	var dragging = false
	var startX = 0.0
	var startWidth = 0
	var pointerX = 0.0
	var width = 0
	var frame: Int? = null

	fun currentWidth(): Int =
		panelRight.getHTMLElementOrThrow().offsetWidth

	fun applyPointerWidth() {
		width = (startWidth - (pointerX - startX)).roundToInt().coerceIn(minWidth, maxWidth)
		setProjectJobsPanelWidth(panelRight, width)
	}

	lateinit var onMove: (Event) -> Unit
	lateinit var onUp: (Event) -> Unit

	onMove = onMove@{ ev ->
		if (!dragging) {
			return@onMove
		}
		pointerX = (ev as MouseEvent).clientX.toDouble()
		if (frame != null) {
			return@onMove
		}
		// One width write per frame, from wherever the pointer has got to by then: a mouse can
		// report several moves per frame, and each width change invalidates the layout of
		// everything in the content column.
		frame = window.requestAnimationFrame {
			frame = null
			if (dragging) {
				applyPointerWidth()
				notifyContentAreaResizedWhenIdle()
			}
		}
	}

	onUp = onUp@{ _ ->
		if (!dragging) {
			return@onUp
		}
		dragging = false
		frame?.let { window.cancelAnimationFrame(it) }
		frame = null
		// the last move may not have reached a frame yet
		applyPointerWidth()
		panelRight.getHTMLElement()?.classList?.remove("jobs-resizing")
		document.removeEventListener("mousemove", onMove)
		document.removeEventListener("mouseup", onUp)
		document.body?.style?.removeProperty("user-select")
		Storage.projectJobsPanelWidth = width
		notifyContentAreaResized()
	}

	handle.onEvent {
		mousedown = { me ->
			me.preventDefault()
			startX = me.clientX.toDouble()
			pointerX = startX
			startWidth = currentWidth()
			width = startWidth
			dragging = true
			// Set on the element rather than through KVision, whose class change would re-render
			// the whole jobs list before the drag can start. The transition this turns off has to
			// be off before the first width write, or the panel edge eases towards the pointer
			// from a fifth of a second behind it.
			panelRight.getHTMLElement()?.classList?.add("jobs-resizing")
			document.addEventListener("mousemove", onMove)
			document.addEventListener("mouseup", onUp)
			document.body?.style?.setProperty("user-select", "none")
		}
	}
}


private fun prepareLogsDockForLayoutRebuild(panelBottom: Div) {
	panelBottom.removeCssClass("docked-logs-open")
	panelBottom.getHTMLElement()?.style?.removeProperty("height")
	ClusterJobLogViewer.prepareDockForLayoutRebuild(panelBottom)
	for (child in panelBottom.getChildren().toList()) {
		if (!child.hasCssClass("logs-resize-handle")) {
			panelBottom.remove(child)
		}
	}
}

private const val dockedLogsPanelMinHeight = 120
private const val dockedLogsPanelDefaultHeight = 400

private fun dockedLogsPanelMaxHeight(panelBottom: Div): Int {
	// A dock that has not been laid out yet - no element, or one the page has given no height - still
	// has to be given a height to open at, and the default is a better answer than the minimum. This
	// is the only step in opening a log that can fail outright, and a log that cannot be measured is
	// no reason for the click to do nothing at all.
	val parentHeight = panelBottom.getHTMLElement()
		?.parentElement
		?.clientHeight
		?.takeIf { it > 0 }
		?: 800
	return (parentHeight * 0.85).toInt().coerceAtLeast(dockedLogsPanelMinHeight)
}

/** Apply stored (or default) height when tucking logs into the bottom dock. */
fun ensureDockedLogsPanelHeight(panelBottom: Div) {
	val maxHeight = dockedLogsPanelMaxHeight(panelBottom)
	val height = (Storage.dockedLogsPanelHeight ?: dockedLogsPanelDefaultHeight)
		.coerceIn(dockedLogsPanelMinHeight, maxHeight)
	panelBottom.height = height.px
}

private const val dockedLogsSplitDefaultPercent = 50
private const val dockedLogsSplitMinPercent = 20
private const val dockedLogsSplitMaxPercent = 80

/** Share of a split dock's width given to the first pane: where a divider settles. */
fun dockedLogsSplitPercent(): Int =
	(Storage.dockedLogsSplitPercent ?: dockedLogsSplitDefaultPercent)
		.coerceIn(dockedLogsSplitMinPercent, dockedLogsSplitMaxPercent)

/**
 * Divide the width of a split logs container between its two panes.
 *
 * Written as a custom property rather than a width on the pane because the two layouts express the
 * division differently: tucked in the dock the panes are flex items and the first takes this as its
 * basis, while filling the page they are absolutely positioned cards and this is the edge they meet
 * at. Either way the handle's own width never has to be figured into the arithmetic.
 */
private fun setDockedLogsSplit(container: Component, percent: Double) {
	container.getHTMLElement()?.style?.setProperty("--logs-split-percent", "${percent.toFixed(2)}%")
}

/** Apply the stored (or default) split fraction to whichever container holds the panes. */
fun applyDockedLogsSplit(container: Component) {
	setDockedLogsSplit(container, dockedLogsSplitPercent().toDouble())
}

/** Long enough to read as movement, short enough that nobody waits for it. */
private const val dockedLogsSplitSlideMs = 200.0

/**
 * Slide a split's division from [fromPercent] to [toPercent], then call [onDone].
 *
 * Moving the division rather than a panel's own width covers both layouts with one tween and no
 * geometry to measure: this property is the first pane's flex basis while the logs are tucked in the
 * dock, and the edge the two cards meet at while they fill the page. Either way the pane on one side
 * grows as the other shrinks, which is the whole point of animating it - a pane opening out of the
 * edge, or leaving through it.
 *
 * [fromPercent] is applied immediately rather than waited for, so a caller can hand over panes that
 * are already laid out at their settled division and have them pulled back to the edge in the same
 * frame, with nothing painted in between.
 *
 * Stepped here rather than left to a CSS transition, which would need the property registered through
 * `@property` to interpolate at all, and would report its end with an event that never arrives in the
 * browsers where it cannot.
 *
 * Returns a function that lands the animation at once, for a caller that cannot wait for it.
 */
fun animateDockedLogsSplit(
	container: Component,
	fromPercent: Double,
	toPercent: Double,
	onDone: () -> Unit,
): () -> Unit {

	val from = fromPercent
	val to = toPercent
	setDockedLogsSplit(container, from)
	var startMs: Double? = null
	var frame: Int? = null
	var landed = false

	fun land() {
		if (landed) {
			return
		}
		landed = true
		frame?.let { window.cancelAnimationFrame(it) }
		setDockedLogsSplit(container, to)
		onDone()
	}

	fun step(nowMs: Double) {
		if (landed) {
			return
		}
		val startedAt = startMs ?: nowMs.also { startMs = it }
		val t = ((nowMs - startedAt)/dockedLogsSplitSlideMs).coerceIn(0.0, 1.0)
		if (t >= 1.0) {
			land()
			return
		}
		// eased out, so the pane leaves briskly and the one that stays settles rather than slams
		setDockedLogsSplit(container, from + (to - from)*(1.0 - (1.0 - t)*(1.0 - t)))
		frame = window.requestAnimationFrame { step(it) }
	}

	frame = window.requestAnimationFrame { step(it) }
	return { land() }
}

/**
 * A vertical drag handle for the boundary between the two log panes.
 *
 * The container is looked up per drag rather than captured: the project and session views each have
 * their own dock, the logs move between a dock and the main area, and one handle serves all of them.
 * Storage is written on mouseup only; the drag itself just moves the custom property.
 */
fun dockedLogsSplitHandle(dock: () -> Widget?): Div {

	val handle = Div(classes = setOf("logs-split-handle"))

	var dragging = false
	var startX = 0.0
	var startPercent = dockedLogsSplitDefaultPercent.toDouble()
	var pixelsPerPercent = 1.0
	var percent = startPercent

	lateinit var onMove: (Event) -> Unit
	lateinit var onUp: (Event) -> Unit

	onMove = onMove@{ ev ->
		if (!dragging) {
			return@onMove
		}
		val container = dock()
			?: return@onMove
		val me = ev as MouseEvent

		// Measured from where the drag began, like the height handle below, rather than by adding up
		// one delta per event. The few pixels a mousemove carries are a fraction of a percent, so
		// rounding each delta to whole percent throws most of it away, and throws it away for good
		// once the next event measures from the new position: a divider that trails the pointer and
		// never catches up. Clamping an absolute reading is also harmless - drag past the limit and
		// back, and the divider is under the pointer again rather than an edge's width away from it.
		percent = (startPercent + (me.clientX.toDouble() - startX)/pixelsPerPercent)
			.coerceIn(dockedLogsSplitMinPercent.toDouble(), dockedLogsSplitMaxPercent.toDouble())
		setDockedLogsSplit(container, percent)
	}

	onUp = onUp@{ _ ->
		if (!dragging) {
			return@onUp
		}
		dragging = false
		dock()?.removeCssClass("logs-split-resizing")
		document.removeEventListener("mousemove", onMove)
		document.removeEventListener("mouseup", onUp)
		document.body?.style?.removeProperty("user-select")
		Storage.dockedLogsSplitPercent = percent.roundToInt()
	}

	handle.onEvent {
		mousedown = onMouseDown@{ me ->
			me.preventDefault()
			val container = dock()
				?: return@onMouseDown
			startPercent = dockedLogsSplitPercent().toDouble()
			pixelsPerPercent = dockedLogsSplitPixelsPerPercent(container, startPercent)
				?: return@onMouseDown
			dragging = true
			startX = me.clientX.toDouble()
			percent = startPercent
			container.addCssClass("logs-split-resizing")
			document.addEventListener("mousemove", onMove)
			document.addEventListener("mouseup", onUp)
			document.body?.style?.setProperty("user-select", "none")
		}
	}

	return handle
}

/**
 * How many pixels one percent of the split is worth, measured once at the start of a drag.
 *
 * Taken from the first pane's own width rather than from the container's, because the percentage
 * resolves against a different box in each layout: it is a flex basis in the dock, which percentages
 * measure against the content box, and `left`/`right` on absolutely positioned cards while the logs
 * fill the page, which measure against the padding box. Measuring what the current percentage actually
 * produced covers both, and whatever padding, borders and handle width are in play with them - so the
 * divider moves as far as the mouse did rather than nearly as far.
 */
private fun dockedLogsSplitPixelsPerPercent(container: Widget, percent: Double): Double? {

	val elem = container.getHTMLElement()
		?: return null

	val paneWidth = elem.querySelector(".logs-pane-0")
		?.getBoundingClientRect()
		?.width
		?.takeIf { it > 0.0 }
	if (paneWidth != null && percent > 0.0) {
		return paneWidth/percent
	}

	// nothing laid out to measure: the padding box is the closer of the two boxes to guess with
	return elem.clientWidth
		.toDouble()
		.takeIf { it > 0.0 }
		?.let { it/100.0 }
}

/** Adds a horizontal drag handle on the top edge of the bottom dock (pinned logs) panel. */
fun makeDockedLogsPanelResizable(panelBottom: Div) {

	panelBottom.addCssClass("logs-panel-resizable")

	if (panelBottom.getChildren().any { it.hasCssClass("logs-resize-handle") }) {
		return
	}

	// Added rather than given to the constructor so that the check above, and the one in
	// [prepareLogsDockForLayoutRebuild] that means to keep this handle, can find it: KVision holds
	// constructor classes in `intClasses`, which `hasCssClass` does not read (ProjectView has a note
	// on the same trap). Constructed with the class, a dock grows another handle for every log opened
	// into it, and the rebuild that means to keep the handle removes it instead.
	val handle = Div().apply { addCssClass("logs-resize-handle") }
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
