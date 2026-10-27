package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.Viewport
import js.micromondiagrams.MicromonDiagrams
import kotlin.reflect.KClass


/**
 * A bridge from the common node definitions to the client-side node definitions
 */
interface NodeClientInfo {

	val config: NodeConfig
	val type: MicromonDiagrams.NodeType
	val jobClass: KClass<out JobData>?
	val urlFragment: String?

	val urlFragmentOrThrow: String get() =
		urlFragment
			?: throw NoSuchElementException("block ${config.id} has no URL fragment")

	/** create a node from nothing but new user input */
	fun showImportForm(viewport: Viewport, diagram: Diagram, project: ProjectData, copyFrom: Node?, callback: (Node) -> Unit) {
		// no implementation by default
	}

	/** create a node from new user input, and the output of another node */
	suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
		// no implementation by default
	}

	/**
	 * Create a new import block on the server with default arguments and return the diagram node.
	 */
	suspend fun createImportBlock(
		viewport: Viewport,
		diagram: Diagram,
		project: ProjectData,
	): Node {
		val job = makeJob(project, "", null)
		return makeNode(viewport, diagram, project, job)
	}

	/**
	 * Create a new block connected to [input] on the server with default arguments.
	 */
	suspend fun createUseDataBlock(
		viewport: Viewport,
		diagram: Diagram,
		project: ProjectData,
		input: CommonJobData.DataId,
	): Node {
		val argValues = newArgValues(project, input)
		val job = makeJob(project, argValues, input)
		return makeNode(viewport, diagram, project, job)
	}

	/**
	 * Create a copy of [copyFrom] on the server and return the new diagram node.
	 * Used when copying from the project page so the new block stays on the diagram.
	 */
	suspend fun copyBlock(
		viewport: Viewport,
		diagram: Diagram,
		project: ProjectData,
		input: CommonJobData.DataId?,
		copyFrom: Node,
		onCopyFiles: () -> Unit = {},
		onTransfer: (ProjectTransferData) -> Unit = {},
	): Node {
		// `input` is the live upstream socket. The clone keeps that link when the
		// upstream block is not itself being copied.
		if (input != null && copyFrom.baseJob.common.inputs.values.none { it?.jobId == input.jobId }) {
			// still copy; the server rewrites inputs from the saved block
		}
		val options = edu.duke.bartesaghi.micromon.components.CopyBlocksDialog.ask(listOf(copyFrom))
			?: throw edu.duke.bartesaghi.micromon.components.TransferCancelled()
		if (options.copyFiles) onCopyFiles()
		val result = Services.projectTransfers.startClone(ProjectCloneRequest(
			userId = project.owner.id,
			projectId = project.projectId,
			jobIds = listOf(copyFrom.jobId),
			copyFiles = options.copyFiles,
			copyParticlesToManual = options.copyParticlesToManual,
			slurmValues = options.slurmValues
		))
		result.transfer?.let(onTransfer)
		val cloned = result.jobs.single()
		val job = JobData.deserialize(cloned.job)
		return makeNode(viewport, diagram, project, job).also { node ->
			node.hasNotes = copyFrom.hasNotes
			if (job.common.transferId != null) {
				node.indicateTransfer("Copying files…")
			}
		}
	}

	/** create a job on the server, optionally with an input from another node */
	suspend fun makeJob(project: ProjectData, argValues: ArgValuesToml, input: CommonJobData.DataId?): JobData

	/** load the job data from the server */
	suspend fun getJob(jobId: String): JobData

	fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData): Node

	val pypArgs: ServerVal<Args>

	suspend fun newArgValues(project: ProjectData, input: CommonJobData.DataId): ArgValuesToml =
		Services.projects.newArgValues(project.owner.id, project.projectId, input, config.id)
}
