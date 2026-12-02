package edu.duke.bartesaghi.micromon.workflows

import com.mongodb.client.model.Updates.set
import com.mongodb.client.model.Updates.unset
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.jobs.jobInfo
import edu.duke.bartesaghi.micromon.mongo.*
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.nodes.SingleParticleSessionDataNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographySessionDataNodeConfig
import edu.duke.bartesaghi.micromon.nodes.Workflow
import edu.duke.bartesaghi.micromon.nodes.WorkflowAskArgRef
import edu.duke.bartesaghi.micromon.nodes.WorkflowData
import edu.duke.bartesaghi.micromon.nodes.WorkflowEditArgChoice
import edu.duke.bartesaghi.micromon.nodes.WorkflowEditArgPreview
import edu.duke.bartesaghi.micromon.nodes.WorkflowEditBlockPreview
import edu.duke.bartesaghi.micromon.nodes.WorkflowEditBlockUpdate
import edu.duke.bartesaghi.micromon.nodes.WorkflowEditPreview
import edu.duke.bartesaghi.micromon.nodes.WorkflowExportArgPreview
import edu.duke.bartesaghi.micromon.nodes.WorkflowExportBlockPreview
import edu.duke.bartesaghi.micromon.nodes.WorkflowExportPreview
import edu.duke.bartesaghi.micromon.nodes.WorkflowSource
import edu.duke.bartesaghi.micromon.nodes.WorkflowType
import edu.duke.bartesaghi.micromon.pyp.Arg
import edu.duke.bartesaghi.micromon.pyp.ArgInput
import edu.duke.bartesaghi.micromon.pyp.ArgType
import edu.duke.bartesaghi.micromon.pyp.ArgValues
import edu.duke.bartesaghi.micromon.pyp.toArgValues
import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.services.ProjectPermission
import edu.duke.bartesaghi.micromon.services.UserData
import io.kvision.remote.ServiceException
import org.bson.Document
import org.bson.types.ObjectId
import java.time.Instant


/**
 * File args whose paths can be resolved from upstream outputs when the block of type [blockId] runs.
 * An arg whose `allow_auto` names blocks takes "auto" only in those blocks: the others give pyp
 * nothing to resolve it from (sva_parfile = "auto" failed STA centering before pyp resolved it there).
 * Args without such a list keep the rule by input type: pyp resolves several of them without
 * declaring `allow_auto` (csp_tomo_free_parfile_tomo, sharpen_mask).
 */
fun Arg.supportsWorkflowAuto(blockId: String): Boolean {
	val blockIds = allowAutoBlockIds
	if (blockIds != null) {
		return (NodeConfigs[blockId]?.configId ?: blockId) in blockIds
	}
	return fullId in setOf("detect_milo_read_patches", "detect_milo_patch_coordinates", "detect_milo_model") ||
	when (input) {
		is ArgInput.InitialModel,
		is ArgInput.ParFile,
		is ArgInput.TxtFile,
		is ArgInput.HalfMap -> true
		else -> false
	}
}


private fun parseKeepValue(arg: Arg, raw: String): Any {
	val trimmed = raw.trim().removeSurrounding("\"")
	return when (arg.type) {
		is ArgType.TBool -> when (trimmed.lowercase()) {
			"true" -> true
			"false" -> false
			else -> throw ServiceException("Expected true/false for `${arg.fullId}`")
		}
		is ArgType.TInt -> trimmed.toLongOrNull()
			?: throw ServiceException("Expected an integer for `${arg.fullId}`")
		is ArgType.TFloat -> trimmed.toDoubleOrNull()
			?: throw ServiceException("Expected a number for `${arg.fullId}`")
		is ArgType.TFloat2 -> {
			val cleaned = trimmed
				.removePrefix("(").removeSuffix(")")
				.removePrefix("[").removeSuffix("]")
			val parts = cleaned.split(',').map { it.trim() }
			if (parts.size != 2) {
				throw ServiceException("Expected [x, y] for `${arg.fullId}`")
			}
			val x = parts[0].toDoubleOrNull()
				?: throw ServiceException("Expected [x, y] for `${arg.fullId}`")
			val y = parts[1].toDoubleOrNull()
				?: throw ServiceException("Expected [x, y] for `${arg.fullId}`")
			x to y
		}
		is ArgType.TStr, is ArgType.TEnum, is ArgType.TPath -> trimmed
	}
}

