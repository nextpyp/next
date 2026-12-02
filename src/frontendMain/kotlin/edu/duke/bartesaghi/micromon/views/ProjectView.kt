package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.diagram.PendingBlockPlacement
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.diagram.nodes.deduplicate
import edu.duke.bartesaghi.micromon.diagram.nodes.lazyLoadsDisplayCounts
import edu.duke.bartesaghi.micromon.diagram.nodes.runProjectJobs
import edu.duke.bartesaghi.micromon.nodes.BlockStage
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.nodes.WorkflowData
import edu.duke.bartesaghi.micromon.nodes.WorkflowSource
import edu.duke.bartesaghi.micromon.nodes.WorkflowType
import edu.duke.bartesaghi.micromon.nodes.blockStage
import edu.duke.bartesaghi.micromon.nodes.compatibleWith
import edu.duke.bartesaghi.micromon.nodes.standalone
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.admin.Admin
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.core.onEvent
import io.kvision.dropdown.ddLink
import io.kvision.dropdown.dropDown
import io.kvision.dropdown.header
import io.kvision.dropdown.separator
import edu.duke.bartesaghi.micromon.components.LabeledToggle
import io.kvision.form.text.TextInput
import io.kvision.html.*
import io.kvision.modal.Confirm
import io.kvision.modal.Modal
import io.kvision.navbar.navLink
import io.kvision.panel.Side
import io.kvision.panel.dockPanel
import io.kvision.panel.stackPanel
import io.kvision.panel.tabPanel
import io.kvision.toast.Toast
import io.kvision.utils.px
import io.kvision.window.Window
import io.kvision.window.window
import js.getHTMLElement
import js.getHTMLElementOrThrow
import js.micromondiagrams.allSized
import js.values
import kotlin.js.Date
import kotlinx.browser.document
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.EventListener
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.MouseEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay


fun Widget.onGoToProject(project: ProjectData) {
	onGo(ProjectView.path(project))
}

private data class UseDataPopupSource(
	val jobId: String,
	val dataId: String
)

private enum class RunBlockFilter {
	All, Selected, Unselected, Invalid
}

private enum class WorkflowSourceFilter {
	System,
	Mine,
	Shared
}

