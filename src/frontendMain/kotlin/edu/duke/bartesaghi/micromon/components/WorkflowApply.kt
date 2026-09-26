package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.nodes.Workflow
import edu.duke.bartesaghi.micromon.nodes.WorkflowData
import edu.duke.bartesaghi.micromon.pyp.ArgValues
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.toArgValues
import edu.duke.bartesaghi.micromon.services.CommonJobData
import edu.duke.bartesaghi.micromon.services.ProjectData
import edu.duke.bartesaghi.micromon.views.Viewport


/** Instantiates a workflow template onto a project diagram. */
object WorkflowApply {

	data class Result(
		val created: List<Node>,
		val attachedRoot: Node?,
	)

	private data class UpstreamInfo(
		val outNode: Node,
		val outData: NodeConfig.Data,
		val inData: NodeConfig.Data,
		val jobInput: CommonJobData.DataId
	)

	fun promptThenApply(
		workflow: WorkflowData,
		onApply: (WorkflowData, ArgValuesToml) -> Unit,
	) {
		if (workflow.blocks.all { it.askArgs.isEmpty() }) {
			onApply(workflow, "")
		} else {
			WorkflowImportDialog(workflow).show(onApply)
		}
	}

	suspend fun apply(
		workflow: WorkflowData,
		askArgValues: ArgValuesToml,
		project: ProjectData,
		viewport: Viewport,
		diagram: Diagram,
		wireEvents: (Node) -> Unit,
		attachFrom: Node? = null,
		attachOutData: NodeConfig.Data? = null,
	): Result {
		val nodes = HashMap<String, Node>()
		val created = ArrayList<Node>()
		val rewritten = workflow.withRelionExtractBridges(attachFrom?.config?.id)
		val attachRootId = if (attachFrom != null) rewritten.singleRootOrNull()?.instanceId else null
		var attachedRoot: Node? = null

		for (block in rewritten.blocks) {
			val inNodeConfig = NodeConfigs[block.blockId]
				?: throw NoSuchElementException(
					"No node with id=${block.blockId} for block instance with id=${block.instanceId}"
				)

			val argValues = ArgValues(inNodeConfig.clientInfo.pypArgs.get())
			argValues.setAll(block.argValues)
			argValues.setAll(askArgValues.toArgValues(argValues.args))

			val upstream = resolveUpstream(
				block = block,
				inNodeConfig = inNodeConfig,
				created = nodes,
				attachFrom = attachFrom,
				attachOutData = attachOutData,
				attachRootId = attachRootId,
			)

			val job = inNodeConfig.clientInfo.makeJob(project, argValues.toToml(), upstream?.jobInput)
			val inNode = inNodeConfig.clientInfo.makeNode(viewport, diagram, project, job)
			nodes[block.instanceId] = inNode
			created.add(inNode)

			wireEvents(inNode)
			inNode.status = Node.Status.Changed
			diagram.addNode(inNode)

			if (upstream != null) {
				val outPort = upstream.outNode.getOutPortOrThrow(upstream.outData)
				val inPort = inNode.getInPortOrThrow(upstream.inData)
				diagram.addLink(outPort.link(inPort))
			}

			if (block.instanceId == attachRootId) {
				attachedRoot = inNode
			}
		}

		return Result(created, attachedRoot)
	}

	private fun resolveUpstream(
		block: Workflow.BlockInstance,
		inNodeConfig: NodeConfig,
		created: Map<String, Node>,
		attachFrom: Node?,
		attachOutData: NodeConfig.Data?,
		attachRootId: String?,
	): UpstreamInfo? {
		val parentInstanceId = block.parentInstanceId
		if (parentInstanceId != null) {
			val outNode = created[parentInstanceId]
				?: throw Error("no block instance found with instanceId=$parentInstanceId")
			return connection(outNode, null, inNodeConfig)
		}
		if (attachFrom != null && attachOutData != null && block.instanceId == attachRootId) {
			return connection(attachFrom, attachOutData, inNodeConfig)
		}
		return null
	}

	private fun connection(
		outNode: Node,
		preferredOutData: NodeConfig.Data?,
		inNodeConfig: NodeConfig,
	): UpstreamInfo {
		val outputs = if (preferredOutData != null) {
			listOf(preferredOutData)
		} else {
			outNode.config.outputs
		}
		val candidates = outputs.flatMap { outData ->
			inNodeConfig.inputs
				.filter { inData ->
					NodeConfigs.isCompatibleConnection(outNode.config, outData, inNodeConfig, inData)
				}
				.map { inData -> outData to inData }
		}
			.sortedByDescending { (outData, inData) -> inData.type == outData.type }
		val (outData, inData) = candidates.firstOrNull()
			?: throw Error(
				"No compatible output from block ${outNode.config.id} for inputs of ${inNodeConfig.id}"
			)
		return UpstreamInfo(
			outNode = outNode,
			outData = outData,
			inData = inData,
			jobInput = CommonJobData.DataId(
				jobId = outNode.jobId,
				dataId = outData.id
			)
		)
	}
}