class UserWorkflow(
	val userId: String,
	val workflowId: String,
	var name: String,
	var tile: String,
	var description: String?,
	var type: WorkflowType,
	var blocks: List<Workflow.BlockInstance>,
	val created: Instant,
	val readerUserIds: Set<String> = emptySet()
) {

	constructor(doc: Document) : this(
		userId = doc.getString("userId"),
		workflowId = doc.getString("workflowId"),
		name = doc.getString("name"),
		tile = doc.getString("tile") ?: doc.getString("name"),
		description = doc.getString("description"),
		type = WorkflowType[doc.getString("type") ?: WorkflowType.Tests.id],
		blocks = doc.getListOfDocuments("blocks")
			?.map { blockInstanceFromDoc(it) }
			?: emptyList(),
		created = Instant.ofEpochMilli(doc.getLong("created")),
		readerUserIds = doc.getKeySet("readerUserIds")
			.map { it.fromMongoSafeKey() }
			.toSet()
	)

	companion object {

		const val SYSTEM_PREFIX = "system/"

		fun systemId(intId: Int): String =
			"$SYSTEM_PREFIX$intId"

		fun parseId(id: String): ParsedId =
			when {
				id.startsWith(SYSTEM_PREFIX) -> {
					val n = id.removePrefix(SYSTEM_PREFIX).toIntOrNull()
						?: throw ServiceException("Invalid system workflow id: $id")
					ParsedId.System(n)
				}
				else -> {
					val slash = id.indexOf('/')
					if (slash <= 0 || slash >= id.length - 1) {
						throw ServiceException("Invalid workflow id: $id")
					}
					ParsedId.User(id.substring(0, slash), id.substring(slash + 1))
				}
			}

		sealed class ParsedId {
			data class System(val intId: Int) : ParsedId()
			data class User(val userId: String, val workflowId: String) : ParsedId()
		}

		fun makeId(name: String): String {
			val base = name.toSafeFileName()
			val suffix = ObjectId().toStringId().take(8)
			return "$base-$suffix"
		}

		fun get(userId: String, workflowId: String): UserWorkflow? =
			Database.instance.userWorkflows.getWorkflow(userId, workflowId)

		fun setReader(userId: String, workflowId: String, readerUserId: String) {
			Database.instance.userWorkflows.update(userId, workflowId,
				set("readerUserIds.${readerUserId.toMongoSafeKey()}", true)
			)
			Database.instance.workflowReaders.set(readerUserId, userId, workflowId)
		}

		fun unsetReader(userId: String, workflowId: String, readerUserId: String) {
			Database.instance.userWorkflows.update(userId, workflowId,
				unset("readerUserIds.${readerUserId.toMongoSafeKey()}")
			)
			Database.instance.workflowReaders.unset(readerUserId, userId, workflowId)
		}

		fun inferType(blockIds: List<String>): WorkflowType {
			val tomo = blockIds.count { it.startsWith("tomo-") }
			val sp = blockIds.count { it.startsWith("sp-") }
			return when {
				tomo > 0 && sp == 0 -> WorkflowType.Tomography
				sp > 0 && tomo == 0 -> WorkflowType.SingleParticle
				else -> WorkflowType.Tests
			}
		}

		private fun rejectUnsupportedBlock(blockId: String) {
			when (blockId) {
				SingleParticleSessionDataNodeConfig.ID,
				TomographySessionDataNodeConfig.ID -> throw ServiceException(
					"Session import blocks cannot be exported into workflows"
				)
			}
		}

		private fun instanceIdFor(name: String, used: MutableSet<String>): String {
			var base = name.lowercase()
				.replace(Regex("[^a-z0-9]+"), "_")
				.trim('_')
				.ifEmpty { "block" }
			var id = base
			var n = 2
			while (!used.add(id)) {
				id = "${base}_$n"
				n++
			}
			return id
		}

		/**
		 * Order selected jobs so parents appear before children.
		 * Upstream jobs outside the selection are treated as absent parents.
		 */
		fun topologicalOrder(jobs: List<Job>, selectedIds: Set<String>): List<Job> {
			val byId = jobs.associateBy { it.idOrThrow }
			val indegree = HashMap<String, Int>()
			val children = HashMap<String, MutableList<String>>()
			for (job in jobs) {
				indegree[job.idOrThrow] = 0
			}
			for (job in jobs) {
				val parentIds = job.inputs.jobIds()
					.filter { it in selectedIds }
					.distinct()
				for (parentId in parentIds) {
					children.getOrPut(parentId) { ArrayList() }.add(job.idOrThrow)
					indegree[job.idOrThrow] = (indegree[job.idOrThrow] ?: 0) + 1
				}
			}
			val queue = ArrayDeque(jobs.filter { (indegree[it.idOrThrow] ?: 0) == 0 }.map { it.idOrThrow })
			val ordered = ArrayList<Job>()
			while (queue.isNotEmpty()) {
				val id = queue.removeAt(0)
				val job = byId[id] ?: continue
				ordered.add(job)
				for (childId in children[id].orEmpty()) {
					val next = (indegree[childId] ?: 0) - 1
					indegree[childId] = next
					if (next == 0) {
						queue.add(childId)
					}
				}
			}
			if (ordered.size != jobs.size) {
				throw ServiceException("Selected blocks contain a cycle and cannot be exported as a workflow")
			}
			return ordered
		}

		private fun loadSelectedJobs(projectUserId: String, projectId: String, jobIds: List<String>): List<Job> {
			if (jobIds.isEmpty()) {
				throw ServiceException("Select at least one block to export")
			}
			val selectedIds = jobIds.toSet()
			val jobs = jobIds.map { jobId ->
				val job = Job.fromIdOrThrow(jobId)
				if (job.userId != projectUserId || job.projectId != projectId) {
					throw ServiceException("Block $jobId is not in this project")
				}
				rejectUnsupportedBlock(job.baseConfig.id)
				job
			}
			return topologicalOrder(jobs, selectedIds)
		}

		private fun parentInstanceId(
			job: Job,
			selectedIds: Set<String>,
			jobIdToInstanceId: Map<String, String>
		): String? {
			val upstreamInSelection = job.inputs.jobIds()
				.filter { it in selectedIds }
				.distinct()
			return when (upstreamInSelection.size) {
				0 -> null
				1 -> jobIdToInstanceId[upstreamInSelection.first()]
				else -> throw ServiceException(
					"Block \"${job.name}\" has multiple parents in the selection; workflows support a single parent link"
				)
			}
		}

		private fun argValuesFor(job: Job): ArgValues {
			val args = job.baseConfig.jobInfo.args()
			val values = ArgValues(args)
			val toml = job.newestArgValues()
			if (toml != null) {
				values.setAll(toml.toArgValues(args))
			}
			return values
		}

		fun previewExport(projectUserId: String, projectId: String, jobIds: List<String>): WorkflowExportPreview {
			val ordered = loadSelectedJobs(projectUserId, projectId, jobIds)
			val selectedIds = ordered.map { it.idOrThrow }.toSet()
			val usedIds = HashSet<String>()
			val jobIdToInstanceId = LinkedHashMap<String, String>()
			for (job in ordered) {
				jobIdToInstanceId[job.idOrThrow] = instanceIdFor(job.name, usedIds)
			}

			val blocks = ordered.map { job ->
				val instanceId = jobIdToInstanceId.getValue(job.idOrThrow)
				// Validate parent mapping early so preview fails the same way as export.
				parentInstanceId(job, selectedIds, jobIdToInstanceId)
				val values = argValuesFor(job)
				val argPreviews = values.entries.map { (arg, value) ->
					val supportsAuto = arg.supportsWorkflowAuto(job.baseConfig.id)
					WorkflowExportArgPreview(
						instanceId = instanceId,
						argFullId = arg.fullId,
						displayName = arg.name,
						valueDisplay = value?.toString(),
						// Paths without an "auto" option should prompt at import by default.
						// Auto-capable file args (initial model / par file) default to "auto" in the UI.
						defaultAsk = !supportsAuto && arg.type is ArgType.TPath,
						supportsAuto = supportsAuto
					)
				}
				WorkflowExportBlockPreview(
					jobId = job.idOrThrow,
					instanceId = instanceId,
					blockId = job.baseConfig.id,
					name = job.name,
					args = argPreviews
				)
			}

			return WorkflowExportPreview(
				inferredType = inferType(ordered.map { it.baseConfig.id }),
				blocks = blocks
			)
		}

		fun exportFromJobs(
			ownerUserId: String,
			projectUserId: String,
			projectId: String,
			jobIds: List<String>,
			name: String,
			description: String?,
			type: WorkflowType,
			askArgs: List<WorkflowAskArgRef>,
			autoArgs: List<WorkflowAskArgRef> = emptyList()
		): UserWorkflow {
			val trimmedName = name.trim()
			if (trimmedName.isEmpty()) {
				throw ServiceException("Workflow name is required")
			}

			val ordered = loadSelectedJobs(projectUserId, projectId, jobIds)
			val selectedIds = ordered.map { it.idOrThrow }.toSet()
			val usedIds = HashSet<String>()
			val jobIdToInstanceId = LinkedHashMap<String, String>()
			for (job in ordered) {
				jobIdToInstanceId[job.idOrThrow] = instanceIdFor(job.name, usedIds)
			}

			val askByInstance = askArgs.groupBy({ it.instanceId }, { it.argFullId })
				.mapValues { (_, v) -> v.toSet() }
			val autoByInstance = autoArgs.groupBy({ it.instanceId }, { it.argFullId })
				.mapValues { (_, v) -> v.toSet() }

			val blocks = ordered.map { job ->
				val instanceId = jobIdToInstanceId.getValue(job.idOrThrow)
				val values = argValuesFor(job)
				val askSet = askByInstance[instanceId].orEmpty()
				val autoSet = autoByInstance[instanceId].orEmpty()
				val kept = ArgValues(values.args)
				val askList = ArrayList<String>()
				for ((arg, value) in values.entries) {
					when {
						arg.fullId in askSet -> askList.add(arg.fullId)
						arg.fullId in autoSet -> {
							if (!arg.supportsWorkflowAuto(job.baseConfig.id)) {
								throw ServiceException("Argument `${arg.fullId}` does not support auto in block `$instanceId`")
							}
							kept[arg] = "auto"
						}
						else -> kept[arg] = value
					}
				}
				if (NodeConfigs[job.baseConfig.id] == null) {
					throw ServiceException("Unknown block type: ${job.baseConfig.id}")
				}
				Workflow.BlockInstance(
					instanceId = instanceId,
					blockId = job.baseConfig.id,
					name = job.name,
					parentInstanceId = parentInstanceId(job, selectedIds, jobIdToInstanceId),
					askArgs = askList,
					argValues = kept.toToml()
				)
			}

			// ensure parents are defined earlier (same rule as TOML loader)
			val seen = HashSet<String>()
			for (block in blocks) {
				seen.add(block.instanceId)
				val parent = block.parentInstanceId
				if (parent != null && parent !in seen) {
					throw ServiceException("Parent block `$parent` must appear before `${block.instanceId}`")
				}
			}

			val workflowId = makeId(trimmedName)
			val created = Instant.now()
			val workflow = UserWorkflow(
				userId = ownerUserId,
				workflowId = workflowId,
				name = trimmedName,
				tile = trimmedName,
				description = description?.trim()?.takeIf { it.isNotEmpty() },
				type = type,
				blocks = blocks,
				created = created
			)
			workflow.create()
			return workflow
		}
	}

	fun create() {
		Database.instance.userWorkflows.create(userId, workflowId) {
			set("name", name)
			set("tile", tile)
			set("description", description)
			set("type", type.id)
			set("blocks", blocks.map { it.toDoc() })
			set("created", created.toEpochMilli())
		}
	}

	fun delete() {
		for (readerUserId in readerUserIds) {
			Database.instance.workflowReaders.unset(readerUserId, userId, workflowId)
		}
		Database.instance.userWorkflows.delete(userId, workflowId)
	}

	fun updateMeta(newName: String?, newDescription: String?, newType: WorkflowType?) {
		newName?.trim()?.takeIf { it.isNotEmpty() }?.let { name = it; tile = it }
		if (newDescription != null) {
			description = newDescription.trim().takeIf { it.isNotEmpty() }
		}
		if (newType != null) {
			type = newType
		}
		Database.instance.userWorkflows.update(userId, workflowId,
			set("name", name),
			set("tile", tile),
			set("description", description),
			set("type", type.id)
		)
	}

	/**
	 * Update metadata and per-block arg policies/values. Topology (instance ids, block types,
	 * parents, order) is fixed — only names and args change.
	 */
	fun updateContent(
		newName: String,
		newDescription: String?,
		newType: WorkflowType,
		blockUpdates: List<WorkflowEditBlockUpdate>
	) {
		val trimmedName = newName.trim()
		if (trimmedName.isEmpty()) {
			throw ServiceException("Workflow name is required")
		}
		if (blockUpdates.size != blocks.size) {
			throw ServiceException("Block list does not match this workflow")
		}

		val pypArgs = Backend.instance.pypArgsWithMicromon
		val byId = blockUpdates.associateBy { it.instanceId }
		val expectedIds = blocks.map { it.instanceId }.toSet()
		if (byId.keys != expectedIds) {
			throw ServiceException("Block list does not match this workflow")
		}
		val rebuilt = ArrayList<Workflow.BlockInstance>(blocks.size)
		for (existing in blocks) {
			val update = byId[existing.instanceId]
				?: throw ServiceException("Missing update for block `${existing.instanceId}`")
			val askList = ArrayList<String>()
			val kept = ArgValues(pypArgs)
			for (choice in update.args) {
				val arg = pypArgs.arg(choice.argFullId)
					?: throw ServiceException("Unknown argument `${choice.argFullId}` on block `${existing.instanceId}`")
				when (choice.mode.lowercase()) {
					"ask" -> askList.add(arg.fullId)
					"auto" -> {
						if (!arg.supportsWorkflowAuto(existing.blockId)) {
							throw ServiceException("Argument `${arg.fullId}` does not support auto in block `${existing.instanceId}`")
						}
						kept[arg] = "auto"
					}
					"keep" -> {
						val raw = choice.value?.trim().orEmpty()
						if (raw.isEmpty()) {
							throw ServiceException("Kept argument `${arg.fullId}` needs a value")
						}
						try {
							kept[arg] = parseKeepValue(arg, raw)
						} catch (t: ServiceException) {
							throw t
						} catch (t: Throwable) {
							throw ServiceException("Invalid value for `${arg.fullId}`: ${t.message ?: "bad value"}")
						}
					}
					else -> throw ServiceException("Invalid arg mode `${choice.mode}` for `${choice.argFullId}`")
				}
			}
			rebuilt.add(
				Workflow.BlockInstance(
					instanceId = existing.instanceId,
					blockId = existing.blockId,
					name = update.name?.trim()?.takeIf { it.isNotEmpty() } ?: existing.name,
					parentInstanceId = existing.parentInstanceId,
					askArgs = askList,
					argValues = kept.toToml()
				)
			)
		}

		name = trimmedName
		tile = trimmedName
		description = newDescription?.trim()?.takeIf { it.isNotEmpty() }
		type = newType
		blocks = rebuilt

		Database.instance.userWorkflows.update(userId, workflowId,
			set("name", name),
			set("tile", tile),
			set("description", description),
			set("type", type.id),
			set("blocks", blocks.map { it.toDoc() })
		)
	}

	fun toEditPreview(): WorkflowEditPreview {
		val pypArgs = Backend.instance.pypArgsWithMicromon
		val blockPreviews = blocks.map { block ->
			val values = try {
				block.argValues.toArgValues(pypArgs)
			} catch (t: Throwable) {
				ArgValues(pypArgs)
			}
			val askSet = block.askArgs.toSet()
			val argIds = LinkedHashSet<String>()
			argIds.addAll(block.askArgs)
			for ((arg, _) in values.entries) {
				argIds.add(arg.fullId)
			}

			val argPreviews = argIds.mapNotNull { fullId ->
				val arg = pypArgs.arg(fullId) ?: return@mapNotNull null
				val value = values[arg]
				val valueStr = when (value) {
					is Pair<*, *> -> "[${value.first}, ${value.second}]"
					else -> value?.toString()
				}
				val supportsAuto = arg.supportsWorkflowAuto(block.blockId)
				val mode = when {
					fullId in askSet -> "ask"
					supportsAuto && valueStr == "auto" -> "auto"
					else -> "keep"
				}
				WorkflowEditArgPreview(
					argFullId = fullId,
					displayName = arg.name,
					valueDisplay = valueStr,
					mode = mode,
					supportsAuto = supportsAuto
				)
			}
			WorkflowEditBlockPreview(
				instanceId = block.instanceId,
				blockId = block.blockId,
				name = block.name,
				parentInstanceId = block.parentInstanceId,
				args = argPreviews
			)
		}
		return WorkflowEditPreview(
			ownerUserId = userId,
			workflowId = workflowId,
			name = name,
			description = description,
			type = type,
			blocks = blockPreviews
		)
	}

	fun toData(viewer: User?): WorkflowData {
		val ownerData = Database.instance.users.getUser(userId)
			?.toData()
			?: UserData(userId, "(Unknown)")
		return WorkflowData(
			id = UserWorkflows.id(userId, workflowId),
			source = WorkflowSource.User,
			owner = ownerData,
			permissions = viewer.permissions(this),
			name = name,
			tile = tile,
			description = description,
			type = type,
			blocks = blocks,
			created = created.toEpochMilli()
		)
	}
}
