package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
import edu.duke.bartesaghi.micromon.components.forms.enableClickIf
import edu.duke.bartesaghi.micromon.components.forms.refreshInlineBlockFormActions
import edu.duke.bartesaghi.micromon.components.forms.syncInlineFinishedBaselineFromCurrentForm
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.diagram.PendingBlockPlacement
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.diagram.nodes.deduplicate
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.WorkflowData
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.services.RunStatus
import edu.duke.bartesaghi.micromon.views.ProjectView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.core.onEvent
import edu.duke.bartesaghi.micromon.components.LabeledToggle
import io.kvision.html.*
import io.kvision.modal.Modal
import io.kvision.toast.Toast
import js.values
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay


/**
 * Hidden project diagram used to drive block actions (edit, copy, delete, etc.)
 * from individual block views that are not hosted inside [ProjectView].
 */
class ProjectBlockContext(
	private val project: ProjectData,
	private val viewport: Viewport,
	private val jobsMonitor: JobsMonitor,
	private val hiddenHost: Div,
) {

	private var diagram: Diagram? = null
	private var loaded = false
	private var loadJob: Job? = null

	/** Called when files and data are deleted for a block shown in the block page. */
	var onFocusBlockDataWiped: ((Node) -> Unit)? = null

	/** Open the jobs panel and show a bar before a file copy starts. */
	var onCopyFiles: (() -> Unit)? = null

	/** A copy or import transfer the page should draw. */
	var onTransfer: ((ProjectTransferData) -> Unit)? = null

	/** The copy failed before a transfer existed. */
	var onCopyFailed: ((String) -> Unit)? = null

	private fun requireDiagram(): Diagram =
		diagram ?: error("block context diagram not loaded")

	fun findNode(jobId: String): Node? =
		if (loaded) requireDiagram().findNode(jobId) else null

	/** Drop blocks the server already deleted, such as a canceled copy. */
	fun removeNodes(jobIds: Set<String>) {
		val diagram = diagram ?: return
		if (!loaded || jobIds.isEmpty()) {
			return
		}
		val nodes = jobIds.mapNotNull { diagram.findNode(it) }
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
		}
		diagram.update()
	}

	/** Job data for every block in the hidden diagram, when loaded. */
	fun diagramJobs(): Iterable<JobData> =
		if (loaded) requireDiagram().nodes().map { it.baseJob } else emptyList()

	fun applyProjectStatus(msg: RealTimeS2C.ProjectStatus) {
		if (!loaded) {
			return
		}
		// Prefer each job's status in the newest run that mentions it (recentRuns is oldest→newest).
		val latestByJob = HashMap<String, RunStatus>()
		for (run in msg.recentRuns) {
			for (job in run.jobs) {
				latestByJob[job.jobId] = job.status
			}
		}
		applyLatestRunStatuses(latestByJob)
	}

	/** Sync diagram node statuses from the live jobs monitor (keeps finished blocks editable mid-run). */
	fun syncStatusFromJobsMonitor(jobsMonitor: JobsMonitor) {
		if (!loaded) {
			return
		}
		val latestByJob = HashMap<String, RunStatus>()
		for (node in requireDiagram().nodes()) {
			jobsMonitor.latestStatusForJob(node.jobId)?.let { latestByJob[node.jobId] = it }
		}
		applyLatestRunStatuses(latestByJob)
	}

	private fun applyLatestRunStatuses(latestByJob: Map<String, RunStatus>) {
		val diagram = requireDiagram()
		diagram.batch {
			for (node in diagram.nodes()) {
				node.status = BlockRunState.nodeStatusFromRunStatus(latestByJob[node.jobId], node.baseJob)
			}
		}
	}

	/** Update one node's status from the jobs monitor before rebinding Parameters. */
	fun syncNodeStatusFromJobsMonitor(node: Node, jobsMonitor: JobsMonitor) {
		node.status = BlockRunState.nodeStatusFromRunStatus(
			jobsMonitor.latestStatusForJob(node.jobId),
			node.baseJob,
		)
	}

	fun onRunInit(jobIds: List<String>) {
		if (!loaded) {
			return
		}
		val diagram = requireDiagram()
		diagram.batch {
			for (jobId in jobIds) {
				val node = diagram.findNode(jobId) ?: continue
				node.status = Node.Status.Waiting
			}
		}
	}

	fun onJobStart(jobId: String) {
		val node = findNode(jobId) ?: return
		syncNodeStatusFromJobsMonitor(node, jobsMonitor)
		for (n in node.getDownstreamNodesIteratively()) {
			n.baseJob.common.stale = true
		}
		requireDiagram().update()
	}

	fun onJobFinish(msg: RealTimeS2C.JobFinish) {
		val node = findNode(msg.jobId) ?: return
		node.refreshImagesOnNextJobUpdate = true
		node.baseJob = msg.job()
		syncNodeStatusFromJobsMonitor(node, jobsMonitor)
		requireDiagram().update()
	}

	fun onJobRenamed(jobId: String) {
		if (findNode(jobId) != null) {
			requireDiagram().update()
		}
	}

	fun ensureLoaded(focusJobId: String, onReady: (Node?) -> Unit) {
		loadJob?.cancel()
		loadJob = AppScope.launch {
			try {
				if (!loaded) {
					loadDiagram()
					loaded = true
				}
				val node = findNode(focusJobId) ?: fetchAndAddJob(focusJobId)
				if (node != null) {
					ensureInputLinks(node)
				}
				onReady(node)
			} catch (t: Throwable) {
				t.reportError()
				onReady(null)
			}
		}
	}

	private suspend fun fetchAndAddJob(jobId: String): Node? {
		findNode(jobId)?.let { return it }
		val jobs = Services.projects.getJobs(project.owner.id, project.projectId)
			.map { JobData.deserialize(it) }
		val base = jobs.find { it.jobId == jobId } ?: return null
		val job = try {
			base.clientInfo.getJob(jobId)
		} catch (_: Throwable) {
			base
		}
		return addJobToDiagram(
			job,
			if (job.isChanged()) Node.Status.Changed else Node.Status.Ended,
		)
	}

	private fun addJobToDiagram(job: JobData, status: Node.Status): Node {
		val diagram = diagram ?: Diagram(hiddenHost, enableZoomNav = false).also {
			this.diagram = it
			loaded = true
		}
		val node = job.clientInfo.makeNode(viewport, diagram, project, job)
		wireEvents(node)
		node.status = status
		diagram.addNode(node)
		wireJobInputs(job, node)
		diagram.update()
		return node
	}

	private fun wireJobInputs(job: JobData, inNode: Node) {
		val diagram = diagram ?: return
		for (inputData in job.clientInfo.config.inputs) {
			val inPort = inNode.getInPortOrThrow(inputData)
			val inputId = job.common.inputs[inputData.id] ?: continue
			val outNode = findNode(inputId.jobId) ?: continue
			val outData = outNode.config.findOutput(inputId.dataId)
			if (outData == null) {
				console.warn("skipping link into ${job.jobId}: block ${outNode.config.id} has no output '${inputId.dataId}'")
				continue
			}
			val outPort = outNode.getOutPortOrThrow(outData)
			diagram.addLink(outPort.link(inPort))
		}
	}

	/** Ensures diagram links exist for any inputs that are recorded on the job but not yet wired. */
	private suspend fun ensureInputLinks(inNode: Node) {
		val diagram = requireDiagram()
		val job = inNode.baseJob
		var updated = false
		for (inputData in inNode.config.inputs) {
			val inPort = inNode.getInPortOrThrow(inputData)
			if (inPort.getLinks().values.isNotEmpty()) {
				continue
			}
			val inputId = job.common.inputs[inputData.id] ?: continue
			val outNode = findNode(inputId.jobId) ?: fetchAndAddJob(inputId.jobId) ?: continue
			val outData = outNode.config.findOutput(inputId.dataId)
			if (outData == null) {
				console.warn("skipping link into ${job.jobId}: block ${outNode.config.id} has no output '${inputId.dataId}'")
				continue
			}
			val outPort = outNode.getOutPortOrThrow(outData)
			diagram.addLink(outPort.link(inPort))
			updated = true
		}
		if (updated) {
			diagram.update()
		}
	}

	private suspend fun loadDiagram() {
		if (diagram == null) {
			diagram = Diagram(hiddenHost, enableZoomNav = false)
		}
		populateDiagram()
	}

	private suspend fun populateDiagram() {
		val diagram = requireDiagram()

		val jobs = Services.projects.getJobs(project.owner.id, project.projectId)
			.map { JobData.deserialize(it) }

		diagram.batch {
			val nodesByJobId = jobs.associate { job ->
				val node = job.clientInfo.makeNode(viewport, diagram, project, job)
				wireEvents(node)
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

			for (node in diagram.nodes()) {
				node.status = if (node.baseJob.isChanged()) {
					Node.Status.Changed
				} else {
					Node.Status.Ended
				}
			}
		}
	}

	private fun wireEvents(node: Node) {
		if (project.canWrite()) {
			node.onDeleteClick = {
				showDeleteForm(listOf(node))
			}
		}

		node.onEdited = {
			requireDiagram().batch {
				for (n in node.getDownstreamNodesIteratively()) {
					n.renderButtons()
				}
			}
		}

		node.onShowLatestLogClick = e@{
			AppScope.launch {
				val runId = try {
					Services.projects.latestRunId(node.jobId)
				} catch (_: dynamic) {
					Toast.error("No logs available for this block.")
					return@launch
				}
				jobsMonitor.highlightJobRun(runId.toInt(), node.jobId)
			}
		}

		if (project.canWrite()) {
			node.onCopyClick = f@{
				val upstream: Node.Upstream? =
					if (node.config.inputs.isNotEmpty()) {
						node.getUpstreams().firstOrNull() ?: return@f
					} else {
						null
					}

				AppScope.launch {
					try {
						val diagram = requireDiagram()
						val input = upstream?.let { CommonJobData.DataId(it.node.jobId, it.outData.id) }
						val inNode = node.config.clientInfo.copyBlock(
							viewport,
							diagram,
							project,
							input,
							node,
							onCopyFiles = { onCopyFiles?.invoke() },
							onTransfer = { onTransfer?.invoke(it) },
						)
						wireEvents(inNode)
						inNode.status = when (inNode.baseJob.isChanged()) {
							true -> Node.Status.Changed
							false -> Node.Status.Ended
						}
						diagram.addNode(inNode)
						if (upstream != null) {
							val outPort = upstream.node.getOutPortOrThrow(upstream.outData)
							val inPort = inNode.getInPortOrThrow(upstream.inData)
							diagram.addLink(outPort.link(inPort))
						}
						diagram.update()
						PendingBlockPlacement.enqueue(
							inNode.jobId,
							upstreamJobIds = listOfNotNull(upstream?.node?.jobId),
							copySourceJobId = node.jobId,
						)
						BlockPaths.go(project, inNode.jobId, BlockPageTab.Parameters)
					} catch (_: TransferCancelled) {
						// the copy dialog was closed
					} catch (t: Throwable) {
						t.reportError()
						val message = t.message ?: "Failed to copy block"
						onCopyFailed?.invoke(message) ?: Toast.error(message)
					}
				}
			}

			node.onMakeRunnableClick = {
				wipeNodes(listOf(node), deleteFilesAndData = false)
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
					content = "The block itself and its configuration will not be deleted."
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
						div { content = "Downstream blocks that would be included:" }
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
					wipeNodes(nodesToWipe, deleteFilesAndData = true)
				})
				win.show()
			}
		}
	}

	private fun addSourceNode(node: Node) {
		val diagram = requireDiagram()
		wireEvents(node)
		node.status = Node.Status.Changed
		diagram.addNode(node)
		diagram.update()
		enqueueThenGoToProject(node)
	}

	private fun showUseDataForm(
		outNode: Node,
		outData: NodeConfig.Data,
		inData: NodeConfig.Data,
		inConfig: NodeConfig,
		copyFrom: Node? = null,
	) {
		AppScope.launch {
			BlockArgsForm.pendingCopyOperation = copyFrom != null
			val diagram = requireDiagram()
			val output = CommonJobData.DataId(outNode.jobId, outData.id)
			inConfig.clientInfo.showUseDataForm(viewport, diagram, project, outNode, output, copyFrom) { inNode ->
				wireEvents(inNode)
				inNode.status = when (inNode.baseJob.isChanged()) {
					true -> Node.Status.Changed
					false -> Node.Status.Ended
				}
				diagram.addNode(inNode)
				val outPort = outNode.getOutPortOrThrow(outData)
				val inPort = inNode.getInPortOrThrow(inData)
				diagram.addLink(outPort.link(inPort))
				diagram.update()
				if (BlockArgsForm.navigateToBlockLogsOnSaveAndRun) {
					PendingBlockPlacement.enqueue(inNode.jobId, listOf(outNode.jobId))
				} else {
					enqueueThenGoToProject(inNode, listOf(outNode.jobId))
				}
			}
		}
	}

	private fun showDeleteForm(nodes: List<Node>) {
		val downstreamNodes = nodes
			.flatMap { it.getDownstreamNodesIteratively() }
			.deduplicate()
			.filter { it !in nodes }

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
		val buttonLabel = if (nodesToDelete.size == 1) "Delete it" else "Delete them"
		win.addButton(Button(buttonLabel).enableClickIf(noneRunning) {
			win.hide()
			val diagram = requireDiagram()
			for (node in nodesToDelete) {
				diagram.removeNode(node)
				for (port in node.inPorts) {
					for (link in port.getLinks().values) {
						diagram.removeLink(link)
					}
				}
			}
			diagram.update()
			nodesToDelete.forEach { jobsMonitor.jobDeleted(it.jobId) }
			AppScope.launch {
				Services.projects.deleteJobs(nodesToDelete.map { it.jobId })
				goToProject()
			}
		})
		win.show()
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
			requireDiagram().update()
			syncInlineFormActions(node, refreshFinishedBaseline = true)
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
					n.baseJob = newJob
					if (deleteFilesAndData) {
						n.status = Node.Status.Changed
						onFocusBlockDataWiped?.invoke(n)
					}
					n.renderButtons()
					syncInlineFormActions(n)
					progress?.showCompleted(index + 1)

					val trashName = wipeResult.wipeTrashName
					if (deleteFilesAndData && trashName != null) {
						progress?.showCleanup(n.baseJob.shortNumberedName)
						waitForWipeTrashGone(n.jobId, trashName)
					}
				}
				requireDiagram().update()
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

	private fun syncInlineFormActions(node: Node, refreshFinishedBaseline: Boolean = false) {
		if (BlockArgsForm.currentNode?.jobId != node.jobId) {
			return
		}
		BlockArgsForm.currentNode = node
		if (refreshFinishedBaseline) {
			syncInlineFinishedBaselineFromCurrentForm()
		}
		refreshInlineBlockFormActions()
	}

	private fun goToProject() {
		close()
		routing.show(ProjectView.path(project))
		viewport.setView(ProjectView(project))
	}

	fun createWorkflow(
		workflow: WorkflowData,
		outNode: Node,
		outData: NodeConfig.Data,
		@Suppress("UNUSED_PARAMETER") inData: NodeConfig.Data,
	) {
		WorkflowApply.promptThenApply(workflow) { wf, args ->
			applyWorkflowAndGoToProject(wf, args, outNode, outData)
		}
	}

	private fun applyWorkflowAndGoToProject(
		workflow: WorkflowData,
		askArgValues: ArgValuesToml,
		outNode: Node,
		outData: NodeConfig.Data,
	) {
		AppScope.launch {
			try {
				if (!loaded) {
					loadDiagram()
					loaded = true
				}
				val diagram = requireDiagram()
				diagram.beginUpdate()
				val result = try {
					WorkflowApply.apply(
						workflow = workflow,
						askArgValues = askArgValues,
						project = project,
						viewport = viewport,
						diagram = diagram,
						wireEvents = ::wireEvents,
						attachFrom = outNode,
						attachOutData = outData,
					)
				} finally {
					diagram.endUpdate()
				}
				enqueueWorkflowThenGoToProject(result, outNode)
			} catch (t: Throwable) {
				Toast.error(t.message ?: "Failed to add workflow")
			}
		}
	}

	private fun enqueueWorkflowThenGoToProject(result: WorkflowApply.Result, attachFrom: Node) {
		val createdIds = result.created.map { it.jobId }.toSet()
		for (node in result.created) {
			val upstreamIds = if (node.jobId == result.attachedRoot?.jobId) {
				listOf(attachFrom.jobId)
			} else {
				node.baseJob.common.inputs.values
					.mapNotNull { it?.jobId }
					.filter { it in createdIds || it == attachFrom.jobId }
			}
			PendingBlockPlacement.enqueue(node.jobId, upstreamIds)
		}
		goToProject()
	}

	fun createBlock(
		inConfig: NodeConfig,
		outNode: Node? = null,
		outData: NodeConfig.Data? = null,
		inData: NodeConfig.Data? = null,
	) {
		AppScope.launch {
			try {
				if (!loaded) {
					loadDiagram()
					loaded = true
				}
				val diagram = requireDiagram()
				val inNode = if (outNode != null && outData != null) {
					val input = CommonJobData.DataId(outNode.jobId, outData.id)
					inConfig.clientInfo.createUseDataBlock(viewport, diagram, project, input)
				} else {
					inConfig.clientInfo.createImportBlock(viewport, diagram, project)
				}
				addCreatedBlockAndGoToProject(inNode, outNode, outData, inData)
			} catch (t: Throwable) {
				if (outNode != null && outData != null && inData != null) {
					showUseDataFormForCreate(outNode, outData, inData, inConfig)
				} else {
					inConfig.clientInfo.showImportForm(viewport, requireDiagram(), project, null, ::addSourceNode)
				}
			}
		}
	}

	/** Places a newly created block on the diagram, then shows it on the project page. */
	private fun addCreatedBlockAndGoToProject(
		inNode: Node,
		outNode: Node? = null,
		outData: NodeConfig.Data? = null,
		inData: NodeConfig.Data? = null,
	) {
		wireEvents(inNode)
		inNode.status = when (inNode.baseJob.isChanged()) {
			true -> Node.Status.Changed
			false -> Node.Status.Ended
		}
		val diagram = requireDiagram()
		diagram.addNode(inNode)

		if (outNode != null && outData != null && inData != null) {
			val outPort = outNode.getOutPortOrThrow(outData)
			val inPort = inNode.getInPortOrThrow(inData)
			diagram.addLink(outPort.link(inPort))
		}

		diagram.update()
		enqueueThenGoToProject(inNode, listOfNotNull(outNode?.jobId))
	}

	/** Let the project canvas place the block so the slot matches creating it there. */
	private fun enqueueThenGoToProject(node: Node, upstreamJobIds: List<String> = emptyList()) {
		PendingBlockPlacement.enqueue(node.jobId, upstreamJobIds)
		goToProject()
	}

	private fun showUseDataFormForCreate(
		outNode: Node,
		outData: NodeConfig.Data,
		inData: NodeConfig.Data,
		inConfig: NodeConfig,
	) {
		AppScope.launch {
			val output = CommonJobData.DataId(outNode.jobId, outData.id)
			inConfig.clientInfo.showUseDataForm(viewport, requireDiagram(), project, outNode, output, null) { inNode ->
				addCreatedBlockAndGoToProject(inNode, outNode, outData, inData)
			}
		}
	}

	fun close() {
		loadJob?.cancel()
		loaded = false
		diagram?.let { hiddenHost.remove(it) }
		diagram = null
	}
}
