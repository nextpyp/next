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

	/** Blocks with no parent inside the template. */
	fun rootBlocks(): List<Workflow.BlockInstance> =
		blocks.filter { it.parentInstanceId == null }

	/** The sole root, or null when the template is empty or has multiple roots. */
	fun singleRootOrNull(): Workflow.BlockInstance? =
		rootBlocks().singleOrNull()

	fun rootConfigOrNull(): NodeConfig? =
		singleRootOrNull()?.let { NodeConfigs[it.blockId] }

	/** Toolbar Import Workflow: every root is a data-import / source block. */
	fun isStandalone(): Boolean {
		val roots = rootBlocks()
		if (roots.isEmpty()) {
			return false
		}
		return roots.all { NodeConfigs[it.blockId]?.inputs?.isEmpty() == true }
	}

	/** Downstream Workflows section: one root that needs an upstream input. */
	fun isAttachable(): Boolean =
		rootConfigOrNull()?.inputs?.isNotEmpty() == true

	/**
	 * Compatible input on the attachable root for [outData] from [outNodeConfig],
	 * preferring an exact type match. Null when this template cannot attach there.
	 */
	fun compatibleAttachInput(
		outNodeConfig: NodeConfig,
		outData: NodeConfig.Data
	): NodeConfig.Data? {
		val rootConfig = rootConfigOrNull() ?: return null
		if (rootConfig.inputs.isEmpty()) {
			return null
		}
		return rootConfig.inputs
			.filter { inData ->
				NodeConfigs.isCompatibleConnection(outNodeConfig, outData, rootConfig, inData)
			}
			.sortedByDescending { it.type == outData.type }
			.firstOrNull()
	}

	/** Title used in attach menus: `Name (N)`. */
	fun attachableTitle(): String =
		"$name (${blocks.size})"

	/** First line of the saved description, trimmed and shortened for menus. */
	fun shortDescription(maxLen: Int = 80): String? {
		val text = description?.lineSequence()
			?.map { it.trim() }
			?.firstOrNull { it.isNotEmpty() }
			?: return null
		if (text.length <= maxLen) {
			return text
		}
		val cut = text.lastIndexOf(' ', maxLen).takeIf { it > maxLen / 2 } ?: maxLen
		return text.substring(0, cut).trimEnd() + "…"
	}

	/**
	 * Insert Particle Extraction between Particle Picking and 2D Classification.
	 * Older templates wired those blocks directly; extract is now required.
	 */
	fun withRelionExtractBridges(attachFromBlockId: String? = null): WorkflowData =
		copy(blocks = insertRelionExtractBridges(blocks, attachFromBlockId))

}


/** Attachable workflow plus the source output / root input used to wire it. */
data class CompatibleWorkflow(
	val workflow: WorkflowData,
	val outData: NodeConfig.Data,
	val inData: NodeConfig.Data
)


/** Insert [sp-relion-extract] wherever 2D Classification still follows Particle Picking. */
fun insertRelionExtractBridges(
	blocks: List<Workflow.BlockInstance>,
	attachFromBlockId: String? = null
): List<Workflow.BlockInstance> {
	if (blocks.isEmpty()) {
		return blocks
	}
	val byId = blocks.associateBy { it.instanceId }
	val usedIds = blocks.map { it.instanceId }.toMutableSet()
	val extractByKey = HashMap<String, Workflow.BlockInstance>()
	val rewritten = ArrayList<Workflow.BlockInstance>(blocks.size + 1)

	fun nextExtractId(): String {
		var id = "extract"
		var n = 2
		while (!usedIds.add(id)) {
			id = "extract_$n"
			n++
		}
		return id
	}

	for (block in blocks) {
		val parent = block.parentInstanceId?.let { byId[it] }
		val needsExtract = block.blockId == SingleParticleClass2dRefinementNodeConfig.ID
			&& (
				parent?.blockId == SingleParticlePickingNodeConfig.ID
					|| (block.parentInstanceId == null && attachFromBlockId == SingleParticlePickingNodeConfig.ID)
			)
		if (!needsExtract) {
			rewritten.add(block)
			continue
		}
		val (extractArgs, class2dArgs) = splitExtractArgValues(block.argValues)
		val extractAsk = block.askArgs.filter { it.startsWith("extract_") }
		val class2dAsk = block.askArgs.filter { !it.startsWith("extract_") }
		val key = block.parentInstanceId ?: block.instanceId
		val extract = extractByKey.getOrPut(key) {
			Workflow.BlockInstance(
				instanceId = nextExtractId(),
				blockId = SingleParticleRelionExtractNodeConfig.ID,
				name = "Particle Extraction",
				parentInstanceId = block.parentInstanceId,
				askArgs = extractAsk,
				argValues = extractArgs
			).also { rewritten.add(it) }
		}
		rewritten.add(
			block.copy(
				parentInstanceId = extract.instanceId,
				askArgs = class2dAsk,
				argValues = class2dArgs
			)
		)
	}
	return rewritten
}

private fun splitExtractArgValues(argValues: String): Pair<String, String> {
	val extract = StringBuilder()
	val rest = StringBuilder()
	for (raw in argValues.lineSequence()) {
		val line = raw.trim()
		if (line.isEmpty()) {
			continue
		}
		val key = line.substringBefore('=').trim()
		if (key.startsWith("extract_")) {
			extract.append(line).append('\n')
		} else {
			rest.append(line).append('\n')
		}
	}
	return extract.toString().trim() to rest.toString().trim()
}


fun List<WorkflowData>.standalone(): List<WorkflowData> =
	filter { it.isStandalone() }

fun List<WorkflowData>.attachable(): List<WorkflowData> =
	filter { it.isAttachable() }

/** Attachable templates whose root can consume [outData] from [outNodeConfig]. */
fun List<WorkflowData>.compatibleWith(
	outNodeConfig: NodeConfig,
	outData: NodeConfig.Data
): List<Pair<WorkflowData, NodeConfig.Data>> =
	attachable()
		.map { it.withRelionExtractBridges(outNodeConfig.id) }
		.mapNotNull { workflow ->
			workflow.compatibleAttachInput(outNodeConfig, outData)?.let { workflow to it }
		}
		.sortedBy { it.first.name }

/**
 * Attachable templates that can consume any output of [outNodeConfig].
 * One entry per workflow; prefers an exact-type match when several outputs work.
 */
fun List<WorkflowData>.compatibleWith(outNodeConfig: NodeConfig): List<CompatibleWorkflow> =
	outNodeConfig.outputs
		.flatMap { outData ->
			compatibleWith(outNodeConfig, outData).map { (workflow, inData) ->
				CompatibleWorkflow(workflow, outData, inData)
			}
		}
		.sortedByDescending { it.inData.type == it.outData.type }
		.distinctBy { it.workflow.id }
		.sortedBy { it.workflow.name }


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
