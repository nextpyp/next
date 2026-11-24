package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.jobs.JobDataLoadContext
import edu.duke.bartesaghi.micromon.jobs.Jobs
import edu.duke.bartesaghi.micromon.jobs.jobInfo
import edu.duke.bartesaghi.micromon.mongo.authJobOrThrow
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.ktor.application.ApplicationCall
import io.kvision.remote.DummyWsSessionModule
import io.kvision.remote.ServiceException
import io.kvision.remote.injector
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import kotlinx.serialization.serializer
import org.reflections.Reflections
import org.reflections.scanners.Scanners
import java.lang.reflect.InvocationTargetException
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.KParameter
import kotlin.reflect.KType
import kotlin.reflect.full.callSuspendBy
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.full.withNullability
import kotlin.reflect.jvm.jvmErasure


actual class ProjectJobsService : IProjectJobsService {

	@Inject
	lateinit var call: ApplicationCall

	override suspend fun blockTypes(): List<BlockTypeData> = sanitizeExceptions {

		call.authOrThrow()

		return NodeConfigs.nodes
			.filter { it.enabled && BlockServices[it] != null }
			.map { config ->
				BlockTypeData(
					blockId = config.id,
					configId = config.configId,
					name = config.name,
					isSource = config.inputs.isEmpty(),
					inputs = config.inputs.map { it.toBlockDataType() },
					outputs = config.outputs.map { it.toBlockDataType() }
				)
			}
	}

	override suspend fun argsSchema(blockId: String): String = sanitizeExceptions {

		call.authOrThrow()

		return blockConfigOrThrow(blockId).jobInfo.args().toJson()
	}

	override suspend fun list(userId: String, projectId: String): List<JobSummary> = sanitizeExceptions {

		val user = call.authOrThrow()
		val project = user.authProjectOrThrow(ProjectPermission.Read, userId, projectId)
		val jobs = Job.allFromProject(userId, projectId)

		return JobDataLoadContext.use(skipFilesystemCounts = true, jobs = jobs, project = project) {
			jobs.map { it.summary() }
		}
	}

	override suspend fun get(jobId: String): JobSummary = sanitizeExceptions {

		val user = call.authOrThrow()
		val job = user.jobOrThrow(ProjectPermission.Read, jobId)

		return job.summary()
	}

	override suspend fun runs(userId: String, projectId: String): List<ProjectRunData> = sanitizeExceptions {

		val user = call.authOrThrow()
		val project = user.authProjectOrThrow(ProjectPermission.Read, userId, projectId)

		return project.getRuns().map { it.toData() }
	}

	override suspend fun newArgValues(userId: String, projectId: String, inData: DataRef, blockId: String): ArgValuesToml = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Read, userId, projectId)
		user.jobOrThrow(ProjectPermission.Read, inData.jobId)

		return blockConfigOrThrow(blockId).jobInfo.newArgValues(inData.toDataId()).toToml()
	}

	override suspend fun add(
		userId: String,
		projectId: String,
		blockId: String,
		input: DataRef?,
		values: ArgValuesToml,
		extraArgs: String?
	): JobSummary = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val config = blockConfigOrThrow(blockId)
		val block = BlockServices[config]
			?: throw ServiceException("block type $blockId can't be added here")

		if (config.inputs.isEmpty()) {
			if (input != null) {
				throw ServiceException("block type $blockId is a source, and takes no input")
			}
		} else {
			if (input == null) {
				throw ServiceException("block type $blockId needs an input: one of ${config.inputs.map { it.id }}")
			}
		}

		if (input != null) {
			val upstream = user.jobOrThrow(ProjectPermission.Read, input.jobId)
			if (upstream.userId != userId || upstream.projectId != projectId) {
				throw ServiceException("the input must come from a block in the same project")
			}

			// the website only offers valid connections, so check them here too
			val output = upstream.baseConfig.outputs.find { it.id == input.dataId }
				?: throw ServiceException(
					"block ${input.jobId} has no output ${input.dataId}: one of ${upstream.baseConfig.outputs.map { it.id }}"
				)
			if (config.inputs.none { it.type == output.type }) {
				throw ServiceException(
					"block type $blockId can't take ${output.type.displayName} from ${input.dataId}: "
						+ "it takes ${config.inputs.map { it.type.displayName }}"
				)
			}
		}

		val extras = parseExtraArgs(extraArgs)

		// build the arguments for the block's own create function
		val callArgs = HashMap<KParameter,Any?>()
		val usedExtras = HashSet<String>()
		for (param in block.create.parameters) {
			when {
				param.kind == KParameter.Kind.INSTANCE -> Unit // set when called
				param.type.jvmErasure == CommonJobData.DataId::class -> callArgs[param] = input?.toDataId()
				param.type == block.argsType -> callArgs[param] = block.decodeArgs(
					buildJsonObject {
						put("values", values)
						for ((key, value) in extras) {
							if (key in block.argsFields) {
								put(key, value)
								usedExtras.add(key)
							}
						}
					}
				)
				param.name == "userId" -> callArgs[param] = userId
				param.name == "projectId" -> callArgs[param] = projectId
				param.name in extras -> {
					callArgs[param] = decodeJson(serializer(param.type), extras.getValue(param.name!!), param.name!!)
					usedExtras.add(param.name!!)
				}
				param.isOptional -> Unit // keep the default
				param.type.isMarkedNullable -> callArgs[param] = null
				else -> throw ServiceException("block type $blockId needs `${param.name}` in extraArgs")
			}
		}
		checkUnusedExtras(extras.keys - usedExtras, block)

		// some sources (eg session imports) take no args when created, so apply any values with an edit after
		val createTakesArgs = block.create.parameters.any { it.type == block.argsType }
		val editValuesAfter = !createTakesArgs && values.isNotBlank()
		if (editValuesAfter && block.edit == null) {
			throw ServiceException("block type $blockId takes no parameters when added")
		}

		val data = block.call(call, block.create, callArgs) as JobData

		if (editValuesAfter) {
			return edit(data.common.jobId, values, null)
		}

		return user.authJobOrThrow(ProjectPermission.Read, data.common.jobId).summary()
	}

	override suspend fun edit(jobId: String, values: ArgValuesToml, extraArgs: String?): JobSummary = sanitizeExceptions {

		val user = call.authOrThrow()
		val job = user.jobOrThrow(ProjectPermission.Write, jobId)
		val block = BlockServices[job.baseConfig]
			?: throw ServiceException("blocks of type ${job.baseConfig.id} can't be edited here")
		val edit = block.edit
			?: throw ServiceException("blocks of type ${job.baseConfig.id} can't be edited here")

		val extras = parseExtraArgs(extraArgs)
		checkUnusedExtras(extras.keys - block.argsFields, block)

		// start from the newest args, so block-specific fields left out are kept
		val newArgs = buildJsonObject {
			block.newestArgsJson(job)?.let { newest ->
				for ((key, value) in newest) {
					put(key, value)
				}
			}
			put("values", values)
			for ((key, value) in extras) {
				put(key, value)
			}
		}

		val callArgs = HashMap<KParameter,Any?>()
		for (param in edit.parameters) {
			when {
				param.kind == KParameter.Kind.INSTANCE -> Unit
				param.name == "jobId" -> callArgs[param] = jobId
				else -> callArgs[param] = block.decodeArgs(newArgs)
			}
		}
		block.call(call, edit, callArgs)

		return user.authJobOrThrow(ProjectPermission.Read, jobId).summary()
	}

	override suspend fun rename(jobId: String, name: String): JobSummary = sanitizeExceptions {

		val user = call.authOrThrow()
		val job = user.jobOrThrow(ProjectPermission.Write, jobId)

		val oldName = job.name
		job.name = name
		Job.saveName(jobId, name)
		LinkTree.jobRenamed(Project.getOrThrow(job), oldName, job)

		return job.summary()
	}

	private fun blockConfigOrThrow(blockId: String): NodeConfig =
		NodeConfigs[blockId]
			?: throw ServiceException("unknown block type: $blockId")

	private fun NodeConfig.Data.toBlockDataType() =
		BlockDataType(
			dataId = id,
			type = type.name,
			typeName = type.displayName
		)

	private fun Job.summary(): JobSummary {
		val common = commonData()
		val extras = BlockServices[baseConfig]
			?.newestArgsJson(this)
			?.let { JsonObject(it - "values") }
			?.takeIf { it.isNotEmpty() }
		return JobSummary(
			jobId = common.jobId,
			jobNumber = common.jobNumber,
			name = common.name,
			blockId = baseConfig.id,
			path = common.path,
			stale = common.stale,
			changed = isChanged(),
			inputs = baseConfig.inputs.map { JobInput(it.id, common.inputs[it.id]?.toRef()) },
			finishedValues = finishedArgValues(),
			newestValues = newestArgValues(),
			extraArgs = extras?.toString()
		)
	}

	private fun parseExtraArgs(extraArgs: String?): Map<String,JsonElement> {
		if (extraArgs.isNullOrBlank()) {
			return emptyMap()
		}
		val element = try {
			Json.parseToJsonElement(extraArgs)
		} catch (ex: SerializationException) {
			throw ServiceException("extraArgs is not valid JSON: ${ex.message}")
		}
		return element as? JsonObject
			?: throw ServiceException("extraArgs must be a JSON object")
	}

	private fun checkUnusedExtras(unused: Set<String>, block: BlockServices.Entry) {
		if (unused.isNotEmpty()) {
			throw ServiceException("unknown extraArgs $unused, this block type accepts ${block.argsFields - "values"}")
		}
	}
}


