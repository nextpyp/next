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
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.ProjectData
import edu.duke.bartesaghi.micromon.views.Viewport
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope


/** Instantiates a workflow template onto a project diagram. */
object WorkflowApply {

	data class Result(
		val created: List<Node>,
		val attachedRoot: Node?,
	)

	private data class UpstreamInfo(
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
		val rewritten = workflow.withRelionExtractBridges(attachFrom?.config?.id)
		val attachRootId = if (attachFrom != null) rewritten.singleRootOrNull()?.instanceId else null

		val configs = rewritten.blocks.associate { block ->
			block.instanceId to (
				NodeConfigs[block.blockId]
					?: throw NoSuchElementException(
						"No node with id=${block.blockId} for block instance with id=${block.instanceId}"
					)
			)
		}

		// Every server call below is a full round trip. Fetch the argument lists of all the
		// block types at once, alongside the job creation, instead of one at a time inside it;
		// each block then waits only for its own type's list (ServerVal shares the request).
		val jobs = HashMap<String, JobData>()
		val upstreams = HashMap<String, UpstreamInfo>()
		var failure: Throwable? = null
		coroutineScope {
			for (config in configs.values.distinct()) {
				launch {
					try {
						config.clientInfo.pypArgs.get()
					} catch (t: Throwable) {
						// reported again by the block that needs these args
					}
				}
			}

			// Create the jobs. A block needs only its parent's job id, so create the blocks
			// level by level, with the blocks of one level (siblings) created in parallel.
			var pending = rewritten.blocks
			while (pending.isNotEmpty() && failure == null) {
				// No destructuring (val (a, b) = ...) here: the legacy Kotlin/JS backend
				// compiles it wrongly inside coroutine lambdas.
				val ready = pending.filter { block ->
					block.parentInstanceId == null || block.parentInstanceId in jobs
				}
				val waiting = pending.filter { it !in ready }
				if (ready.isEmpty()) {
					failure = Error("no block instance found with instanceId=${waiting.first().parentInstanceId}")
					break
				}
				supervisorScope {
					ready.map { block ->
						async {
							try {
								val config = configs.getValue(block.instanceId)
								val argValues = ArgValues(config.clientInfo.pypArgs.get())
								argValues.setAll(block.argValues)
								argValues.setAll(askArgValues.toArgValues(argValues.args))
								val upstream = resolveUpstream(
									block = block,
									inNodeConfig = config,
									configs = configs,
									jobs = jobs,
									attachFrom = attachFrom,
									attachOutData = attachOutData,
									attachRootId = attachRootId,
								)
								val job = config.clientInfo.makeJob(project, argValues.toToml(), upstream?.jobInput)
								jobs[block.instanceId] = job
								if (upstream != null) {
									upstreams[block.instanceId] = upstream
								}
							} catch (t: Throwable) {
								if (failure == null) {
									failure = t
								}
							}
						}
					}.awaitAll()
				}
				pending = waiting
			}
		}

		// Add the blocks to the diagram in workflow order (parents before children),
		// including those created before a failure, since their jobs now exist.
		val nodes = HashMap<String, Node>()
		val created = ArrayList<Node>()
		var attachedRoot: Node? = null
		for (block in rewritten.blocks) {
			val job = jobs[block.instanceId] ?: continue
			val inNodeConfig = configs.getValue(block.instanceId)
			val inNode = inNodeConfig.clientInfo.makeNode(viewport, diagram, project, job)
			nodes[block.instanceId] = inNode
			created.add(inNode)

			wireEvents(inNode)
			inNode.status = Node.Status.Changed
			diagram.addNode(inNode)

			val upstream = upstreams[block.instanceId]
			if (upstream != null) {
				val outNode = block.parentInstanceId?.let { nodes.getValue(it) } ?: attachFrom!!
				val outPort = outNode.getOutPortOrThrow(upstream.outData)
				val inPort = inNode.getInPortOrThrow(upstream.inData)
				diagram.addLink(outPort.link(inPort))
			}

			if (block.instanceId == attachRootId) {
				attachedRoot = inNode
			}
		}

		failure?.let { throw it }

		return Result(created, attachedRoot)
	}

	private fun resolveUpstream(
		block: Workflow.BlockInstance,
		inNodeConfig: NodeConfig,
		configs: Map<String, NodeConfig>,
		jobs: Map<String, JobData>,
		attachFrom: Node?,
		attachOutData: NodeConfig.Data?,
		attachRootId: String?,
	): UpstreamInfo? {
		val parentInstanceId = block.parentInstanceId
		if (parentInstanceId != null) {
			val outJob = jobs[parentInstanceId]
				?: throw Error("no block instance found with instanceId=$parentInstanceId")
			return connection(configs.getValue(parentInstanceId), outJob.jobId, null, inNodeConfig)
		}
		if (attachFrom != null && attachOutData != null && block.instanceId == attachRootId) {
			return connection(attachFrom.config, attachFrom.jobId, attachOutData, inNodeConfig)
		}
		return null
	}

	private fun connection(
		outConfig: NodeConfig,
		outJobId: String,
		preferredOutData: NodeConfig.Data?,
		inNodeConfig: NodeConfig,
	): UpstreamInfo {
		val outputs = if (preferredOutData != null) {
			listOf(preferredOutData)
		} else {
			outConfig.outputs
		}
		val candidates = outputs.flatMap { outData ->
			inNodeConfig.inputs
				.filter { inData ->
					NodeConfigs.isCompatibleConnection(outConfig, outData, inNodeConfig, inData)
				}
				.map { inData -> outData to inData }
		}
			.sortedByDescending { (outData, inData) -> inData.type == outData.type }
		val (outData, inData) = candidates.firstOrNull()
			?: throw Error(
				"No compatible output from block ${outConfig.id} for inputs of ${inNodeConfig.id}"
			)
		return UpstreamInfo(
			outData = outData,
			inData = inData,
			jobInput = CommonJobData.DataId(
				jobId = outJobId,
				dataId = outData.id
			)
		)
	}
}