class ProjectView(val project: ProjectData) : View {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)$") { userId, projectId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						viewport.setView(ProjectView(project))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData) = "/project/${project.owner.id}/${project.projectId}"

		/** Block to zoom onto once the graph has loaded, set by [goToGraphBlock]. */
		private var pendingGraphJobId: String? = null

		/** Navigate to the project graph from elsewhere, arriving zoomed onto [jobId]. */
		fun goToGraphBlock(project: ProjectData, jobId: String) {
			pendingGraphJobId = jobId
			routing.go(path(project))
		}

		private fun consumePendingGraphJobId(): String? {
			val jobId = pendingGraphJobId
			pendingGraphJobId = null
			return jobId
		}
	}

	override val routed = Companion
	override val elem = Div(classes = setOf("project-view"))

	private var connector: WebsocketConnector? = null
	private var findShortcutCleanup: (() -> Unit)? = null
	private var diagramDriver: DiagramDriver? = null
	private var blocksTable: BlocksTable? = null
	private var blocksCardView: BlocksCardView? = null
	private var tableTabElem: Div? = null
	private var tableStageContainer: Div? = null
	private var cardStageContainer: Div? = null

	override fun init(viewport: Viewport) {

		// update the navbar
		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
			}
		}

		// layout: project toolbar on the left; jobs panel is shared in the viewport shell
		val leftColumn = elem

		val toolbar = leftColumn.div(classes = setOf("toolbar", "dock-window"))
		val toolbarLeft = toolbar.div(classes = setOf("toolbar-left"))
		val toolbarFill = toolbar.div(classes = setOf("toolbar-fill"))
		val toolbarCenter = toolbar.div(classes = setOf("toolbar-center"))
		val toolbarRight = toolbar.div(classes = setOf("toolbar-right"))

		// Create the diagram dock panel directly in the view (not inside tabs)
		// This ensures the diagram is in the DOM when it's created
		val dock = leftColumn.dockPanel(classes = setOf("panel-project"))
		val panelLeft = Div(classes = setOf("panel-project-left")).also { dock.add(it, Side.CENTER) }

		val panelRight = viewport.sharedProjectJobsPanelRight
		for (child in panelRight.getChildren().toList()) {
			if (child.hasCssClass("project-jobs-panel-mount")) {
				panelRight.remove(child)
			}
		}

		// Stack diagram and table in the same area; use CSS visibility (not display:none) so the
		// diagram canvas keeps its dimensions and renders correctly when switching back
		val viewSwitcherContainer = panelLeft.div(classes = setOf("project-view-switcher"))
		// Hidden until the first fit. The canvas otherwise paints at 100% zoom, then snaps out
		// once card sizes arrive. visibility (not display) so those sizes can still be measured.
		val diagramWrapper = viewSwitcherContainer.div(classes = setOf("project-view-diagram-wrap", "diagram-pending-fit"))
		val diagram = Diagram(diagramWrapper).apply {
			// don't lock the model, so users can drag nodes around
			//locked = true
		}
		val tableContainer = viewSwitcherContainer.div(classes = setOf("blocks-table-container"))
		tableContainer.addCssClass("project-view-table-hidden")
		tableTabElem = tableContainer
		tableStageContainer = tableContainer.div(classes = setOf("stage-container"))

		val cardContainer = viewSwitcherContainer.div(classes = setOf("blocks-card-container"))
		cardContainer.addCssClass("project-view-gallery-hidden")
		cardStageContainer = cardContainer.div(classes = setOf("stage-container"))

		// overlay container for logs/args filling the whole left column (diagram + bottom dock region)
		val logArea = panelLeft.div(classes = setOf("project-log-area"))
		BlockArgsForm.area = logArea

		val panelBottom = Div(classes = setOf("panel-project-bottom")).also { panelLeft.add(it) }

		// layout the toolbar
		val importDataButton = toolbarLeft.button("Import Data", icon = "fas fa-microscope")
		val importWorkflowButton = toolbarLeft.button("Import Workflow", icon = "fas fa-forward")
		val importBundleButton = toolbarLeft.button("Import Blocks", icon = "fas fa-file-import")
		WorkflowCatalog.prefetch()
		val selectionDropdown = toolbarLeft.dropDown("Selection", icon = "fas fa-object-ungroup")

		// View toggle: right-aligned icon-only buttons (match Dashboard/Sessions)
		val viewButtons = toolbarRight.div(classes = setOf("view-mode-toggle"))
		val diagramViewButton = viewButtons.button("", icon = "fas fa-project-diagram", classes = setOf("view-mode-btn")).apply {
			title = "Graph View"
			addCssClass("active")
		}
		val tableViewButton = viewButtons.button("", icon = "fas fa-list", classes = setOf("view-mode-btn")).apply {
			title = "List View"
		}
		val galleryViewButton = viewButtons.button("", icon = "fas fa-th", classes = setOf("view-mode-btn")).apply {
			title = "Gallery View"
		}

		var currentProject = project
		ProjectActions.addKebabButton(toolbarRight) {
			ProjectActions.menuItems(
				currentProject,
				onRenamed = { updated ->
					currentProject = updated
					viewport.updateFocusJobName(updated.numberedName)
				},
				onSlurmLoginChanged = { updated ->
					currentProject = updated
				},
				onDeleted = {
					DashboardView.goNow(viewport)
				},
				onDeleteFailed = {
					DashboardView.restoreIfHidden(currentProject)
				},
			)
		}

		// Only useful in the graph view, since picking a result zooms the graph; the list and
		// gallery views reach the same place through each block's actions menu instead.
		val blockFindSearch = BlockFindSearch { diagram.nodes() }
		toolbarFill.add(blockFindSearch)

		fun hideBlockFindSearch() {
			blockFindSearch.closeSearch()
			blockFindSearch.visible = false
		}

		// Function to switch views using CSS visibility so the diagram never loses layout/dimensions
		fun showDiagramView() {
			diagramWrapper.removeCssClass("project-view-diagram-hidden")
			tableContainer.addCssClass("project-view-table-hidden")
			cardContainer.addCssClass("project-view-gallery-hidden")
			diagramViewButton.addCssClass("active")
			tableViewButton.removeCssClass("active")
			galleryViewButton.removeCssClass("active")
			selectionDropdown.enabled = true
			blockFindSearch.visible = true
			Storage.projectViewTabIndex = 0
		}

		fun showTableView() {
			diagramWrapper.addCssClass("project-view-diagram-hidden")
			tableContainer.removeCssClass("project-view-table-hidden")
			cardContainer.addCssClass("project-view-gallery-hidden")
			diagramViewButton.removeCssClass("active")
			tableViewButton.addCssClass("active")
			galleryViewButton.removeCssClass("active")
			selectionDropdown.enabled = false
			hideBlockFindSearch()
			Storage.projectViewTabIndex = 1
			kotlinx.browser.window.requestAnimationFrame {
				diagramDriver?.ensureBlocksTable()
			}
		}

		fun showGalleryView() {
			diagramWrapper.addCssClass("project-view-diagram-hidden")
			tableContainer.addCssClass("project-view-table-hidden")
			cardContainer.removeCssClass("project-view-gallery-hidden")
			diagramViewButton.removeCssClass("active")
			tableViewButton.removeCssClass("active")
			galleryViewButton.addCssClass("active")
			selectionDropdown.enabled = false
			hideBlockFindSearch()
			Storage.projectViewTabIndex = 2
			kotlinx.browser.window.requestAnimationFrame {
				diagramDriver?.ensureBlocksCardView()
			}
		}

		// Restore last view from storage
		when (Storage.projectViewTabIndex) {
			1 -> showTableView()
			2 -> showGalleryView()
		}

		val driver = DiagramDriver(viewport, diagram, panelRight, panelBottom, logArea).also {
			diagramDriver = it
		}

		// Wire up view toggle events (after driver: block selection filters the jobs panel)
		diagramViewButton.onClick {
			showDiagramView()
			driver.syncJobsPanelToDiagramSelection()
		}
		tableViewButton.onClick {
			showTableView()
			driver.syncJobsPanelToTableSelection()
		}
		galleryViewButton.onClick {
			showGalleryView()
			driver.syncJobsPanelToGallerySelection()
		}

		// Switch to the graph, select the block and glide the viewport onto it
		fun showBlockInGraph(node: Node) {
			ClusterJobLogViewer.closeCurrentAreaViewer()
			BlockArgsForm.closeCurrent()
			showDiagramView()
			diagram.selectOnly(node)
			// one frame for the graph to be laid out, so the animation starts from where it really is
			kotlinx.browser.window.requestAnimationFrame {
				diagram.animateToNode(node)
			}
		}

		blockFindSearch.onPick = { node ->
			showBlockInGraph(node)
		}

		// Pulse the block where it sits, leaving the viewport alone; a block parked off-screen
		// would pulse where nobody can see it, so say so instead of moving the graph unasked.
		fun revealBlockInGraph(node: Node) {
			diagram.flashNode(node)
			if (!diagram.isNodeInView(node)) {
				Toast.info("${node.baseJob.numberedName} is outside the current view")
			}
		}

		fun showGraphAndRevealBlock(node: Node) {
			ClusterJobLogViewer.closeCurrentAreaViewer()
			BlockArgsForm.closeCurrent()
			showDiagramView()
			// one frame for the graph to be showing, so the pulse isn't spent while hidden
			kotlinx.browser.window.requestAnimationFrame {
				revealBlockInGraph(node)
			}
		}

		fun graphViewShowing(): Boolean =
			!diagramWrapper.hasCssClass("project-view-diagram-hidden")

		// the list and gallery kebab menus reach the graph through these
		driver.onFocusBlockInGraph = { jobId ->
			diagram.findNode(jobId)
				?.let { showBlockInGraph(it) }
		}
		driver.onRevealBlockInGraph = { jobId ->
			diagram.findNode(jobId)
				?.let { showGraphAndRevealBlock(it) }
		}

		// The graph actions in the Jobs panel: what they can offer, and what to call it,
		// depends on whether the graph is the view the user is already looking at.
		driver.blockGraphActions = { jobId ->
			val node = diagram.findNode(jobId)
			when {

				node == null -> emptyList()

				graphViewShowing() -> listOf(
					RowActionsMenu.Item("Reveal location", "fas fa-bullseye") {
						revealBlockInGraph(node)
					},
					RowActionsMenu.Item("Focus on block", "fas fa-crosshairs") {
						showBlockInGraph(node)
					},
				)

				else -> listOf(
					RowActionsMenu.Item("Reveal in graph", "fas fa-bullseye") {
						showGraphAndRevealBlock(node)
					},
					RowActionsMenu.Item("Focus in graph", "fas fa-crosshairs") {
						showBlockInGraph(node)
					},
				)
			}
		}

		val onFindShortcut = EventListener { e ->
			val ke = e as KeyboardEvent
			if (ke.key != "/") {
				return@EventListener
			}
			if (ke.altKey || ke.ctrlKey || ke.metaKey) {
				return@EventListener
			}
			// the search only makes sense while the graph is showing
			if (!blockFindSearch.visible) {
				return@EventListener
			}
			val target = ke.target as? HTMLElement ?: return@EventListener
			val tag = target.tagName.lowercase()
			if (tag == "input" || tag == "textarea" || tag == "select" || target.isContentEditable) {
				return@EventListener
			}
			ke.preventDefault()
			blockFindSearch.focusInput()
		}
		document.addEventListener("keydown", onFindShortcut)
		findShortcutCleanup = {
			document.removeEventListener("keydown", onFindShortcut)
			blockFindSearch.closeSearch()
		}

		// wire up toolbar events
		importDataButton.enableClickIf(project.canWrite()) {
			driver.showImportDataModal()
		}
		importWorkflowButton.enableClickIf(project.canWrite()) {
			driver.showImportWorkflowModal()
		}
		importBundleButton.enableClickIf(project.canWrite()) {
			ProjectImportDialog(project, driver.attachChoices()) { result ->
				driver.showTransfer(result.transfer)
				if (result.project.projectId == project.projectId && result.project.owner.id == project.owner.id) {
					driver.installImported(result.jobs.mapNotNull { serialized ->
						try {
							JobData.deserialize(serialized)
						} catch (t: Throwable) {
							console.warn("Skipping an imported block", t)
							null
						}
					})
				}
			}.show()
		}
		diagram.onSelectionChanged = { selectedNodes ->

			if ((Storage.projectViewTabIndex ?: 0) == 0) {
				// Read the diagram again when the timer fires so a second click replaces this one.
				driver.scheduleJobsPanelSync { driver.syncJobsPanelToDiagramSelection() }
			}

			// rebuild the selection menu
			selectionDropdown.removeAll()

			selectionDropdown.ddLink("Select All").onClick {
				ClusterJobLogViewer.closeCurrentAreaViewer()
				BlockArgsForm.closeCurrent()
				diagram.nodes().forEach { it.selected = true }
				diagram.update()
				diagram.onSelectionChanged(diagram.nodes().filter { it.selected })
			}

			if (selectedNodes.isNotEmpty()) {
				selectionDropdown.header("Selected: ${selectedNodes.size}")

				selectionDropdown.separator()

				selectionDropdown.ddLink("Deselect All").onClick {
					ClusterJobLogViewer.closeCurrentAreaViewer()
				BlockArgsForm.closeCurrent()
					selectedNodes.forEach { it.selected = false }
					diagram.update()
					diagram.onSelectionChanged(emptyList())
				}
				selectionDropdown.separator()

				selectionDropdown.ddLink("Run selected").enableClickIf(project.canWrite()) {
					ClusterJobLogViewer.closeCurrentAreaViewer()
				BlockArgsForm.closeCurrent()
					driver.runSelectedNodes(selectedNodes)
				}

				selectionDropdown.ddLink("Copy selected").enableClickIf(project.canWrite()) {
					ClusterJobLogViewer.closeCurrentAreaViewer()
				BlockArgsForm.closeCurrent()
					AppScope.launch {
						driver.copySelectedNodes(selectedNodes)
					}
				}
				selectionDropdown.ddLink("Export selected …").enableClickIf(project.canWrite()) {
					ClusterJobLogViewer.closeCurrentAreaViewer()
					BlockArgsForm.closeCurrent()
					ProjectExportDialog(project, selectedNodes.map { it.jobId }) { driver.showTransfer(it) }.show()
				}
				selectionDropdown.ddLink("Export as workflow …").enableClickIf(project.canWrite()) {
					ClusterJobLogViewer.closeCurrentAreaViewer()
					BlockArgsForm.closeCurrent()
					WorkflowExportDialog(project, selectedNodes.map { it.jobId }).show {
						driver.invalidateImportWorkflowsCache()
					}
				}
				val copying = selectedNodes.any { it.isTransferring() }
				selectionDropdown.ddLink("Delete selected ...").enableClickIf(project.canWrite() && !copying) {
					ClusterJobLogViewer.closeCurrentAreaViewer()
				BlockArgsForm.closeCurrent()
					driver.showDeleteForm(selectedNodes)
				}
			}
		}

		// Initialize the dropdown with the Select All option
		diagram.onSelectionChanged(emptyList())

		// implement the realtime connection protocol
		// reconnect by itself: each connection starts with the project status, which rebuilds the runs
		val connector = WebsocketConnector(RealTimeServices.project, autoReconnect = true) { signaler, input, output ->

			// tell the server we want to listen to this project
			output.sendMessage(RealTimeC2S.ListenToProject(project.owner.id, project.projectId))

			// wait for the initial status
			val status = input.receiveMessage<RealTimeS2C.ProjectStatus>()

			// this status describes the diagram's nodes, which load in parallel with this
			// connection, so don't apply it until they're actually there
			driver.awaitJobsReady()
			driver.init(status)

			signaler.connected()

			// wait for responses from the server
			for (msg in input.messages()) {
				when (msg) {
					is RealTimeS2C.ProjectRunInit -> driver.onRunInit(msg)
					is RealTimeS2C.ProjectRunStart -> driver.onRunStart(msg)
					is RealTimeS2C.JobStart -> driver.onJobStart(msg)
					is RealTimeS2C.JobUpdate -> driver.onJobUpdate(msg)
					is RealTimeS2C.JobFinish -> driver.onJobFinish(msg)
					is RealTimeS2C.ProjectRunFinish -> driver.onRunFinish(msg)
					is RealTimeS2C.ClusterJobSubmit -> driver.onClusterJobSubmit(msg)
					is RealTimeS2C.ClusterJobStart -> driver.onClusterJobStart(msg)
					is RealTimeS2C.ClusterJobArrayStart -> driver.onClusterJobArrayStart(msg)
					is RealTimeS2C.ClusterJobArrayEnd -> driver.onClusterJobArrayFinish(msg)
					is RealTimeS2C.ClusterJobEnd -> driver.onClusterJobFinish(msg)
					is RealTimeS2C.ProjectTransferUpdate -> driver.showTransfer(msg.transfer)
					else -> Unit
				}
			}
		}
		this.connector = connector
		toolbarCenter.add(WebsocketControl(connector))

		toolbar.onClick {
			ClusterJobLogViewer.closeCurrentAreaViewer()
				BlockArgsForm.closeCurrent()
		}

		// Start the realtime connection now rather than after the jobs arrive, so the server's
		// run-history lookup overlaps the job load instead of queueing behind it.
		connector.connect()

		// load the jobs for this project
		AppScope.launch {

			// True once a size callback is registered to reveal the canvas. The launch's
			// finally runs before those callbacks, so it must not reveal early.
			var fitScheduled = false
			try {

				val jobs = try {
					Services.projects.getJobs(project.owner.id, project.projectId)
						.mapNotNull { serialized ->
							try {
								JobData.deserialize(serialized)
							} catch (t: Throwable) {
								console.warn("Skipping a block that failed to deserialize", t)
								null
							}
						}
				} catch (t: Throwable) {
					t.reportError()
					Toast.error("Failed to load project blocks: ${t.message ?: "(unknown)"}")
					emptyList()
				}

				// make nodes and links in one paint — each node constructor otherwise
				// triggers a full canvas + minimap refresh
				diagram.batch {
					val nodesByJobId = jobs.associate { job ->
						val node = job.clientInfo.makeNode(viewport, diagram, project, job)
						driver.wireEvents(node)
						diagram.addNode(node)
						job.jobId to node
					}

					for (job in jobs) {
						val inNode = nodesByJobId[job.jobId] ?: continue

						for (inputData in job.clientInfo.config.inputs) {
							val inPort = inNode.getInPortOrThrow(inputData)
							val inputId = job.common.inputs[inputData.id] ?: continue

							val outNode = nodesByJobId[inputId.jobId] ?: continue
							val outData = outNode.config.findOutput(inputId.dataId)
							if (outData == null) {
								console.warn("skipping link into ${job.jobId}: block ${outNode.config.id} has no output '${inputId.dataId}'")
								continue
							}
							val outPort = outNode.getOutPortOrThrow(outData)

							diagram.addLink(outPort.link(inPort))
						}
					}
				}

				val noteJobIds = try {
					Services.projects.jobsWithNotes(project.owner.id, project.projectId).toSet()
				} catch (t: Throwable) {
					console.warn("Could not load which blocks have notes", t)
					emptySet()
				}
				driver.showBlockNotes(noteJobIds)
				for (node in diagram.nodes()) {
					if (node.baseJob.common.transferId != null) {
						node.indicateTransfer("Transfer in progress")
					}
				}
				try {
					val listed = Services.projectTransfers.list(project.owner.id, project.projectId)
					val openIds = ProjectTransferShelf.load()
						.filter { it.userId == project.owner.id && it.projectId == project.projectId }
						.map { it.transferId }
						.toSet()
					val listedIds = listed.map { it.transferId }.toSet()
					for (transfer in listed) {
						// Finished rows stay on the shelf until Close. A reload used to
						// keep the last Running or queued snapshot and never replace it.
						if (transfer.isActive() || transfer.transferId in openIds) {
							driver.showTransfer(transfer)
						}
					}
					for (saved in ProjectTransferShelf.load()) {
						if (saved.userId != project.owner.id || saved.projectId != project.projectId) continue
						if (!saved.isActive() || saved.transferId in listedIds) continue
						driver.showTransfer(saved.copy(
							status = ProjectTransferStatus.Finished,
							progress = saved.progress.copy(phase = "done", message = "Finished")
						))
					}
				} catch (t: Throwable) {
					console.warn("Could not load project transfers", t)
				}

				val pendingPlace = PendingBlockPlacement.consume()
				val pendingJobIds = pendingPlace.map { it.jobId }.toSet()

				fun placePending() {
					for (request in pendingPlace) {
						val node = diagram.findNode(request.jobId) ?: continue
						val source = request.copySourceJobId?.let { diagram.findNode(it) }
						if (source != null) {
							diagram.placeCopy(node, source)
						} else {
							val upstream = request.upstreamJobIds.mapNotNull { diagram.findNode(it) }
								.ifEmpty { diagram.resolveUpstream(node) }
							diagram.place(node, upstream)
						}
					}
				}

				// Park new blocks off-canvas until existing cards are measured,
				// so the first paint is not (0, 0) and occupancy can use painted heights.
				for (request in pendingPlace) {
					val node = diagram.findNode(request.jobId) ?: continue
					node.pos = Node.Pos(-10_000.0, -10_000.0)
				}

				if (project.canWrite()) {
					// save the node positions after drag'n'drop operations
					diagram.onDragged = { moved ->
						AppScope.launch {

							// save the new position on the server
							Services.projects.positionJobs(moved.map {
								JobPosition(
									it.node.jobId,
									it.newPos.x,
									it.newPos.y
								)
							})

							// update the job data locally too
							for (m in moved) {
								m.node.baseJob.common.x = m.newPos.x
								m.node.baseJob.common.y = m.newPos.y
							}
						}
						Unit
					}
				}

				// Existing cards must be measured before auto-place: placeholder
				// siblings are shorter than a full thumbnail card, and that gap
				// is where a new child should go.
				val existingModels = diagram.nodes()
					.filter { it.jobId !in pendingJobIds }
					.map { it.model }
					.toList()

				// arriving from a block page's Jobs panel: zoom onto that block instead of the whole graph
				val graphJobId = consumePendingGraphJobId()

				fun revealDiagram() {
					diagramWrapper.removeCssClass("diagram-pending-fit")
				}

				fun afterExistingSized() {
					try {
						placePending()
						diagram.nodes()
							.toList()
							.map { it.model }
							.allSized {
								try {
									val graphNode = graphJobId?.let { diagram.findNode(it) }
									val placed = pendingPlace.mapNotNull { diagram.findNode(it.jobId) }
									if (graphNode == null && placed.isNotEmpty()) {
										// back from creating a block elsewhere: select it and show it
										// at a readable zoom, not the whole project
										diagram.focusNewNodes(placed, animate = false)
									} else {
										// fit first either way, so a reveal animates in from the whole graph
										diagram.zoomOutToFitNodes()
										graphNode?.let { showBlockInGraph(it) }
									}
								} finally {
									revealDiagram()
								}
							}
					} catch (t: Throwable) {
						revealDiagram()
						throw t
					}
				}

				fitScheduled = true
				existingModels.allSized { afterExistingSized() }

			} finally {
				if (!fitScheduled) {
					diagramWrapper.removeCssClass("diagram-pending-fit")
				}
				// Release the realtime handler even if the load failed, so a failed load
				// can't leave it waiting on nodes that will never arrive.
				driver.markJobsReady()
			}

			driver.showActiveSecondaryView()
			// KVision 4.5 CallAgents cannot overlap requests. Wait for getArgs()
			// before getJob() so they never share a service in flight.
			driver.refreshMissingRequiredArgsNow()
			loadDisplayCounts(diagram)
			driver.refreshCountViews()
		}
	}

	override fun close() {

		findShortcutCleanup?.invoke()
		findShortcutCleanup = null

		diagramDriver?.detachJobsPanel()
		diagramDriver = null

		BlockArgsForm.closeCurrent()
		BlockArgsForm.onBlockActionsVisibilityChange = null
		BlockArgsForm.onSaveAndRun = null
		BlockArgsForm.area = null

		// close the realtime connection, if any
		// this will cancel the coroutine hosting the connection by throwing a CancellationException
		connector?.disconnect()
	}

	inner class DiagramDriver(
		val viewport: Viewport,
		val diagram: Diagram,
		val panelRight: Container,
		val panelBottom: Container,
		val logArea: Container
	) {

		private val stackPanel = panelRight.stackPanel(activateLast = false).apply {
			addCssClass("project-jobs-panel-mount")
		}
		// The stack shows one child. Progress belongs inside the jobs panel, not as
		// another page, or the Jobs and Run tabs are the hidden page.
		private val jobsMonitorElem = Div(classes = setOf("jobs-monitor")).also { stackPanel.add(it) }
		private val jobsMonitor = JobsMonitor(
			panelBottom,
			project,
			elem = jobsMonitorElem,
			getJobs = { diagram.nodes().map { it.baseJob } },
			area = logArea,
			linkBlockNames = true,
		).also {
			it.onRunTabActivated = { activateRunTab() }
		}
		// After the Jobs and Run tabs, so the bar sits at the bottom of the panel.
		private val transfersMonitor = TransfersMonitor(panelBottom, logArea) { transfer ->
			transfer.userId == project.owner.id && transfer.projectId == project.projectId
		}.also { jobsMonitorElem.add(it) }
		/** Installed by the project view, so Jobs-panel block names can act on the graph. */
		var blockGraphActions: ((String) -> List<RowActionsMenu.Item>)? = null
			set(value) {
				field = value
				jobsMonitor.blockNameGraphActions = value
			}

		/** Installed by the project view: switch to the graph and glide onto the block. */
		var onFocusBlockInGraph: ((String) -> Unit)? = null

		/** Installed by the project view: switch to the graph and pulse the block where it sits. */
		var onRevealBlockInGraph: ((String) -> Unit)? = null
		private val blocksByConfigId = HashMap<String,Block>()
		/** Tracks the most recent run timestamp for each job */
		private val lastRunTimestampByJobId = HashMap<String,Long>()
		private var contextMenuBuildJob: Job? = null
		private var contextMenuBuildToken = 0
		private var useDataPopup: Window? = null
		private var closeUseDataPopup: (() -> Unit)? = null
		private var useDataPopupSource: UseDataPopupSource? = null
		private var importDataModal: Modal? = null
		private var importWorkflowModal: Modal? = null

		fun invalidateImportWorkflowsCache() {
			WorkflowCatalog.invalidate()
			WorkflowCatalog.prefetch()
		}
		private var runPanelGeneration = 0
		/** Content fingerprint of the last successfully built Run panel; skip rebuild when unchanged. */
		private var runPanelBuiltKey: String? = null
		/**
		 * Completes once the diagram's nodes exist.
		 * The realtime connection is opened in parallel with the job load, so status updates
		 * can arrive before there are any nodes to apply them to.
		 */
		private val jobsReady = CompletableDeferred<Unit>()

		private val projectJobsReady: Boolean get() =
			jobsReady.isCompleted

		private var tableViewDirty = true
		private var galleryViewDirty = true

		init {
			jobsMonitor.setRunTabEnabled(BlockArgsForm.currentHost == null)

			BlockArgsForm.onBlockActionsVisibilityChange = { visible ->
				jobsMonitor.setRunTabEnabled(visible)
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

			stackPanel.visible = true
			makeJobsPanelResizable(panelRight)
		}

		fun detachJobsPanel() {
			cancelJobsPanelSync()
			stackPanel.visible = false
		}

		private var jobsPanelFilterTimer: Int? = null

		/**
		 * Run [sync] after this click returns, so the selection highlight can paint before
		 * the Jobs panel filters. A newer selection cancels the pending sync.
		 */
		fun scheduleJobsPanelSync(sync: () -> Unit) {
			jobsPanelFilterTimer?.let { kotlinx.browser.window.clearTimeout(it) }
			jobsPanelFilterTimer = kotlinx.browser.window.setTimeout({
				jobsPanelFilterTimer = null
				sync()
			}, 0)
		}

		private fun cancelJobsPanelSync() {
			jobsPanelFilterTimer?.let { kotlinx.browser.window.clearTimeout(it) }
			jobsPanelFilterTimer = null
		}

		/** Clears the per-block filter applied when a list/gallery block is selected. */
		fun clearJobsPanelJobFilter() {
			cancelJobsPanelSync()
			jobsMonitor.filterByJobs(null)
		}

		fun syncJobsPanelToDiagramSelection() {
			cancelJobsPanelSync()
			val ids = HashSet<String>()
			var total = 0
			for (node in diagram.nodes()) {
				total++
				if (node.selected) {
					ids.add(node.jobId)
				}
			}
			if (ids.isEmpty() || (total > 0 && ids.size >= total)) {
				jobsMonitor.filterByJobs(null)
			} else {
				jobsMonitor.filterByJobs(ids)
			}
		}

		fun syncJobsPanelToTableSelection() {
			cancelJobsPanelSync()
			jobsMonitor.filterByJob(blocksTable?.selectedJobId)
		}

		fun syncJobsPanelToGallerySelection() {
			cancelJobsPanelSync()
			jobsMonitor.filterByJob(blocksCardView?.selectedNode?.jobId)
		}

		fun init(msg: RealTimeS2C.ProjectStatus) {

			// import the blocks
			for (block in msg.blocks) {
				blocksByConfigId[block.blockId] = block
			}

			diagram.batch {
				for (run in msg.recentRuns) {
					for (job in run.jobs) {
						val existingTimestamp = lastRunTimestampByJobId[job.jobId]
						if (existingTimestamp == null || run.timestamp > existingTimestamp) {
							lastRunTimestampByJobId[job.jobId] = run.timestamp
						}
					}
				}
			}

			jobsMonitor.init(msg)
			syncBlockStatusesFromJobsMonitor()

			// Update the visible list/gallery, if any
			refreshAllViews()
		}

		/** Keep graph/list/gallery glyphs on the same status the Jobs tab shows. */
		private fun syncBlockStatusesFromJobsMonitor() {
			diagram.batch {
				for (node in diagram.nodes()) {
					node.status = BlockRunState.nodeStatusFromRunStatus(
						jobsMonitor.latestStatusForJob(node.jobId),
						node.baseJob,
					)
				}
			}
		}

		private fun projectViewTab(): Int =
			Storage.projectViewTabIndex ?: 0

		fun markJobsReady() {
			jobsReady.complete(Unit)
		}

		/** Waits for the diagram nodes, so realtime status never lands on an empty diagram. */
		suspend fun awaitJobsReady() {
			jobsReady.await()
		}

		/** Repaint list/gallery metadata after lazy filesystem counts arrive. */
		fun refreshCountViews() {
			refreshSecondaryViews()
		}

		fun showActiveSecondaryView() {
			when (projectViewTab()) {
				1 -> ensureBlocksTable()
				2 -> ensureBlocksCardView()
			}
		}

		fun ensureBlocksTable() {
			if (!projectJobsReady) {
				return
			}
			if (blocksTable == null || tableViewDirty) {
				refreshBlocksTable()
				tableViewDirty = false
			} else {
				blocksTable?.syncFromStorage()
			}
		}

		fun ensureBlocksCardView() {
			if (!projectJobsReady) {
				return
			}
			if (blocksCardView == null || galleryViewDirty) {
				refreshBlocksCardView()
				galleryViewDirty = false
			} else {
				blocksCardView?.syncFromStorage()
			}
		}

		fun showBlockNotes(jobIds: Set<String>) {
			if (jobIds.isEmpty()) {
				return
			}
			diagram.batch {
				for (node in diagram.nodes()) {
					if (node.jobId in jobIds) {
						node.hasNotes = true
					}
				}
			}
			refreshSecondaryViews()
		}

		fun refreshAllViews(includeRunPanel: Boolean = false) {
			refreshSecondaryViews()
			if (includeRunPanel) {
				refreshRunPanelIfActive()
			}
			refreshMissingRequiredArgs()
		}

		fun refreshMissingRequiredArgs() {
			AppScope.launch {
				refreshMissingRequiredArgsNow()
			}
		}

		/**
		 * Re-checks which blocks are missing required parameters, and repaints the list or
		 * gallery if any of them changed. The graph repaints itself node by node.
		 *
		 * Same-type blocks share one KVision service; [ServerVal] single-flights the schema
		 * fetch so those parallel checks do not collide.
		 */
		suspend fun refreshMissingRequiredArgsNow() {
			val nodes = diagram.nodes().toList()
			if (nodes.isEmpty()) {
				return
			}
			val changed = coroutineScope {
				nodes
					.map { node -> async { node.refreshMissingRequiredArgs() } }
					.awaitAll()
			}
			if (!changed.any { it }) {
				return
			}
			diagram.batch {
				for ((i, node) in nodes.withIndex()) {
					if (changed[i]) {
						node.renderButtons()
					}
				}
			}
			refreshSecondaryViews()
		}

		private fun refreshSecondaryViews() {
			when (projectViewTab()) {
				1 -> {
					if (projectJobsReady) {
						refreshBlocksTable()
						tableViewDirty = false
					}
					galleryViewDirty = true
				}
				2 -> {
					if (projectJobsReady) {
						if (blocksCardView == null) {
							refreshBlocksCardView()
						} else {
							blocksCardView?.setNodes(diagram.nodes().toList())
						}
						galleryViewDirty = false
					}
					tableViewDirty = true
				}
				else -> {
					tableViewDirty = true
					galleryViewDirty = true
				}
			}
		}

		private fun refreshRunPanelIfActive() {
			// Invalidate cache so the next activation (or this one, if visible) rebuilds.
			runPanelBuiltKey = null
			if (jobsMonitor.isRunTabActive()) {
				activateRunTab()
			}
		}

		/** Refreshes the blocks table with current node data */
		fun refreshBlocksTable() {
			val stageContainer = tableStageContainer ?: return

			// Build BlockRow objects for each node
			val rows = diagram.nodes().map { node ->
				val job = node.baseJob
				val urlFragment = node.config.clientInfo.urlFragment

				val thumbnailUrls = BlocksCardView.thumbnailUrlsFor(job)
				BlockRow(
					jobId = job.jobId,
					blockNumber = job.common.jobNumber?.toString(),
					blockName = job.name,
					numberedName = job.numberedName,
					typeName = node.config.name,
					typeIconClass = node.type.iconClass,
					lastRunTimestamp = lastRunTimestampByJobId[job.jobId],
					status = node.status,
					blockPath = BlockPaths.path(project, job.jobId),
					filesystemPath = job.common.path,
					thumbnailUrls = thumbnailUrls,
					node = node,
				)
			}.sortedWith(compareBy<BlockRow> { it.blockNumber?.toIntOrNull() ?: Int.MAX_VALUE }.thenBy { it.blockName })

			// Clear and recreate the table inside the stage-container (same structure as diagram)
			stageContainer.removeAll()
			blocksTable = BlocksTable(
				project,
				rows,
				onRename = { jobId, currentName ->
					val node = diagram.findNode(jobId) ?: return@BlocksTable
					val win = Modal(
						caption = "Rename",
						escape = true,
						closeButton = true,
						classes = setOf("dashboard-popup")
					)
					val nameText = TextInput(value = currentName)
					win.add(nameText)
					val renameButton = Button("Rename")
					win.addButton(renameButton)
					fun submit() {
						val name = nameText.value ?: return
						win.hide()
						AppScope.launch {
							node.baseJob = JobData.deserialize(Services.projects.renameJob(node.jobId, name))
							diagram.update()
							refreshAllViews()
						}
					}
					renameButton.onClick { submit() }
					nameText.onEnter { submit() }
					win.show()
				},
				onCopy = { jobId ->
					diagram.findNode(jobId)?.onCopyClick?.invoke()
				},
				onEdit = { jobId ->
					diagram.findNode(jobId)?.let { node ->
						BlockPaths.go(node.project, node.baseJob.jobId, BlockPageTab.Parameters)
					}
				},
				onErase = { jobId ->
					diagram.findNode(jobId)?.onDeleteFilesClick?.invoke()
				},
				onDelete = { jobId ->
					diagram.findNode(jobId)?.onDeleteClick?.invoke()
				},
				onRun = { jobId ->
					AppScope.launch {
						try {
							runProjectJobs(project, listOf(jobId))
						} catch (t: Throwable) {
							Toast.error(t.message ?: "(Unknown error)")
						}
					}
				},
				onRevealInGraph = { jobId ->
					onRevealBlockInGraph?.invoke(jobId)
				},
				onFocusInGraph = { jobId ->
					onFocusBlockInGraph?.invoke(jobId)
				},
				onAddBlock = { inConfig, outNode, outData, inData ->
					createBlock(inConfig, outNode, outData, inData)
				},
				onAddWorkflow = { workflow, outNode, outData, _ ->
					importAttachedWorkflow(workflow, outNode, outData)
				},
				onSelectionChanged = { row ->
					loadBlockSelectionMeta(
						jobId = row?.jobId,
						onClear = { blocksTable?.clearSelectionMeta() },
						onCalculating = { blocksTable?.showSelectionSizeCalculating() },
						onResult = { _, sizeBytes ->
							blocksTable?.setSelectionSize(sizeBytes)
						},
					)
					scheduleJobsPanelSync { syncJobsPanelToTableSelection() }
				},
			)
			stageContainer.add(blocksTable!!)
		}

		fun refreshBlocksCardView() {
			val stageContainer = cardStageContainer ?: return

			val cardView = BlocksCardView(
				project,
				getLastRunTimestamp = { lastRunTimestampByJobId[it] },
				onRename = { jobId, currentName ->
					val node = diagram.findNode(jobId) ?: return@BlocksCardView
					val win = Modal(
						caption = "Rename",
						escape = true,
						closeButton = true,
						classes = setOf("dashboard-popup")
					)
					val nameText = TextInput(value = currentName)
					win.add(nameText)
					val renameButton = Button("Rename")
					win.addButton(renameButton)
					fun submit() {
						val name = nameText.value ?: return
						win.hide()
						AppScope.launch {
							node.baseJob = JobData.deserialize(Services.projects.renameJob(node.jobId, name))
							diagram.update()
							refreshAllViews()
						}
					}
					renameButton.onClick { submit() }
					nameText.onEnter { submit() }
					win.show()
				},
				onCopy = { jobId ->
					diagram.findNode(jobId)?.onCopyClick?.invoke()
				},
				onEdit = { jobId ->
					diagram.findNode(jobId)?.let { node ->
						BlockPaths.go(node.project, node.baseJob.jobId, BlockPageTab.Parameters)
					}
				},
				onErase = { jobId ->
					diagram.findNode(jobId)?.onDeleteFilesClick?.invoke()
				},
				onDelete = { jobId ->
					diagram.findNode(jobId)?.onDeleteClick?.invoke()
				},
				onRun = { jobId ->
					AppScope.launch {
						try {
							runProjectJobs(project, listOf(jobId))
						} catch (t: Throwable) {
							Toast.error(t.message ?: "(Unknown error)")
						}
					}
				},
				onRevealInGraph = { jobId ->
					onRevealBlockInGraph?.invoke(jobId)
				},
				onFocusInGraph = { jobId ->
					onFocusBlockInGraph?.invoke(jobId)
				},
				onAddBlock = { inConfig, outNode, outData, inData ->
					createBlock(inConfig, outNode, outData, inData)
				},
				onAddWorkflow = { workflow, outNode, outData, _ ->
					importAttachedWorkflow(workflow, outNode, outData)
				}
			)
			cardView.setNodes(diagram.nodes().toList())
			cardView.onSelectionChanged = { node ->
				loadBlockSelectionMeta(
					jobId = node?.jobId,
					onClear = { cardView.clearSelectionMeta() },
					onCalculating = { cardView.showSelectionSizeCalculating() },
					onResult = { modifiedMs, sizeBytes ->
						cardView.setSelectionSize(sizeBytes)
						if (node != null) {
							cardView.setSelectedCardModified(node.jobId, modifiedMs)
						}
					},
				)
				scheduleJobsPanelSync { syncJobsPanelToGallerySelection() }
			}

			stageContainer.removeAll()
			blocksCardView = cardView
			stageContainer.add(cardView)
		}

		private fun loadBlockSelectionMeta(
			jobId: String?,
			onClear: () -> Unit,
			onCalculating: () -> Unit,
			onResult: (modifiedMs: Long?, sizeBytes: Long?) -> Unit,
		) {
			contextMenuBuildJob?.cancel()
			val token = ++contextMenuBuildToken

			if (jobId == null) {
				onClear()
				return
			}

			onCalculating()

			contextMenuBuildJob = AppScope.launch {
				val info = try {
					Services.projects.getJobInfo(jobId)
				} catch (t: Throwable) {
					null
				}

				if (token != contextMenuBuildToken) {
					return@launch
				}

				onResult(info?.createdMs, info?.sizeBytes)
			}
		}

		fun wireEvents(node: Node) {

			if (project.canWrite()) {
				// generic events
				node.onOutPortClick = { data ->
					showUseDataPopup(node, data)
				}
				node.onDeleteClick = {
					showDeleteForm(listOf(node))
				}
			}

			node.onEdited = {
				diagram.batch {
					for (n in node.getDownstreamNodesIteratively()) {
						n.renderButtons()
					}
				}
				refreshMissingRequiredArgs()
			}

			node.onShowLatestLogClick = e@{
				AppScope.launch {
					val runId = try {
						Services.projects.latestRunId(node.jobId)
					} catch (err: dynamic) {
						Toast.error("No logs available for this block.")
						return@launch
					}
					jobsMonitor.highlightJobRun(runId.toInt(), node.jobId)
				}
			}

			if (project.canWrite()) {

				// allow copying all nodes
				node.onCopyClick = f@{

					// first, find our upstream node, if we need one
					val upstream: Node.Upstream? =
						if (node.config.inputs.isNotEmpty()) {
							node.getUpstreams()
								.firstOrNull()
								?: return@f
						} else {
							null
						}

					if (upstream != null) {
						copyBlockOnProject(
							inConfig = node.config,
							copyFrom = node,
							outNode = upstream.node,
							outData = upstream.outData,
							inData = upstream.inData,
						)
					} else {
						copyBlockOnProject(
							inConfig = node.config,
							copyFrom = node,
						)
					}
				}

				node.onMakeRunnableClick = {
					node.wipe(false)
				}

				node.onMakeUpToDateClick = {
					setNodeUpToDate(node)
				}

				node.onDeleteFilesClick = {
					val downstream = node.getDownstreamNodesIteratively()
					val win = Modal(
						caption = "Delete block files and data?",
						escape = true,
						closeButton = true,
						classes = setOf("dashboard-popup")
					)
					win.div("Are you sure you want to delete all of the files and data for the block:")
					win.unorderedList {
						element(node.baseJob.numberedName)
					}
					win.div(classes = setOf("spaced")) {
						content = (
							"The block itself and its configuration will not be deleted."
						)
					}
					val includeDownstreamCheck = LabeledToggle(
						value = false,
						label = "Apply to this block and all blocks downstream",
					).apply {
						visible = downstream.isNotEmpty()
					}

					win.add(includeDownstreamCheck)
					if (downstream.isNotEmpty()) {
						val downstreamSection = Div(classes = setOf("spaced")).apply {
							visible = false
							div {
								content = "Downstream blocks that would be included:"
							}
							unorderedList {
								for (n in downstream) {
									element(n.baseJob.numberedName)
								}
							}
						}
						win.add(downstreamSection)
						includeDownstreamCheck.onEvent {
							change = { downstreamSection.visible = includeDownstreamCheck.value }
						}
					}
					win.addButton(Button("Cancel").onClick { win.hide() })
					win.addButton(Button("Delete").onClick {
						win.hide()
						val nodesToWipe = if (includeDownstreamCheck.value && downstream.isNotEmpty()) {
							listOf(node) + downstream
						} else {
							listOf(node)
						}
						wipeNodes(nodesToWipe, true)
					})
					win.show()
				}
			}
		}

		private fun Node.wipe(deleteFilesAndData: Boolean) {
			wipeNodes(listOf(this), deleteFilesAndData)
		}

		private fun setNodeUpToDate(node: Node) {
			AppScope.launch {
				val newJob = try {
					Services.projects.setJobUpToDate(node.jobId)
						.let { JobData.deserialize(it) }
				} catch (t: Throwable) {
					Toast.error("Failed to set block up to date: ${t.message ?: "(unknown error)"}")
					return@launch
				}
				node.baseJob = newJob
				if (node.status == Node.Status.Changed && !node.baseJob.isChanged()) {
					node.status = Node.Status.Ended
				}
				node.renderButtons()
				diagram.update()
				refreshRunPanelIfActive()
			}
		}

		private fun wipeNodes(nodes: List<Node>, deleteFilesAndData: Boolean) {
			AppScope.launch e@{
				val progress = if (deleteFilesAndData) {
					try {
						val projectLabel = project.projectNumber?.let { "P$it" } ?: "P??"
						WipeFilesProgressDialog(projectLabel, nodes.size)
					} catch (t: Throwable) {
						t.reportError()
						null
					}
				} else {
					null
				}

				// Let the browser paint the progress toast before the (possibly long) RPC.
				if (progress != null) {
					delay(50)
				}

				try {
					for ((index, n) in nodes.withIndex()) {
						progress?.showCurrent(index, n.baseJob.shortNumberedName)
						val wipeResult = try {
							Services.projects.wipeJob(n.jobId, deleteFilesAndData)
						} catch (t: Throwable) {
							Toast.error(
								"Failed to wipe job: ${t.message ?: "(unknown error)"}",
								options = if (deleteFilesAndData) bottomLeftToastOptions else null,
							)
							return@e
						}
						val newJob = JobData.deserialize(wipeResult.job)

						if (deleteFilesAndData) {
							n.refreshImagesOnNextJobUpdate = true
						}
						n.baseJob = newJob
						if (deleteFilesAndData) {
							n.status = Node.Status.Changed
						}
						n.renderButtons()
						progress?.showCompleted(index + 1)

						val trashName = wipeResult.wipeTrashName
						if (deleteFilesAndData && trashName != null) {
							progress?.showCleanup(n.baseJob.shortNumberedName)
							waitForWipeTrashGone(n.jobId, trashName)
						}
					}
					diagram.update()
					refreshRunPanelIfActive()
					if (deleteFilesAndData) {
						val blockLabel = if (nodes.size == 1) "The block is" else "The blocks are"
						Toast.success(
							"Files and data deleted. $blockLabel now runnable.",
							options = bottomLeftToastOptions,
						)
					}
				} finally {
					progress?.close()
				}
			}
		}

		private fun dismissImportDataModal() {
			val win = importDataModal ?: return
			importDataModal = null
			win.hide()
		}

		private fun dismissImportWorkflowModal() {
			val win = importWorkflowModal ?: return
			importWorkflowModal = null
			win.hide()
		}

		private fun closeRunPanel() {
			runPanelGeneration++
			runPanelBuiltKey = null
			jobsMonitor.onJobFilterChanged = null
			jobsMonitor.closeRunPanel()
		}

		/** Stable key for the runnable set so tab switches can reuse an already-built panel. */
		private fun runPanelContentKey(nodes: List<Node>): String =
			nodes.asSequence()
				.sortedBy { it.jobId }
				.joinToString("\u0001") { node ->
					buildString {
						append(node.jobId)
						append('\u0002')
						append(node.status.name)
						append('\u0002')
						append(node.baseJob.common.stale)
						append('\u0002')
						append(node.baseJob.isChanged())
						append('\u0002')
						append(node.newestArgValues() ?: "")
					}
				}

		private fun activateRunTab() {
			val nodes = diagram.nodes().filter { BlockRunState.isRunnableForRunPanel(it) }
			val key = runPanelContentKey(nodes)
			if (key == runPanelBuiltKey) {
				return
			}
			if (nodes.isEmpty()) {
				showRunPanelEmpty(key)
				return
			}
			showRunPanel(nodes, key)
		}

		private fun showRunPanelEmpty(contentKey: String) {
			runPanelGeneration++
			jobsMonitor.onJobFilterChanged = null
			jobsMonitor.runFilterContainer().removeAll()
			jobsMonitor.runFooterContainer().removeAll()
			val body = jobsMonitor.runBodyContainer()
			body.removeAll()
			body.div(classes = setOf("empty", "jobs-empty-state")) {
				iconStyled("fas fa-play")
				span(
					if (project.canWrite()) {
						"No pending jobs to run"
					} else {
						"Can't run jobs, project is read-only"
					}
				)
			}
			runPanelBuiltKey = contentKey
		}

		fun showImportDataModal() {
			if (importDataModal != null) {
				dismissImportDataModal()
				return
			}
			dismissImportWorkflowModal()

			val importableNodes = NodeConfigs.nodes
				.filter { it.inputs.isEmpty() }

			val win = Modal(
				caption = "Import Data",
				escape = true,
				closeButton = true,
				classes = setOf("dashboard-popup", "import-data-popup", "use-data-popup-tabs")
			)
			importDataModal = win

			win.onEvent {
				hideBsModal = {
					if (importDataModal === win) {
						importDataModal = null
					}
				}
			}

			// Both panes stay mounted; inactive pane is display:none so height follows active content
			// (including legacy expand/collapse).
			win.importDataStableTabs(
				closePopup = { win.hide() },
				importableNodes = importableNodes
			)

			win.show()
		}

		/** Tab chrome matching [tabPanel]; both panes stay mounted, inactive uses display:none. */
		private fun Container.importDataStableTabs(
			closePopup: () -> Unit,
			importableNodes: List<NodeConfig>
		) {
			val spPane = importDataOptionsElem(
				closePopup,
				importableNodes.filter { it.type == NodeConfig.NodeType.SingleParticleRawData }
			)
			val tomoPane = importDataOptionsElem(
				closePopup,
				importableNodes.filter { it.type == NodeConfig.NodeType.TomographyRawData }
			).apply {
				addCssClass("import-data-tab-hidden")
			}

			div(classes = setOf("tabs")) {
				div {
					lateinit var spLink: Link
					lateinit var tomoLink: Link

					fun showSp() {
						spLink.addCssClass("active")
						tomoLink.removeCssClass("active")
						spPane.removeCssClass("import-data-tab-hidden")
						tomoPane.addCssClass("import-data-tab-hidden")
					}

					fun showTomo() {
						tomoLink.addCssClass("active")
						spLink.removeCssClass("active")
						tomoPane.removeCssClass("import-data-tab-hidden")
						spPane.addCssClass("import-data-tab-hidden")
					}

					unorderedList(classes = setOf("nav", "nav-tabs")) {
						element(classes = setOf("nav-item")) {
							spLink = link(
								"Single Particle",
								url = "#",
								icon = "fas fa-layer-group",
								classes = setOf("nav-link", "active")
							).onClick { e ->
								e.preventDefault()
								showSp()
							}
						}
						element(classes = setOf("nav-item")) {
							tomoLink = link(
								"Tomography",
								url = "#",
								icon = "fas fa-cubes",
								classes = setOf("nav-link")
							).onClick { e ->
								e.preventDefault()
								showTomo()
							}
						}
					}
					div(classes = setOf("import-data-tab-panes")) {
						add(spPane)
						add(tomoPane)
					}
				}
			}
		}

		private fun importWorkflowOptionsElem(
			workflows: List<WorkflowData>,
			onClose: () -> Unit,
			emptyMessage: String = "No workflows available."
		): Div {
			return Div(classes = setOf("import-data-options")).apply {
				if (workflows.isNotEmpty()) {
					workflows.forEachIndexed { i, workflow ->
						workflowImportOptionCard(workflow, i + 1) {
							onClose()
							WorkflowApply.promptThenApply(workflow, ::addWorkflow)
						}
					}
				} else {
					div(emptyMessage, classes = setOf("import-data-empty"))
				}
			}
		}

		private fun workflowSourceFilter(workflow: WorkflowData): WorkflowSourceFilter =
			when (workflow.source) {
				WorkflowSource.System -> WorkflowSourceFilter.System
				WorkflowSource.User ->
					if (workflow.owner?.id == Session.get()?.id) {
						WorkflowSourceFilter.Mine
					} else {
						WorkflowSourceFilter.Shared
					}
			}

		private fun matchesWorkflowSearch(workflow: WorkflowData, query: String): Boolean {
			if (workflow.name.contains(query, ignoreCase = true)) return true
			if (workflow.tile.contains(query, ignoreCase = true)) return true
			val description = workflow.description?.trim().orEmpty()
			return description.isNotEmpty() && description.contains(query, ignoreCase = true)
		}

		private fun Container.importWorkflowTabs(workflows: List<WorkflowData>, onClose: () -> Unit) {
			val tabsHost = Div(classes = setOf("import-workflows-tabs-host"))
			var activeTabIndex = 0
			var searchQuery: String? = null

			val systemCount = workflows.count { workflowSourceFilter(it) == WorkflowSourceFilter.System }
			val mineCount = workflows.count { workflowSourceFilter(it) == WorkflowSourceFilter.Mine }
			val sharedCount = workflows.count { workflowSourceFilter(it) == WorkflowSourceFilter.Shared }

			val systemPill = TogglePill(
				value = true,
				label = "System ($systemCount)",
				title = "Show system workflows",
				classes = setOf("toggle-pill", "import-workflow-source-pill")
			)
			val minePill = TogglePill(
				value = true,
				label = "Mine ($mineCount)",
				title = "Show workflows you own",
				classes = setOf("toggle-pill", "import-workflow-source-pill")
			)
			val sharedPill = TogglePill(
				value = true,
				label = "Shared ($sharedCount)",
				title = "Show workflows shared with you",
				classes = setOf("toggle-pill", "import-workflow-source-pill")
			)

			fun rebuildTabs() {
				tabsHost.removeAll()
				val trimmed = searchQuery?.trim().orEmpty()
				val allowedSources = buildSet {
					if (systemPill.value) add(WorkflowSourceFilter.System)
					if (minePill.value) add(WorkflowSourceFilter.Mine)
					if (sharedPill.value) add(WorkflowSourceFilter.Shared)
				}
				// Source pills first, then search across that subset.
				val filtered = workflows.filter { workflow ->
					workflowSourceFilter(workflow) in allowedSources
						&& (trimmed.isEmpty() || matchesWorkflowSearch(workflow, trimmed))
				}
				val emptyMessage = when {
					allowedSources.isEmpty() -> "Select System, Mine, or Shared to see workflows."
					trimmed.isNotEmpty() -> "No workflows match your search."
					else -> "No workflows available."
				}

				val sprWorkflows = filtered.filter { it.type == WorkflowType.SingleParticle }
				val tomoWorkflows = filtered.filter { it.type == WorkflowType.Tomography }
				val testWorkflows = filtered.filter { it.type == WorkflowType.Tests }
				val tabCounts = listOf(
					sprWorkflows.size,
					tomoWorkflows.size,
					testWorkflows.size
				)

				val panel = tabsHost.tabPanel(classes = setOf("tabs")) {
					addTab(
						"${WorkflowType.SingleParticle.displayName} (${sprWorkflows.size})",
						importWorkflowOptionsElem(sprWorkflows, onClose, emptyMessage),
						"fas fa-layer-group"
					)
					addTab(
						"${WorkflowType.Tomography.displayName} (${tomoWorkflows.size})",
						importWorkflowOptionsElem(tomoWorkflows, onClose, emptyMessage),
						"fas fa-cubes"
					)
					addTab(
						"${WorkflowType.Tests.displayName} (${testWorkflows.size})",
						importWorkflowOptionsElem(testWorkflows, onClose, emptyMessage),
						"fas fa-flask"
					)
				}

				// Keep the current tab when it still has hits; otherwise jump to the first tab with results.
				val preferredIndex = when {
					tabCounts.getOrElse(activeTabIndex) { 0 } > 0 -> activeTabIndex
					else -> tabCounts.indexOfFirst { it > 0 }.takeIf { it >= 0 } ?: 0
				}
				panel.activeIndex = preferredIndex
				activeTabIndex = preferredIndex
				panel.onEvent {
					tabChange = {
						activeTabIndex = panel.activeIndex
					}
				}
			}

			div(classes = setOf("import-workflows-toolbar")) {
				div(classes = setOf("import-workflows-search", "search-box-container")) {
					val searchBox = TextInput(classes = setOf("search-box")).apply {
						placeholder = "Search all workflows…"
					}
					add(searchBox)
					iconStyled("fas fa-search", classes = setOf("search-box-icon"))
					searchBox.onEvent {
						input = {
							searchQuery = searchBox.value
							rebuildTabs()
						}
					}
				}
				div(classes = setOf("import-workflows-source-filters")) {
					add(systemPill)
					add(minePill)
					add(sharedPill)
				}
			}

			systemPill.onChange = { rebuildTabs() }
			minePill.onChange = { rebuildTabs() }
			sharedPill.onChange = { rebuildTabs() }

			add(tabsHost)
			rebuildTabs()
		}

		fun showImportWorkflowModal() {
			if (importWorkflowModal != null) {
				dismissImportWorkflowModal()
				return
			}
			dismissImportDataModal()

			val win = Modal(
				caption = "Import Workflow",
				escape = true,
				closeButton = true,
				classes = setOf("dashboard-popup", "import-workflows-popup", "use-data-popup-tabs")
			)
			importWorkflowModal = win

			val closeModal: () -> Unit = {
				win.hide()
			}

			win.onEvent {
				hideBsModal = {
					if (importWorkflowModal === win) {
						importWorkflowModal = null
					}
				}
			}

			when {
				WorkflowCatalog.peek() != null ->
					win.importWorkflowTabs(WorkflowCatalog.peek()!!.standalone(), closeModal)
				else -> {
					val loading = win.loading("Loading workflows ...")
					AppScope.launch {
						val workflows = try {
							WorkflowCatalog.get()
						} catch (t: Throwable) {
							if (importWorkflowModal === win) {
								win.remove(loading)
								win.errorMessage(t)
							}
							return@launch
						}

						if (importWorkflowModal === win) {
							win.remove(loading)
							win.importWorkflowTabs(workflows.standalone(), closeModal)
						}
					}
				}
			}

			win.show()
		}

		private fun importDataOptionsElem(closePopup: () -> Unit, nodeConfigs: List<NodeConfig>): Div {
			val legacyNodes = nodeConfigs.filter { it.status == NodeConfig.NodeStatus.Legacy }
			val regularNodes = nodeConfigs.filter { it.status != NodeConfig.NodeStatus.Legacy }

			return Div(classes = setOf("import-data-options")).apply {
				if (nodeConfigs.isEmpty()) {
					div("No import options available.", classes = setOf("import-data-empty"))
				} else {
					fun showOptions(container: Container, nodes: List<NodeConfig>) {
						for (node in nodes) {
							container.importDataOptionCard(node, node.enabled) {
								closePopup()
								createBlock(node)
							}
						}
					}

					showOptions(this, regularNodes)

					if (legacyNodes.isNotEmpty()) {
						val legacyDisclosure = disclosure(
							label = {
								div(classes = setOf("import-legacy-label-row")) {
									iconStyled("fas fa-archive", classes = setOf("import-legacy-label-icon"))
									span("Legacy import options", classes = setOf("import-legacy-label"))
									span(legacyNodes.size.toString(), classes = setOf("import-legacy-count"))
								}
							},
							disclosed = {
								showOptions(this, legacyNodes)
							}
						)
						legacyDisclosure.addCssClass("import-legacy-disclosure")
						legacyDisclosure.open = false
					}
				}
			}
		}

		private fun addSourceNode(node: Node) {
			addCreatedBlockToDiagram(node)
		}

		private fun importAttachedWorkflow(
			workflow: WorkflowData,
			attachFrom: Node,
			attachOutData: NodeConfig.Data,
		) {
			WorkflowApply.promptThenApply(workflow) { wf, args ->
				addWorkflow(wf, args, attachFrom, attachOutData)
			}
		}

		private fun addWorkflow(
			workflow: WorkflowData,
			askArgValues: ArgValuesToml,
			attachFrom: Node? = null,
			attachOutData: NodeConfig.Data? = null,
		) = AppScope.launch {
			diagram.beginUpdate()
			try {
				val result = try {
					WorkflowApply.apply(
						workflow = workflow,
						askArgValues = askArgValues,
						project = project,
						viewport = viewport,
						diagram = diagram,
						wireEvents = ::wireEvents,
						attachFrom = attachFrom,
						attachOutData = attachOutData,
					)
				} catch (t: Throwable) {
					console.error("Workflow import failed", t)
					Toast.error("Could not import the workflow: ${t.message ?: t::class.simpleName ?: "(unknown error)"}")
					return@launch
				}

				// Standalone imports sit below the graph; continuation fragments
				// sit to the right of the block they attach to.
				diagram.placeNewSet(
					result.created,
					downstreamOf = attachFrom,
					root = result.attachedRoot,
				)

				// select all newly created workflow blocks (same as copy-selected) and show them
				diagram.focusNewNodes(result.created)
			} finally {
				diagram.endUpdate()
			}

			refreshAllViews(includeRunPanel = true)
		}

		private fun useDataOptionsElem(
			closePopup: () -> Unit,
			sourceNode: Node,
			sourceData: NodeConfig.Data,
			rows: List<Pair<NodeConfig, NodeConfig.Data>>,
			query: String = "",
			emptyMessage: String = "No blocks available.",
		): Div = Div(classes = setOf("use-data-popup", "import-data-options")).apply {
			val matching = rows.filter { (cfg, _) -> matchesUseDataSearch(cfg, query) }
			if (matching.isEmpty()) {
				div(emptyMessage, classes = setOf("import-data-empty"))
			} else {
				val groups = BlockStage.group(matching, { (cfg, _) -> cfg.blockStage() }) { (cfg, _) -> cfg.name }
				for ((stage, group) in groups) {
					div(stage.displayName, classes = setOf("use-data-stage-header"))
					for ((usingNode, input) in group) {
						useDataOptionCard(
							node = usingNode,
							description = blocksByConfigId[usingNode.configId]?.description,
							enabled = usingNode.enabled
						) {
							closePopup()
							createBlock(usingNode, sourceNode, sourceData, input)
						}
					}
				}
			}
		}

		/** Every word of [query] must appear in the block's name, stage or description. */
		private fun matchesUseDataSearch(config: NodeConfig, query: String): Boolean {
			val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
			if (words.isEmpty()) return true
			val haystack = listOfNotNull(
				config.name,
				config.blockStage().displayName,
				blocksByConfigId[config.configId]?.description,
			).joinToString(" ")
			return words.all { haystack.contains(it, ignoreCase = true) }
		}

		private fun matchesAttachableWorkflowSearch(workflow: WorkflowData, query: String): Boolean {
			val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
			if (words.isEmpty()) return true
			val haystack = listOfNotNull(
				workflow.attachableTitle(),
				workflow.name,
				workflow.description,
			).joinToString(" ")
			return words.all { haystack.contains(it, ignoreCase = true) }
		}

		private fun useDataWorkflowOptionsElem(
			closePopup: () -> Unit,
			sourceNode: Node,
			sourceData: NodeConfig.Data,
			workflows: List<WorkflowData>,
			query: String = "",
		): Div = Div(classes = setOf("use-data-popup", "import-data-options")).apply {
			if (workflows.isEmpty()) {
				div("No workflows available.", classes = setOf("import-data-empty"))
			} else if (workflows.none { matchesAttachableWorkflowSearch(it, query) }) {
				div("No workflows match your search.", classes = setOf("import-data-empty"))
			} else {
				workflows.forEachIndexed { i, workflow ->
					// keep each workflow's number, so it does not change while searching
					if (!matchesAttachableWorkflowSearch(workflow, query)) return@forEachIndexed
					attachableWorkflowOptionCard(workflow, i + 1) {
						closePopup()
						importAttachedWorkflow(workflow, sourceNode, sourceData)
					}
				}
			}
		}

		/** Place the use-data popup just to the right of the block, aligned with the clicked output row. */
		private fun useDataPopupPosition(node: Node, outData: NodeConfig.Data): Pair<Int, Int> {
			val margin = 8
			val nodeBox = node.model.getBoundingBox()
			val nodeOriginX = nodeBox.getTopLeft().x.toDouble()
			val nodeOriginY = nodeBox.getTopLeft().y.toDouble()

			val nodeElem = node.getHTMLElement()
			val contentElem = nodeElem?.querySelector("div.content") as? org.w3c.dom.HTMLElement
			if (nodeElem != null && nodeElem.offsetWidth > 0) {
				val scale = nodeBox.getWidth().toDouble() / nodeElem.offsetWidth.toDouble()

				val x = if (contentElem != null) {
					nodeOriginX + (contentElem.offsetLeft + contentElem.offsetWidth) * scale + margin
				} else {
					nodeBox.getTopRight().x.toDouble() + margin
				}

				val portRow = findOutputPortRow(nodeElem, outData)
				val y = if (portRow != null) {
					nodeOriginY + offsetTopRelativeTo(portRow, nodeElem) * scale
				} else if (contentElem != null) {
					nodeOriginY + offsetTopRelativeTo(contentElem, nodeElem) * scale
				} else {
					nodeOriginY + 24.0
				}

				return x.toInt() to y.toInt()
			}

			return (nodeBox.getTopRight().x.toInt() + margin) to (nodeOriginY + 24).toInt()
		}

		private fun findOutputPortRow(nodeElem: org.w3c.dom.HTMLElement, outData: NodeConfig.Data): org.w3c.dom.HTMLElement? {
			val ports = nodeElem.querySelectorAll("div.ports div.right-ports div.right-port")
			for (i in 0 until ports.length) {
				val row = ports.item(i) as? org.w3c.dom.HTMLElement ?: continue
				val nameDiv = row.querySelector("div.name")
				if (nameDiv?.textContent?.trim() == outData.name) {
					return row
				}
			}
			return ports.item(0) as? org.w3c.dom.HTMLElement
		}

		private fun offsetTopRelativeTo(elem: org.w3c.dom.HTMLElement, ancestor: org.w3c.dom.HTMLElement): Int {
			var y = 0
			var current: org.w3c.dom.Element? = elem
			while (current != null && current != ancestor) {
				y += (current as org.w3c.dom.HTMLElement).offsetTop
				current = current.offsetParent
			}
			return y
		}

		private fun shouldIgnoreUseDataOutsideDismiss(event: org.w3c.dom.events.Event): Boolean {
			var elem = event.target as? org.w3c.dom.Element ?: return false
			while (true) {
				if (elem.classList.contains("right-port")
					|| elem.classList.contains("out-port")
					|| elem.classList.contains("ports")
					|| elem.classList.contains("use-data-window")
					|| elem.classList.contains("use-data-popup")
					|| elem.classList.contains("use-data-popup-tabs")
					|| elem.classList.contains("use-data-option")
					|| elem.classList.contains("import-data-option")
					|| elem.classList.contains("import-data-options")
					|| elem.classList.contains("nav-tabs")
					|| elem.classList.contains("nav-link")
					|| elem.classList.contains("tab-pane")
				) {
					return true
				}
				elem = elem.parentElement ?: return false
			}
		}

		private fun showUseDataPopup(node: Node, data: NodeConfig.Data) {
			val cached = WorkflowCatalog.peek()
			if (cached == null) {
				AppScope.launch {
					runCatching { WorkflowCatalog.get() }
					showUseDataPopupReady(node, data, WorkflowCatalog.peek().orEmpty())
				}
				return
			}
			showUseDataPopupReady(node, data, cached)
		}

		private fun showUseDataPopupReady(
			node: Node,
			data: NodeConfig.Data,
			allWorkflows: List<WorkflowData>,
		) {

			val source = UseDataPopupSource(node.jobId, data.id)

			closeUseDataPopup?.invoke()
			closeUseDataPopup = null
			useDataPopup = null
			useDataPopupSource = null

			val consumerRows: List<Pair<NodeConfig, NodeConfig.Data>> =
				// Same compatibility rules as BlockActionsMenu / workflow import.
				// One row per block: train blocks can match both an exact-type input and a
				// MiLoPYP→MovieRefinement bridge input; prefer the exact type (as before).
				NodeConfigs.findOfferedConsumers(node.config, data)
					.sortedByDescending { (_, inData) -> inData.type == data.type }
					.distinctBy { it.first.id }

			val (legacyNodes, regularNodes, previewNodes) = consumerRows
				.groupBy { (cfg, _) -> cfg.status }
				.let {
					listOf(
						it[NodeConfig.NodeStatus.Legacy] ?: emptyList(),
						it[NodeConfig.NodeStatus.Regular] ?: emptyList(),
						it[NodeConfig.NodeStatus.Preview] ?: emptyList()
					)
				}

			val attachableWorkflows = allWorkflows.compatibleWith(node.config, data).map { it.first }
			val showPreviewTab = previewNodes.isNotEmpty() && (Admin.info.peek()?.debug == true)

			if (regularNodes.isEmpty()
				&& legacyNodes.isEmpty()
				&& !showPreviewTab
				&& attachableWorkflows.isEmpty()
			) {
				return
			}

			val win = diagram.window(
				isResizable = false,
				isDraggable = false
			).apply {
				node.getOutPortOrThrow(data)
				val (leftPx, topPx) = useDataPopupPosition(node, data)
				left = leftPx.px
				top = topPx.px

				addCssClass("use-data-window")

				// move the window elem onto the stage, so it inherits the spatial transforms of the node elements
				getHTMLElementOrThrow().apply {
					remove()
					diagram.stageElem.appendChild(this)
				}
			}
			useDataPopup = win
			useDataPopupSource = source
			val closePopup = win.closeOnClickOutside(
				onDismiss = {
					if (useDataPopup === win) {
						useDataPopup = null
					}
					closeUseDataPopup = null
					useDataPopupSource = null
				},
				ignoreClick = ::shouldIgnoreUseDataOutsideDismiss
			)
			closeUseDataPopup = closePopup

			win.div(classes = setOf("use-data-popup-tabs")) {
				val tabsHost = Div(classes = setOf("use-data-tabs-host"))
				var searchQuery = ""
				var activeTabIndex = 0

				fun rebuildTabs() {
					tabsHost.removeAll()
					val query = searchQuery.trim()
					val hasQuery = query.isNotEmpty()
					val emptyMessage = if (hasQuery) "No blocks match your search." else "No blocks available."
					val tabCounts = mutableListOf<Int>()
					fun countNodes(rows: List<Pair<NodeConfig, NodeConfig.Data>>) =
						rows.count { (cfg, _) -> matchesUseDataSearch(cfg, query) }

					val panel = tabsHost.tabPanel(classes = setOf("tabs")) {
						if (regularNodes.isNotEmpty() || attachableWorkflows.isEmpty()) {
							val n = countNodes(regularNodes)
							tabCounts.add(n)
							addTab(
								if (hasQuery) "Create new ($n)" else "Create new",
								useDataOptionsElem(closePopup, node, data, regularNodes, query, emptyMessage)
							)
						}
						if (attachableWorkflows.isNotEmpty()) {
							val n = attachableWorkflows.count { matchesAttachableWorkflowSearch(it, query) }
							tabCounts.add(n)
							addTab(
								if (hasQuery) "Workflows ($n)" else "Workflows",
								useDataWorkflowOptionsElem(closePopup, node, data, attachableWorkflows, query)
							)
						}
						if (legacyNodes.isNotEmpty()) {
							val n = countNodes(legacyNodes)
							tabCounts.add(n)
							addTab(
								if (hasQuery) "Legacy ($n)" else "Legacy",
								useDataOptionsElem(closePopup, node, data, legacyNodes, query, emptyMessage)
							)
						}
						if (showPreviewTab) {
							val n = countNodes(previewNodes)
							tabCounts.add(n)
							addTab(
								if (hasQuery) "Preview ($n)" else "Preview",
								useDataOptionsElem(closePopup, node, data, previewNodes, query, emptyMessage)
							)
						}
					}

					// Keep the current tab when it still has hits; otherwise jump to the first tab with results.
					val preferredIndex = when {
						tabCounts.getOrElse(activeTabIndex) { 0 } > 0 -> activeTabIndex
						else -> tabCounts.indexOfFirst { it > 0 }.takeIf { it >= 0 } ?: activeTabIndex
					}
					panel.activeIndex = preferredIndex
					activeTabIndex = preferredIndex
					panel.onEvent {
						tabChange = {
							activeTabIndex = panel.activeIndex
						}
					}
				}

				div(classes = setOf("use-data-search", "search-box-container")) {
					val searchBox = TextInput(classes = setOf("search-box")).apply {
						placeholder = "Search blocks…"
					}
					add(searchBox)
					iconStyled("fas fa-search", classes = setOf("search-box-icon"))
					searchBox.onEvent {
						input = {
							searchQuery = searchBox.value ?: ""
							rebuildTabs()
						}
						// keep the diagram canvas from taking the click (it would steal the focus)
						mousedown = { it.stopPropagation() }
						keydown = { e ->
							if (e.key == "Escape") {
								closePopup()
							}
						}
					}
					searchBox.addAfterInsertHook {
						searchBox.focus()
					}
				}

				add(tabsHost)
				rebuildTabs()
			}
			win.show()
		}

		/** Places a newly created block on the diagram; the user stays on the project page. */
		private fun addCreatedBlockToDiagram(
			inNode: Node,
			outNode: Node? = null,
			outData: NodeConfig.Data? = null,
			inData: NodeConfig.Data? = null,
			copySource: Node? = null,
		) {
			wireEvents(inNode)
			inNode.status = when (inNode.baseJob.isChanged()) {
				true -> Node.Status.Changed
				false -> Node.Status.Ended
			}
			diagram.addNode(inNode)

			if (outNode != null && outData != null && inData != null) {
				val outPort = outNode.getOutPortOrThrow(outData)
				val inPort = inNode.getInPortOrThrow(inData)
				diagram.addLink(outPort.link(inPort))
			}

			diagram.update()
			if (copySource != null) {
				diagram.placeCopy(inNode, copySource)
			} else {
				diagram.place(inNode, listOfNotNull(outNode))
			}
			diagram.focusNewNodes(listOf(inNode))
			refreshAllViews()
		}

		private fun createBlock(
			inConfig: NodeConfig,
			outNode: Node? = null,
			outData: NodeConfig.Data? = null,
			inData: NodeConfig.Data? = null,
		) {
			AppScope.launch {
				try {
					val inNode = if (outNode != null && outData != null) {
						val input = CommonJobData.DataId(outNode.jobId, outData.id)
						inConfig.clientInfo.createUseDataBlock(viewport, diagram, project, input)
					} else {
						inConfig.clientInfo.createImportBlock(viewport, diagram, project)
					}
					addCreatedBlockToDiagram(inNode, outNode, outData, inData)
				} catch (t: Throwable) {
					if (outNode != null && outData != null && inData != null) {
						showUseDataForm(outNode, outData, inData, inConfig)
					} else {
						inConfig.clientInfo.showImportForm(viewport, diagram, project, null, ::addSourceNode)
					}
				}
			}
		}

		private fun copyBlockOnProject(
			inConfig: NodeConfig,
			copyFrom: Node,
			outNode: Node? = null,
			outData: NodeConfig.Data? = null,
			inData: NodeConfig.Data? = null,
		) {
			AppScope.launch {
				val input = if (outNode != null && outData != null) {
					CommonJobData.DataId(outNode.jobId, outData.id)
				} else {
					null
				}

				try {
					val inNode = inConfig.clientInfo.copyBlock(
						viewport,
						diagram,
						project,
						input,
						copyFrom,
						onCopyFiles = {
							jobsMonitor.reveal()
							transfersMonitor.showPending("Copying files…")
						},
						onTransfer = { showTransfer(it) },
					)
					addCreatedBlockToDiagram(
						inNode, outNode, outData, inData,
						copySource = diagram.findNode(copyFrom.jobId),
					)
				} catch (_: TransferCancelled) {
					// the copy dialog was closed
				} catch (t: Throwable) {
					jobsMonitor.reveal()
					transfersMonitor.showError("Copy", t.message ?: "Copy failed")
				}
			}
		}

		private fun showUseDataForm(
			outNode: Node,
			outData: NodeConfig.Data,
			inData: NodeConfig.Data,
			inConfig: NodeConfig,
		) {
			AppScope.launch {
				val output = CommonJobData.DataId(outNode.jobId, outData.id)
				inConfig.clientInfo.showUseDataForm(viewport, diagram, project, outNode, output, null) { inNode ->
					addCreatedBlockToDiagram(inNode, outNode, outData, inData)
				}
			}
		}

		fun showDeleteForm(nodes: List<Node>) {

			// find all the downstream nodes too
			val downstreamNodes = nodes
				.flatMap { it.getDownstreamNodesIteratively() }
				.deduplicate()
				.filter { it !in nodes }

			// if any of the downstream nodes are running,
			// we can't delete them, so we shouldn't delete this job either

			val win = Modal(
				caption = "Delete nodes?",
				escape = true,
				closeButton = true,
				classes = setOf("dashboard-popup", "delete-jobs-popup")
			)

			var noneRunning = true

			fun UnorderedList.showNode(node: Node) {
				when {
					node.isTransferring() -> {
						noneRunning = false
						element {
							span(node.baseJob.numberedName)
							span(" - ")
							span("COPYING", classes = setOf("running-job"))
						}
					}
					node.status in listOf(Node.Status.Changed, Node.Status.Ended) ->
						element(node.baseJob.numberedName)
					else -> {
						noneRunning = false
						element {
							span(node.baseJob.numberedName)
							span(" - ")
							span("RUNNING", classes = setOf("running-job"))
						}
					}
				}
			}

			if (nodes.size == 1) {
				win.div("Really delete this node?")
			} else {
				win.div("Really delete these nodes?")
			}
			win.unorderedList {
				for (node in nodes) {
					showNode(node)
				}
			}

			if (downstreamNodes.isNotEmpty()) {
				win.div("The following downstream nodes will be deleted too:")
				win.unorderedList {
					for (node in downstreamNodes) {
						showNode(node)
					}
				}
			}

			if (noneRunning) {
				win.div("This action can't be undone.")
			} else {
				win.div("Blocks that are running or being copied can't be deleted.", classes = setOf("running-job"))
			}

			val nodesToDelete = nodes + downstreamNodes

			val buttonLabel =
				if (nodesToDelete.size == 1) {
					"Delete it"
				} else {
					"Delete them"
				}
			win.addButton(Button(buttonLabel).enableClickIf(noneRunning) {

				win.hide()

				// remove the nodes from the diagram
				for (node in nodesToDelete) {
					diagram.removeNode(node)
					for (port in node.inPorts) {
						for (link in port.getLinks().values) {
							diagram.removeLink(link)
						}
					}
					// Also remove the run timestamp tracking
					lastRunTimestampByJobId.remove(node.jobId)
				}
				diagram.update()

				// update the jobs monitor
				nodesToDelete.forEach {
					jobsMonitor.jobDeleted(it.jobId)
				}

				// Drop any starred markers for the deleted jobs
				val starredKeys = Storage.starredBlockKeys.toMutableSet()
				var starredChanged = false
				for (node in nodesToDelete) {
					if (starredKeys.remove(node.jobId)) {
						starredChanged = true
					}
				}
				if (starredChanged) {
					Storage.starredBlockKeys = starredKeys
					Storage.noteStarredBlocksChanged()
				}

				// remove the node from the server too
				AppScope.launch {
					Services.projects.deleteJobs(nodesToDelete.map { it.jobId })
				}

				refreshAllViews(includeRunPanel = true)

				// keep the Selection menu and Jobs-panel filter in sync with remaining nodes
				diagram.onSelectionChanged(diagram.nodes().filter { it.selected })
				when (projectViewTab()) {
					1 -> syncJobsPanelToTableSelection()
					2 -> {
						val selected = blocksCardView?.selectedNode
						if (selected == null || diagram.findNode(selected.jobId) == null) {
							blocksCardView?.deselect()
						} else {
							syncJobsPanelToGallerySelection()
						}
					}
				}
			})

			win.show()
		}

		fun showTransfer(transfer: ProjectTransferData) {
			jobsMonitor.reveal()
			transfersMonitor.update(transfer)
			// Cancel deletes the new blocks on the server. Drop them here too, or they
			// stay on the open project page until the next reload.
			if (transfer.status == ProjectTransferStatus.Canceled && transfer.kind != ProjectTransferKind.Export) {
				dropCanceledCopies(transfer.jobIds.toSet())
				return
			}
			val active = transfer.isActive()
			val label = if (active) {
				"${transfer.progress.phase} ${transfer.progress.percent()}%"
			} else {
				null
			}
			for (node in diagram.nodes()) {
				if (node.jobId in transfer.jobIds) {
					node.indicateTransfer(label, export = transfer.kind == ProjectTransferKind.Export)
					if (transfer.status == ProjectTransferStatus.Finished) {
						node.render(refreshImages = true)
					}
				}
			}
		}

		private fun dropCanceledCopies(jobIds: Set<String>) {
			val nodes = diagram.nodes().filter { it.jobId in jobIds }
			if (nodes.isEmpty()) {
				return
			}
			for (node in nodes) {
				val links = (node.inPorts + node.outPorts)
					.flatMap { it.getLinks().values }
					.distinct()
				for (link in links) {
					diagram.removeLink(link)
				}
				diagram.removeNode(node)
				lastRunTimestampByJobId.remove(node.jobId)
				jobsMonitor.jobDeleted(node.jobId)
			}
			val starredKeys = Storage.starredBlockKeys.toMutableSet()
			if (starredKeys.removeAll(jobIds)) {
				Storage.starredBlockKeys = starredKeys
				Storage.noteStarredBlocksChanged()
			}
			diagram.update()
			diagram.onSelectionChanged(diagram.nodes().filter { it.selected })
			refreshAllViews(includeRunPanel = true)
		}

		fun attachChoices(): List<TransferAttachChoice> =
			diagram.nodes().flatMap { node ->
				node.config.outputs.map { output ->
					TransferAttachChoice(node.jobId, output.id, "${node.baseJob.numberedName} · ${output.name}")
				}
			}

		fun installImported(jobs: List<JobData>) {
			if (jobs.isEmpty()) return
			val created = ArrayList<Node>()
			diagram.beginUpdate()
			try {
				diagram.batch {
					val byId = HashMap<String, Node>()
					for (existing in diagram.nodes()) byId[existing.jobId] = existing
					for (job in jobs) {
						val node = job.clientInfo.makeNode(viewport, diagram, project, job)
						wireEvents(node)
						if (job.common.transferId != null) node.indicateTransfer("Importing…")
						diagram.addNode(node)
						byId[job.jobId] = node
						created.add(node)
					}
					for (job in jobs) {
						val node = byId[job.jobId] ?: continue
						for (input in job.clientInfo.config.inputs) {
							val inputId = job.common.inputs[input.id] ?: continue
							val upstream = byId[inputId.jobId] ?: continue
							val outData = upstream.config.findOutput(inputId.dataId) ?: continue
							diagram.addLink(upstream.getOutPortOrThrow(outData).link(node.getInPortOrThrow(input)))
						}
					}
				}
				diagram.placeNewSet(created)
				diagram.focusNewNodes(created)
			} finally {
				diagram.endUpdate()
			}
			refreshAllViews(includeRunPanel = true)
		}

		suspend fun copySelectedNodes(selectedNodes: List<Node>) {
			val options = try {
				CopyBlocksDialog.ask(selectedNodes)
			} catch (t: Throwable) {
				Toast.error(t.message ?: "Could not open the copy dialog")
				return
			} ?: return
			if (options.copyFiles) {
				jobsMonitor.reveal()
				transfersMonitor.showPending("Copying files…")
			}
			val result = try {
				Services.projectTransfers.startClone(ProjectCloneRequest(
					userId = project.owner.id,
					projectId = project.projectId,
					jobIds = selectedNodes.map { it.jobId },
					copyFiles = options.copyFiles,
					copyParticlesToManual = options.copyParticlesToManual,
					slurmValues = options.slurmValues
				))
			} catch (t: Throwable) {
				jobsMonitor.reveal()
				transfersMonitor.showError("Copy", t.message ?: "Copy failed")
				return
			}
			result.transfer?.let { showTransfer(it) }
			val sources = selectedNodes.associateBy { it.jobId }
			val copies = ArrayList<Pair<Node, Node>>()
			diagram.beginUpdate()
			try {
				diagram.batch {
					val byId = diagram.nodes().associateBy { it.jobId }.toMutableMap()
					for (cloned in result.jobs) {
						val job = try {
							JobData.deserialize(cloned.job)
						} catch (t: Throwable) {
							console.warn("Skipping a copied block", t)
							continue
						}
						val node = job.clientInfo.makeNode(viewport, diagram, project, job)
						wireEvents(node)
						sources[cloned.sourceJobId]?.let { node.hasNotes = it.hasNotes }
						if (job.common.transferId != null) node.indicateTransfer("Copying files…")
						diagram.addNode(node)
						byId[job.jobId] = node
						sources[cloned.sourceJobId]?.let { copies.add(node to it) }
					}
					val jobs = result.jobs.mapNotNull {
						try { JobData.deserialize(it.job) } catch (_: Throwable) { null }
					}
					for (job in jobs) {
						val node = byId[job.jobId] ?: continue
						for (input in job.clientInfo.config.inputs) {
							val inputId = job.common.inputs[input.id] ?: continue
							val upstream = byId[inputId.jobId] ?: continue
							val outData = upstream.config.findOutput(inputId.dataId) ?: continue
							diagram.addLink(upstream.getOutPortOrThrow(outData).link(node.getInPortOrThrow(input)))
						}
					}
				}
				val singleCopy = if (selectedNodes.size == 1) copies.singleOrNull() else null
				if (singleCopy != null) {
					val (copy, original) = singleCopy
					val source = diagram.findNode(original.jobId)
					if (source != null) {
						diagram.placeCopy(copy, source)
					} else {
						diagram.place(copy)
					}
				} else {
					diagram.placeSet(copies)
				}
				diagram.focusNewNodes(copies.map { it.first })
			} finally {
				diagram.endUpdate()
			}
			refreshAllViews(includeRunPanel = true)
		}

		private fun Container.showRunConfigBlock(
			node: Node,
			nodeFlags: MutableMap<String, Boolean>,
			pillElems: MutableMap<String, Span>,
			blockElems: MutableMap<String, Div>,
			invalid: Boolean,
			onToggle: (String) -> Unit,
			onOnly: () -> Unit
		) {
			val selected = nodeFlags.getValue(node.jobId)
			val block = div(
				classes = setOf("run-config-block", "jobs-tree-leaf") +
					(if (invalid) setOf("invalid") else emptySet()) +
					(if (selected) setOf("selected") else emptySet())
			) {
				div(classes = setOf("label-row")) {
					val pill = span(
						classes = setOf("jobs-stat-badge", "jobs-run-pill") +
							if (selected) setOf("active") else emptySet()
					) {
						title = if (selected) {
							"Selected to run"
						} else {
							"Not selected"
						}
						iconStyled(node.type.iconClass, classes = setOf("badge-icon"))
						span(node.baseJob.numberedName)
						onClick {
							nodeFlags[node.jobId] = !nodeFlags.getValue(node.jobId)
							onToggle(node.jobId)
						}
					}
					pillElems[node.jobId] = pill
					add(pill)
					button("Only", classes = setOf("jobs-action-btn", "only")).onClick { onOnly() }
				}
			}
			blockElems[node.jobId] = block
		}

		private fun syncRunBlockSelection(
			pillElems: Map<String, Span>,
			blockElems: Map<String, Div>,
			nodeFlags: Map<String, Boolean>,
			jobId: String
		) {
			val selected = nodeFlags.getValue(jobId)
			// Always add/remove — do not gate on hasCssClass(). KVision keeps constructor
			// classes in intClasses until the first mutation, so hasCssClass("active") is
			// false for initially-selected pills and would skip the needed removeCssClass.
			pillElems[jobId]?.apply {
				if (selected) {
					addCssClass("active")
					title = "Selected to run"
				} else {
					removeCssClass("active")
					title = "Not selected"
				}
			}
			blockElems[jobId]?.apply {
				if (selected) {
					addCssClass("selected")
				} else {
					removeCssClass("selected")
				}
			}
		}

		/**
		 * Apply [desired] selection flags, syncing DOM only for jobs that actually change.
		 * Callers should wrap bulk calls in [batch] so Snabbdom patches once.
		 */
		private fun applyRunBlockFlags(
			nodeFlags: MutableMap<String, Boolean>,
			pillElems: Map<String, Span>,
			blockElems: Map<String, Div>,
			desired: (String) -> Boolean
		) {
			for (jobId in nodeFlags.keys) {
				val want = desired(jobId)
				if (nodeFlags[jobId] != want) {
					nodeFlags[jobId] = want
					syncRunBlockSelection(pillElems, blockElems, nodeFlags, jobId)
				}
			}
		}

		private fun Container.showRunConfigGroup(
			groupTitle: String,
			nodes: List<Node>,
			nodeFlags: MutableMap<String, Boolean>,
			pillElems: MutableMap<String, Span>,
			blockElems: MutableMap<String, Div>,
			nodeValid: Map<String, Boolean>,
			emptyMessage: String,
			onToggle: (String) -> Unit,
			setAll: () -> Unit,
			setNone: () -> Unit,
			onOnly: (Node) -> Unit
		): Disclosure {
			val group = Disclosure(
				label = {
					span(groupTitle, classes = setOf("jobs-period-label"))
					div(classes = setOf("jobs-run-group-actions")) {
						span(classes = setOf("jobs-stat-badge", "jobs-run-action-pill")) {
							title = "Select all blocks in this group"
							content = "All"
							onClick { event ->
								event.stopPropagation()
								setAll()
							}
						}
						span(classes = setOf("jobs-stat-badge", "jobs-run-action-pill")) {
							title = "Select none in this group"
							content = "None"
							onClick { event ->
								event.stopPropagation()
								setNone()
							}
						}
					}
				},
				disclosed = {
					if (nodes.isEmpty()) {
						div(classes = setOf("jobs-run-group-empty")) {
							span(emptyMessage)
						}
					} else {
						div(classes = setOf("run-config-blocks")) {
							for (node in nodes.sortedBy { it.baseJob.common.jobNumber }) {
								showRunConfigBlock(
									node = node,
									nodeFlags = nodeFlags,
									pillElems = pillElems,
									blockElems = blockElems,
									invalid = !nodeValid.getValue(node.jobId),
									onToggle = onToggle
								) {
									onOnly(node)
								}
							}
						}
					}
				},
				classes = setOf("jobs-period", "jobs-run-group")
			)
			add(group)
			group.open = true
			return group
		}

		private fun showRunPanel(nodes: List<Node>, contentKey: String) {
			dismissImportDataModal()
			dismissImportWorkflowModal()

			// Cancel any in-flight build; keep the previous panel visible until this one is ready.
			jobsMonitor.onJobFilterChanged = null
			val generation = ++runPanelGeneration
			val filterContainer = jobsMonitor.runFilterContainer()
			val bodyContainer = jobsMonitor.runBodyContainer()
			val footerContainer = jobsMonitor.runFooterContainer()

			val (changedNodes, markedRunnableNodes) = nodes.partition { it.baseJob.isChanged() }
			val validationMsg = Div(classes = setOf("validation-message"))
			val startButton = Button("").apply {
				addCssClass("jobs-run-start-btn")
			}

			AppScope.launch {

				val nodeValid = try {
					coroutineScope {
						nodes.map { node ->
							async { node.jobId to node.validate() }
						}.awaitAll().toMap()
					}
				} catch (t: Throwable) {
					if (jobsMonitor.isRunTabActive() && generation == runPanelGeneration) {
						filterContainer.removeAll()
						bodyContainer.removeAll()
						footerContainer.removeAll()
						bodyContainer.errorMessage(t)
						runPanelBuiltKey = null
					}
					return@launch
				}

				if (!jobsMonitor.isRunTabActive() || generation != runPanelGeneration) {
					return@launch
				}

				filterContainer.removeAll()
				bodyContainer.removeAll()
				footerContainer.removeAll()

				val nodeFlags = nodes.associate { it.jobId to true }.toMutableMap()
				val pillElems = HashMap<String, Span>()
				val blockElems = HashMap<String, Div>()
				val runFilterPills = LinkedHashMap<RunBlockFilter, Span>()
				val runFilterCounts = LinkedHashMap<RunBlockFilter, Span>()
				var runFilter = RunBlockFilter.All
				val changedJobIds = HashSet<String>().apply {
					for (node in changedNodes) {
						add(node.jobId)
					}
				}
				lateinit var changedGroup: Disclosure
				lateinit var markedGroup: Disclosure
				lateinit var selectionEmpty: Div
				lateinit var selectionEmptyText: Span
				lateinit var runFilterLabel: Span

				fun applyRunBlockFilter() {
					var anyVisible = false
					var anyChangedVisible = false
					var anyMarkedVisible = false
					for ((jobId, block) in blockElems) {
						val selected = nodeFlags[jobId] == true
						val invalid = !nodeValid.getValue(jobId)
						val inDiagramSelection = jobsMonitor.matchesJobFilter(jobId)
						val wantVisible = inDiagramSelection && when (runFilter) {
							RunBlockFilter.All -> true
							RunBlockFilter.Selected -> selected
							RunBlockFilter.Unselected -> !selected
							RunBlockFilter.Invalid -> invalid
						}
						if (block.visible != wantVisible) {
							block.visible = wantVisible
						}
						if (wantVisible) {
							anyVisible = true
							if (jobId in changedJobIds) {
								anyChangedVisible = true
							} else {
								anyMarkedVisible = true
							}
						}
					}

					val diagramFilter = jobsMonitor.currentJobFilter()
					changedGroup.visible = if (changedNodes.isEmpty()) diagramFilter == null else anyChangedVisible
					markedGroup.visible = if (markedRunnableNodes.isEmpty()) diagramFilter == null else anyMarkedVisible

					val emptyText = when {
						diagramFilter != null && diagramFilter.size == 1 -> "No pending jobs for this block"
						diagramFilter != null -> "No pending jobs for the selected blocks"
						else -> "No blocks match the current filters"
					}
					if (selectionEmptyText.content != emptyText) {
						selectionEmptyText.content = emptyText
					}
					val showEmpty = !anyVisible && (changedNodes.isNotEmpty() || markedRunnableNodes.isNotEmpty())
					if (selectionEmpty.visible != showEmpty) {
						selectionEmpty.visible = showEmpty
					}
				}

				fun updateRunFilterPills() {
					for ((filter, btn) in runFilterPills) {
						if (filter == runFilter) {
							btn.addCssClass("active")
						} else {
							btn.removeCssClass("active")
						}
					}
				}

				fun updateRunFilterCounts() {
					fun setCount(filter: RunBlockFilter, value: String) {
						val span = runFilterCounts[filter] ?: return
						if (span.content != value) {
							span.content = value
						}
					}
					val counted = nodes.filter { jobsMonitor.matchesJobFilter(it.jobId) }
					setCount(RunBlockFilter.All, counted.size.toString())
					setCount(RunBlockFilter.Selected, counted.count { nodeFlags[it.jobId] == true }.toString())
					setCount(RunBlockFilter.Unselected, counted.count { nodeFlags[it.jobId] != true }.toString())
					setCount(RunBlockFilter.Invalid, counted.count { !nodeValid.getValue(it.jobId) }.toString())
				}

				fun updateRunFilterLabel() {
					val filter = jobsMonitor.currentJobFilter()
					runFilterLabel.title = when {
						filter == null -> "Filters"
						filter.size == 1 -> "Showing this block"
						else -> "Showing ${filter.size} selected blocks"
					}
					if (filter != null) {
						runFilterLabel.addCssClass("active")
					} else {
						runFilterLabel.removeCssClass("active")
					}
				}

				fun buildRunFilterBar() {
					filterContainer.removeAll()
					runFilterPills.clear()
					runFilterCounts.clear()

					runFilterLabel = filterContainer.span(classes = setOf("jobs-filter-label")) {
						title = "Filters"
						iconStyled("fas fa-filter")
					}

					fun badge(
						filter: RunBlockFilter,
						statusClass: String?,
						icon: String,
						tooltip: String
					) {
						val classes = mutableSetOf("jobs-stat-badge", "jobs-stat-filter", "jobs-run-filter")
						if (statusClass != null) {
							classes.add(statusClass)
						}
						val btn = filterContainer.span(classes = classes) {
							title = tooltip
							onClick { e ->
								e.stopPropagation()
								runFilter = filter
								jobsMonitor.runPanelContainer().batch {
									updateRunFilterPills()
									applyRunBlockFilter()
								}
							}
							iconStyled(icon, classes = setOf("badge-icon"))
							runFilterCounts[filter] = span("0", classes = setOf("count"))
						}
						runFilterPills[filter] = btn
					}

					badge(RunBlockFilter.All, null, "fas fa-list", "Show all blocks")
					badge(RunBlockFilter.Selected, "status-succeeded", "fas fa-check-circle", "Show selected blocks")
					badge(RunBlockFilter.Unselected, "status-canceled", "fas fa-circle", "Show unselected blocks")
					badge(RunBlockFilter.Invalid, "status-failed", "fas fa-times-circle", "Show blocks with validation issues")

					updateRunFilterPills()
					updateRunFilterCounts()
					updateRunFilterLabel()
				}

				val jobIds = ArrayList<String>()
				fun update() {
					jobIds.clear()
					jobIds.addAll(changedNodes
						.filter { nodeFlags[it.jobId] == true && jobsMonitor.matchesJobFilter(it.jobId) }
						.map { it.jobId }
					)
					jobIds.addAll(markedRunnableNodes
						.filter { nodeFlags[it.jobId] == true && jobsMonitor.matchesJobFilter(it.jobId) }
						.map { it.jobId }
					)

					val numInvalid = jobIds.count { !nodeValid.getValue(it) }
					val validationText = if (numInvalid > 0) {
						"$numInvalid blocks have validation issues."
					} else {
						null
					}
					if (validationMsg.content != validationText) {
						validationMsg.content = validationText
					}

					val wantEnabled = jobIds.isNotEmpty() && numInvalid <= 0
					if (startButton.enabled != wantEnabled) {
						startButton.enabled = wantEnabled
					}
					val startLabel = "Start Run for ${jobIds.size} ${if (jobIds.size == 1) "block" else "blocks"}"
					if (startButton.text != startLabel) {
						startButton.text = startLabel
					}

					updateRunFilterCounts()
					updateRunFilterLabel()
					applyRunBlockFilter()
				}

				/** Mutate selection + refresh chrome in a single Snabbdom pass. */
				fun withRunSelectionUpdate(mutate: () -> Unit) {
					jobsMonitor.runPanelContainer().batch {
						mutate()
						update()
					}
				}

				fun selectGroup(groupNodes: List<Node>, selected: Boolean) {
					withRunSelectionUpdate {
						for (node in groupNodes) {
							if (!jobsMonitor.matchesJobFilter(node.jobId)) {
								continue
							}
							if (nodeFlags[node.jobId] != selected) {
								nodeFlags[node.jobId] = selected
								syncRunBlockSelection(pillElems, blockElems, nodeFlags, node.jobId)
							}
						}
					}
				}

				buildRunFilterBar()

				bodyContainer.batch {
					changedGroup = bodyContainer.showRunConfigGroup(
						groupTitle = "New or Changed blocks",
						nodes = changedNodes,
						nodeFlags = nodeFlags,
						pillElems = pillElems,
						blockElems = blockElems,
						nodeValid = nodeValid,
						emptyMessage = "No blocks have been changed",
						onToggle = { jobId ->
							withRunSelectionUpdate {
								syncRunBlockSelection(pillElems, blockElems, nodeFlags, jobId)
							}
						},
						setAll = { selectGroup(changedNodes, true) },
						setNone = { selectGroup(changedNodes, false) },
						onOnly = { node ->
							withRunSelectionUpdate {
								applyRunBlockFlags(nodeFlags, pillElems, blockElems) { it == node.jobId }
							}
						}
					)
					markedGroup = bodyContainer.showRunConfigGroup(
						groupTitle = "Marked runnable blocks",
						nodes = markedRunnableNodes,
						nodeFlags = nodeFlags,
						pillElems = pillElems,
						blockElems = blockElems,
						nodeValid = nodeValid,
						emptyMessage = "No blocks marked as runnable",
						onToggle = { jobId ->
							withRunSelectionUpdate {
								syncRunBlockSelection(pillElems, blockElems, nodeFlags, jobId)
							}
						},
						setAll = { selectGroup(markedRunnableNodes, true) },
						setNone = { selectGroup(markedRunnableNodes, false) },
						onOnly = { node ->
							withRunSelectionUpdate {
								applyRunBlockFlags(nodeFlags, pillElems, blockElems) { it == node.jobId }
							}
						}
					)
					selectionEmpty = bodyContainer.div(classes = setOf("empty", "jobs-empty-state")) {
						iconStyled("fas fa-filter")
						selectionEmptyText = span("No pending jobs for the selected blocks")
					}
					selectionEmpty.visible = false
				}

				footerContainer.batch {
					footerContainer.add(validationMsg)
					footerContainer.add(startButton)
				}

				startButton.onClick {

					if (jobIds.isEmpty()) {
						return@onClick
					}

					enabled = false
					text = "Starting ..."
					closeRunPanel()

					AppScope.launch {
						try {
							runProjectJobs(project, jobIds)
						} catch (t: Throwable) {
							t.reportError()
							Toast.error(t.message ?: "(Unknown error)")
						}
					}
				}

				jobsMonitor.onJobFilterChanged = {
					if (generation == runPanelGeneration) {
						jobsMonitor.runPanelContainer().batch {
							update()
						}
					}
				}

				update()

				runPanelBuiltKey = contentKey
			}
		}

		/** Runs [selectedNodes] that are runnable, without opening the run dialog (same job set as the dialog would allow). */
		fun runSelectedNodes(selectedNodes: List<Node>) {
			val runnable = selectedNodes.filter { BlockRunState.isRunnableForRunPanel(it) }
			if (runnable.isEmpty()) {
				Toast.info("None of the selected blocks are runnable (nothing to run or already up to date).")
				return
			}
			val jobIds = runnable.map { it.jobId }
			AppScope.launch {
				try {
					runProjectJobs(project, jobIds)
				} catch (t: Throwable) {
					t.reportError()
					Toast.error(t.message ?: "(Unknown error)")
				}
			}
		}

		fun onRunInit(msg: RealTimeS2C.ProjectRunInit) {

			// Track the run timestamp for these jobs
			for (jobId in msg.jobIds) {
				lastRunTimestampByJobId[jobId] = msg.timestamp
			}

			// New run: these blocks are queued until JobStart. Do not keep a leftover
			// Running glyph from a previous run — the jobs panel shows Waiting too.
			diagram.batch {
				for (jobId in msg.jobIds) {
					val node = diagram.findNode(jobId) ?: continue
					node.onRunInit()
					node.status = Node.Status.Waiting
				}
			}


			jobsMonitor.initRun(msg)
			syncBlockStatusesFromJobsMonitor()

			refreshAllViews()
		}

		fun onRunStart(msg: RealTimeS2C.ProjectRunStart) {
			jobsMonitor.startRun(msg)
		}

		fun onJobStart(msg: RealTimeS2C.JobStart) {
			jobsMonitor.startJob(msg)

			val node = diagram.findNode(msg.jobId)
			if (node != null) {
				diagram.batch {
					for (n in node.getDownstreamNodesIteratively()) {
						n.baseJob.common.stale = true
						n.renderButtons()
					}
				}
			}

			syncBlockStatusesFromJobsMonitor()
			refreshAllViews()
		}

		fun onJobUpdate(msg: RealTimeS2C.JobUpdate) {

			// update node's job data (which will re-render the node and show new thumbnails)
			val node = diagram.findNode(msg.jobId) ?: return
			val data = msg.job()
			node.refreshImagesOnNextJobUpdate = true
			node.baseJob = data

			diagram.update()
		}

		fun onJobFinish(msg: RealTimeS2C.JobFinish) {
			val node = diagram.findNode(msg.jobId)
			if (node != null) {
				val data = msg.job()
				node.refreshImagesOnNextJobUpdate = true
				node.baseJob = data
			}

			jobsMonitor.finishJob(msg)
			syncBlockStatusesFromJobsMonitor()
			refreshAllViews()
		}

		fun onRunFinish(msg: RealTimeS2C.ProjectRunFinish) {
			jobsMonitor.finishRun(msg)
			syncBlockStatusesFromJobsMonitor()
		}

		fun onClusterJobSubmit(msg: RealTimeS2C.ClusterJobSubmit) {
			jobsMonitor.submitClusterJob(msg)
			syncBlockStatusesFromJobsMonitor()
			refreshAllViews()
		}

		fun onClusterJobStart(msg: RealTimeS2C.ClusterJobStart) {
			jobsMonitor.startClusterJob(msg)
			syncBlockStatusesFromJobsMonitor()
			refreshAllViews()
		}

		fun onClusterJobArrayStart(msg: RealTimeS2C.ClusterJobArrayStart) {
			jobsMonitor.startClusterJobArray(msg)
			syncBlockStatusesFromJobsMonitor()
			refreshAllViews()
		}

		fun onClusterJobArrayFinish(msg: RealTimeS2C.ClusterJobArrayEnd) {
			jobsMonitor.finishClusterJobArray(msg)
			syncBlockStatusesFromJobsMonitor()
			refreshAllViews()
		}

		fun onClusterJobFinish(msg: RealTimeS2C.ClusterJobEnd) {
			jobsMonitor.finishClusterJob(msg)
			syncBlockStatusesFromJobsMonitor()
			refreshAllViews()
		}
	}
}


private suspend fun loadDisplayCounts(diagram: Diagram) {

	val nodes = diagram.nodes()
		.filter { it.config.lazyLoadsDisplayCounts() }
		.toList()
	if (nodes.isEmpty()) {
		return
	}

	// Same block type shares one KVision service; request those jobs one at a time.
	val updates = coroutineScope {
		nodes.groupBy { it.config.id }.values.map { group ->
			async {
				group.mapNotNull { node ->
					try {
						node to node.config.clientInfo.getJob(node.jobId)
					} catch (_: Throwable) {
						// leave "??" counts in place if the lazy load fails
						null
					}
				}
			}
		}.awaitAll().flatten()
	}

	diagram.batch {
		for ((node, job) in updates.filterNotNull()) {
			node.baseJob = job
		}
	}
}
