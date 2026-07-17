package edu.duke.bartesaghi.micromon.nodes

import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import kotlinx.serialization.Serializable


@Serializable
enum class WorkflowType(val id: String, val displayName: String) {

	SingleParticle("spr", "Single-particle"),
	Tomography("tomo", "Tomography"),
	Tests("tests", "Tests");

	companion object {

		operator fun get(id: String): WorkflowType =
			values().find { it.id.equals(id, ignoreCase = true) }
				?: throw IllegalArgumentException("unrecognized workflow type: $id")
	}
}


@Serializable
data class Workflow(
	val id: Int,
	val name: String,
	/** UI grouping label; defaults to [name] when not set in the workflow file */
	val tile: String,
	val description: String?,
	/** UI category; defaults to [WorkflowType.Tests] when not set in the workflow file */
	val type: WorkflowType = WorkflowType.Tests,
	/** listed in block insertion order */
	val blocks: List<BlockInstance>
) {

	@Serializable
	data class BlockInstance(
		/** uniquely identifies the block instance in the workflow */
		val instanceId: String,
		/** references an ID field from the hard-coded set of ___NodeConfig objects */
		val blockId: String,
		val name: String?,
		val parentInstanceId: String?,
		val askArgs: List<String>,
		val argValues: ArgValuesToml
	)
}
