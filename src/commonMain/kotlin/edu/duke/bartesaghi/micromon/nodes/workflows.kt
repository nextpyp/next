package edu.duke.bartesaghi.micromon.nodes

import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.services.ProjectPermission
import edu.duke.bartesaghi.micromon.services.UserData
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
enum class WorkflowSource {
	System,
	User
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


/**
 * Unified workflow template for Import / export / share.
 * System templates use id `"system/{int}"`; user templates use `"$ownerId/$workflowId"`.
 */
@Serializable
data class WorkflowData(
	val id: String,
	val source: WorkflowSource,
	val owner: UserData?,
	val permissions: Set<ProjectPermission>,
	val name: String,
	val tile: String,
	val description: String?,
	val type: WorkflowType = WorkflowType.Tests,
	val blocks: List<Workflow.BlockInstance>,
	val created: Long? = null
) {

	fun toWorkflow(): Workflow =
		Workflow(
			id = 0,
			name = name,
			tile = tile,
			description = description,
			type = type,
			blocks = blocks
		)
}


/**
 * Serialize a workflow template to the same TOML shape used under `run/workflows/`.
 */
fun Workflow.toTomlFile(): String =
	buildString {
		append("name = ").append(tomlQuoted(name)).append('\n')
		if (tile != name) {
			append("tile = ").append(tomlQuoted(tile)).append('\n')
		}
		description?.trim()?.takeIf { it.isNotEmpty() }?.let { desc ->
			append("description = ").append(tomlQuoted(desc)).append('\n')
		}
		append("type = ").append(tomlQuoted(type.id)).append("\n\n")

		for (block in blocks) {
			append("[blocks.").append(block.instanceId).append("]\n")
			append("blockId = ").append(tomlQuoted(block.blockId)).append('\n')
			block.name?.trim()?.takeIf { it.isNotEmpty() }?.let { blockName ->
				append("name = ").append(tomlQuoted(blockName)).append('\n')
			}
			block.parentInstanceId?.let { parent ->
				append("parent = ").append(tomlQuoted(parent)).append('\n')
			}
			append('\n')

			val askSet = block.askArgs.toSet()
			val valueLines = block.argValues
				.lineSequence()
				.map { it.trim() }
				.filter { it.isNotEmpty() }
				.toList()
			if (askSet.isNotEmpty() || valueLines.isNotEmpty()) {
				append("[blocks.").append(block.instanceId).append(".args]\n")
				for (askArg in block.askArgs) {
					append(askArg).append(" = { ask = true }\n")
				}
				for (line in valueLines) {
					val eq = line.indexOf('=')
					if (eq <= 0) continue
					val key = line.substring(0, eq).trim()
					if (key in askSet) continue
					append(line).append('\n')
				}
				append('\n')
			}
		}
	}


private fun tomlQuoted(value: String): String =
	buildString {
		append('"')
		for (ch in value) {
			when (ch) {
				'\\' -> append("\\\\")
				'"' -> append("\\\"")
				'\n' -> append("\\n")
				'\r' -> append("\\r")
				'\t' -> append("\\t")
				else -> append(ch)
			}
		}
		append('"')
	}


/** One arg the user may mark as ask-at-import when exporting a workflow. */
@Serializable
data class WorkflowExportArgPreview(
	val instanceId: String,
	val argFullId: String,
	val displayName: String,
	val valueDisplay: String?,
	val defaultAsk: Boolean,
	/** When true, the export UI can store the literal value `"auto"` instead of ask/keep. */
	val supportsAuto: Boolean = false
)


@Serializable
data class WorkflowExportBlockPreview(
	val jobId: String,
	val instanceId: String,
	val blockId: String,
	val name: String,
	val args: List<WorkflowExportArgPreview>
)


@Serializable
data class WorkflowExportPreview(
	val inferredType: WorkflowType,
	val blocks: List<WorkflowExportBlockPreview>
)


@Serializable
data class WorkflowAskArgRef(
	val instanceId: String,
	val argFullId: String
)


@Serializable
data class WorkflowExportRequest(
	val userId: String,
	val projectId: String,
	val jobIds: List<String>,
	val name: String,
	val description: String?,
	val type: String,
	val askArgs: List<WorkflowAskArgRef>,
	/** Args to bake as the literal path/value `"auto"` (e.g. initial models / par files). */
	val autoArgs: List<WorkflowAskArgRef> = emptyList()
)


@Serializable
data class WorkflowUpdateMetaRequest(
	val ownerUserId: String,
	val workflowId: String,
	val name: String?,
	val description: String?,
	val type: String?
)


/** Preview payload for the My Workflows template editor. */
@Serializable
data class WorkflowEditArgPreview(
	val argFullId: String,
	val displayName: String,
	val valueDisplay: String?,
	/** ask | auto | keep */
	val mode: String,
	val supportsAuto: Boolean
)


@Serializable
data class WorkflowEditBlockPreview(
	val instanceId: String,
	val blockId: String,
	val name: String?,
	val parentInstanceId: String?,
	val args: List<WorkflowEditArgPreview>
)


@Serializable
data class WorkflowEditPreview(
	val ownerUserId: String,
	val workflowId: String,
	val name: String,
	val description: String?,
	val type: WorkflowType,
	val blocks: List<WorkflowEditBlockPreview>
)


@Serializable
data class WorkflowEditArgChoice(
	val argFullId: String,
	/** ask | auto | keep */
	val mode: String,
	/** Used when mode is keep (or as fallback text). */
	val value: String? = null
)


@Serializable
data class WorkflowEditBlockUpdate(
	val instanceId: String,
	val name: String?,
	val args: List<WorkflowEditArgChoice>
)


@Serializable
data class WorkflowUpdateRequest(
	val ownerUserId: String,
	val workflowId: String,
	val name: String,
	val description: String?,
	val type: String,
	val blocks: List<WorkflowEditBlockUpdate>
)