/**
 * Like authJobOrThrow, but says so when the block doesn't exist,
 * instead of an internal error, since apps pass ids that may be wrong.
 */
private fun User.jobOrThrow(permission: ProjectPermission, jobId: String): Job {
	Job.fromId(jobId)
		?: throw ServiceException("no block with id $jobId")
	return authJobOrThrow(permission, jobId)
}

private fun DataRef.toDataId() =
	CommonJobData.DataId(jobId, dataId)

private fun CommonJobData.DataId.toRef() =
	DataRef(jobId, dataId)


private val json = Json {
	ignoreUnknownKeys = true
	encodeDefaults = true
}

private fun decodeJson(serializer: KSerializer<Any?>, element: JsonElement, what: String): Any? =
	try {
		json.decodeFromJsonElement(serializer, element)
	} catch (ex: SerializationException) {
		throw ServiceException("invalid $what: ${ex.message}")
	} catch (ex: IllegalArgumentException) {
		throw ServiceException("invalid $what: ${ex.message}")
	}


/**
 * Finds each block type's own service, so generic requests can go through the same
 * code (and checks) as the website's requests for that block.
 */
private object BlockServices {

	class Entry(
		val serviceClass: KClass<*>,
		/** addNode() for most blocks, import() for sources */
		val create: KFunction<*>,
		val edit: KFunction<*>?,
		val argsType: KType
	) {

		private val argsSerializer = serializer(argsType)

		private val argsParams = (argsType.classifier as KClass<*>).primaryConstructor
			?.parameters
			?: emptyList()

		val argsFields: Set<String> = argsParams.mapNotNull { it.name }.toSet()

		fun decodeArgs(obj: JsonObject): Any? {

			// kotlinx.serialization wants nullable fields without defaults to be present, so fill them in
			val filled = JsonObject(obj.toMutableMap().apply {
				for (param in argsParams) {
					val name = param.name ?: continue
					if (name !in this && !param.isOptional && param.type.isMarkedNullable) {
						this[name] = JsonNull
					}
				}
			})

			return decodeJson(argsSerializer, filled, "block arguments")
		}

		fun newestArgsJson(job: Job): JsonObject? {
			val args = job::class.memberProperties
				.find { it.name == "args" }
				?.getter
				?.call(job)
				as? JobArgs<*>
				?: return null
			val newest = args.next ?: args.finished ?: return null
			return json.encodeToJsonElement(argsSerializer, newest) as? JsonObject
		}

		suspend fun call(call: ApplicationCall, func: KFunction<*>, args: Map<KParameter,Any?>): Any? {

			val service = call.injector
				.createChildInjector(DummyWsSessionModule())
				.getInstance(serviceClass.java) as Service
			service.call = call

			val instanceParam = func.parameters.first { it.kind == KParameter.Kind.INSTANCE }
			try {
				return func.callSuspendBy(args + (instanceParam to service))
			} catch (ex: InvocationTargetException) {
				throw ex.targetException
			}
		}
	}

	private val entries: Map<String,Entry> by lazy {

		val configsByDataClass = NodeConfigs.nodes
			.mapNotNull { config ->
				val info = try {
					Jobs.info(config)
				} catch (ex: NoSuchElementException) {
					return@mapNotNull null
				}
				info.dataClass?.let { it to config }
			}
			.toMap()

		val serviceClasses = Reflections(Resources.packageName)
			.get(Scanners.SubTypes.of(Service::class.java).asClass<Class<*>>())
			.map { it.kotlin }

		val out = HashMap<String,Entry>()
		for (serviceClass in serviceClasses) {

			val create = serviceClass.memberFunctions
				.find { it.name == "addNode" || it.name == "import" }
				?: continue
			val config = configsByDataClass[create.returnType.classifier]
				?: continue

			val edit = serviceClass.memberFunctions
				.find { it.name == "edit" && it.parameters.size == 3 }

			// the args type is the edit() arg, or else the create() arg named "args"
			val argsType = edit?.parameters?.get(2)?.type
				?: create.parameters.find { it.name == "args" }?.type
				?: continue

			out[config.id] = Entry(
				serviceClass,
				create,
				edit,
				argsType.withNullability(false)
			)
		}
		out
	}

	operator fun get(config: NodeConfig): Entry? =
		entries[config.id]
}
