package edu.duke.bartesaghi.micromon.cluster

import edu.duke.bartesaghi.micromon.cluster.slurm.Gres
import edu.duke.bartesaghi.micromon.createDirsIfNeeded
import edu.duke.bartesaghi.micromon.readString
import edu.duke.bartesaghi.micromon.writeString
import edu.duke.bartesaghi.micromon.linux.Posix
import edu.duke.bartesaghi.micromon.linux.userprocessor.editPermissionsAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeStringAs
import edu.duke.bartesaghi.micromon.mongo.getListOfStrings
import org.bson.Document
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermission


sealed interface Commands {

	val id: String

	val arraySize: Int?
	val bundleSize: Int?

	val isArray: Boolean get() =
		arraySize != null

	val numJobs: Int get() =
		arraySize ?: 1

	fun toDoc(): Document

	/**
	 * Render the commands into a flat list for display purposes.
	 * These commands need not be runnable at all.
	 */
	fun toDisplayLists(): List<List<String>>

	/**
	 * Pick one command that somehow represents this job
	 */
	fun representativeCommand(): String

	/**
	 * Any other parameters used by the command that don't appear in the command itself
	 */
	fun params(): String?


	data class Config(
		/**
		 * There used to be a useful property here, but we removed it.
		 * Keeping this config class and its plumbing may be useful for the future though,
		 * but data classes can't be empty,
		 * so we need a dummy property until we put something else useful here again.
		 */
		val reserved: String = ""
	)

	suspend fun render(job: ClusterJob, config: Config): List<String>

	fun filesToDelete(job: ClusterJob): List<Path> =
		buildList {
			add(batchPath(job))
			val commandsDocPath = Commands.commandsDocPath(job.idOrThrow)
			if (Files.exists(commandsDocPath)) {
				add(commandsDocPath)
			}
		}

	companion object {

		private val log = LoggerFactory.getLogger(Commands::class.java)

		/** Leave headroom in the 16 MiB MongoDB document limit for other launch fields. */
		private const val MAX_INLINE_COMMANDS_BYTES = 12_000_000

		const val EXTERNAL_ID = "external"

		fun commandsDocPath(clusterJobId: String): Path =
			ClusterJob.batchDir.resolve("commands-doc-$clusterJobId.json")

		private fun clusterJobIdFromCommandsDocFileName(fileName: String): String? =
			fileName
				.removePrefix("commands-doc-")
				.removeSuffix(".json")
				.takeIf { it.isNotEmpty() }

		private fun resolveExternalPath(doc: Document): Path {
			val pathField = doc.getString("path")
				?: throw NoSuchElementException("external commands document has no path")
			val path = Paths.get(pathField)
			if (path.isAbsolute) {
				return path
			}
			val clusterJobId = doc.getString("clusterJobId")
				?: clusterJobIdFromCommandsDocFileName(pathField)
				?: throw NoSuchElementException("external commands document has no cluster job id")
			return commandsDocPath(clusterJobId)
		}

		/**
		 * Returns a MongoDB-safe commands field, writing the full payload to the shared filesystem when needed.
		 */
		fun toMongoField(clusterJobId: String, commands: Commands): Document {
			val doc = commands.toDoc()
			if (doc.toJson().toByteArray(Charsets.UTF_8).size <= MAX_INLINE_COMMANDS_BYTES) {
				return doc
			}
			val path = commandsDocPath(clusterJobId)
			path.parent.createDirsIfNeeded()
			path.writeString(doc.toJson())
			return Document().apply {
				set("type", EXTERNAL_ID)
				set("clusterJobId", clusterJobId)
				// store a relative name so reads still work if sharedDir moves
				set("path", path.fileName.toString())
				set("commandType", commands.id)
				commands.arraySize?.let { set("arraySize", it) }
				commands.bundleSize?.let { set("bundleSize", it) }
				set("representativeCommand", commands.representativeCommand())
				commands.params()?.let { set("params", it) }
			}
		}

		fun fromStored(value: Any?): Commands =
			when (value) {
				is Document -> fromStoredDoc(value)
				is List<*> -> fromList(value, null)
				else -> throw IllegalArgumentException("job has no commands")
			}

		private fun fromStoredDoc(doc: Document): Commands =
			when (doc.getString("type")) {
				EXTERNAL_ID -> loadExternal(doc)
				else -> fromDoc(doc)
			}

		private fun loadExternal(doc: Document): Commands {
			val path = resolveExternalPath(doc)
			if (Files.exists(path)) {
				return try {
					fromDoc(Document.parse(path.readString()))
				} catch (t: Throwable) {
					log.warn("Failed to read external commands file {}, using stored metadata", path, t)
					fromExternalMetadata(doc)
				}
			}
			log.warn("External commands file missing: {}, using stored metadata", path)
			return fromExternalMetadata(doc)
		}

		private fun fromExternalMetadata(doc: Document): Commands =
			CommandsArchived(
				commandType = doc.getString("commandType") ?: CommandsScript.ID,
				arraySize = doc.getInteger("arraySize"),
				bundleSize = doc.getInteger("bundleSize"),
				representativeCommand = doc.getString("representativeCommand") ?: "(commands file missing)",
				params = doc.getString("params")
			)

		fun fromDoc(doc: Document): Commands =
			when (val id = doc.getString("type")) {
				CommandsScript.ID -> CommandsScript.fromDoc(doc)
				CommandsGrid.ID -> CommandsGrid.fromDoc(doc)
				else -> throw NoSuchElementException("unrecognized commands type: $id")
			}

		/**
		 * Legacy, to support reading cluster jobs from the database in the old format.
		 */
		fun fromList(commands: List<*>, arraySize: Int?): Commands =
			CommandsScript(commands.map { it as String }, null, arraySize)
	}
}


private fun Commands.batchPath(job: ClusterJob) =
	ClusterJob.batchDir.resolve("commands-$id-${job.idOrThrow}.sh")

private fun batchHeader(job: ClusterJob): String =
	"""
		|#!/bin/bash
		|
		|# override SLURM's own submit dir, since SLURM won't know about the container filesystem
		|export SLURM_SUBMIT_DIR="${job.dir}"
		|
		|# change into the job folder, or abort immediately
		|# due to the way pyp works, running in the wrong directory can be incredibly destructive to any files there
		|# we should treat directory change failures as critical errors!
		|cd "${job.dir}" || exit 1
		|
	""".trimMargin()


/**
 * Run commands in SLURM where all the commands are wrapped with apptainer (or not) as a whole
 */
class CommandsScript(
	val commands: List<String>,
	val params: String?,
	/** if true, runs the script as a SLURM array job */
	override val arraySize: Int? = null,
	override val bundleSize: Int? = null
) : Commands {

	companion object {

		const val ID = "script"

		fun fromDoc(doc: Document) = CommandsScript(
			commands = doc.getListOfStrings("commands") ?: emptyList(),
			params = doc.getString("params"),
			arraySize = doc.getInteger("arraySize")
		)
	}

	override val id get() = ID

	override fun toDoc() = Document().apply {
		set("type", ID)
		set("commands", commands)
		set("params", params)
		set("arraySize", arraySize)
	}

	override fun toDisplayLists(): List<List<String>> =
		listOf(commands)

	override fun representativeCommand(): String =
		commands.firstOrNull() ?: ""

	override fun params() = params

	override suspend fun render(job: ClusterJob, config: Commands.Config): List<String> {

		// write the commands into a batch script
		val batchPath = batchPath(job)
		batchPath.writeStringAs(job.osUsername, StringBuilder().apply {

			appendLine(batchHeader(job))

			// just write all the commands in sequence
			for (command in this@CommandsScript.commands) {
				appendLine(command)
			}

		}.toString())
		batchPath.editPermissionsAs(job.osUsername) {
			add(PosixFilePermission.OWNER_EXECUTE)
		}

		val commands = ArrayList<String>()

		// get the apptainer wrapper, if needed
		val container = Container.fromId(job.containerId)
		val apptainerWrapper = if (container != null) {
			commands.addAll(container.prelaunchCommands())
			apptainerWrapper(job, container)
		} else {
			null
		}

		// apply the wraps to the script
		commands.add("\"${batchPath}\"".wrap(apptainerWrapper))

		return commands
	}
}


/**
 * Placeholder used when the full commands payload was spilled to the filesystem but that file is gone.
 * Keeps array job metadata available for the UI without loading multi-megabyte command lists.
 */
class CommandsArchived(
	val commandType: String,
	override val arraySize: Int?,
	override val bundleSize: Int?,
	private val representativeCommand: String,
	private val params: String?
) : Commands {

	override val id get() = commandType

	override fun toDoc(): Document =
		throw UnsupportedOperationException("archived commands cannot be written back to mongo")

	override fun toDisplayLists(): List<List<String>> =
		listOf(listOf(representativeCommand))

	override fun representativeCommand(): String =
		representativeCommand

	override fun params() = params

	override suspend fun render(job: ClusterJob, config: Commands.Config): List<String> =
		throw IllegalStateException(
			"Cluster job ${job.idOrThrow} commands file is missing; this job cannot be launched again"
		)
}


class CommandsGrid(
	val commands: List<List<String>>,
	override val bundleSize: Int? = null
) : Commands {

	companion object {

		const val ID = "grid"

		fun fromDoc(doc: Document) = CommandsGrid(
			commands = doc.getList("commands", List::class.java)
				?.map { list -> list.map { it as String } }
				?: emptyList()
		)
	}

	override val id get() = ID

	override val arraySize = commands.size

	override fun toDoc() = Document().apply {
		set("type", ID)
		set("commands", commands)
	}

	override fun toDisplayLists(): List<List<String>> =
		commands

	override fun representativeCommand(): String =
		commands.firstOrNull()?.firstOrNull() ?: ""

	override fun params() = null

	override suspend fun render(job: ClusterJob, config: Commands.Config): List<String> {

		val commands = ArrayList<String>()

		// get the apptainer wrapper, if needed
		val container = Container.fromId(job.containerId)
		val apptainerWrapper = if (container != null) {
			commands.addAll(container.prelaunchCommands())
			apptainerWrapper(job, container)
		} else {
			null
		}

		// write the commands into a batch script
		val batchPath = batchPath(job)
		batchPath.writeStringAs(job.osUsername, StringBuilder().apply {

			appendLine(batchHeader(job))

			for ((groupi, group) in this@CommandsGrid.commands.withIndex()) {
				val arrayId = groupi + 1
				appendLine("if [ \"\$SLURM_ARRAY_TASK_ID\" -eq \"$arrayId\" ]; then")
				for (command in group) {
					append('\t')
					appendLine(command.wrap(apptainerWrapper))
				}
				appendLine("fi")
			}

		}.toString())
		batchPath.editPermissionsAs(job.osUsername) {
			add(PosixFilePermission.OWNER_EXECUTE)
		}

		// run the script without any wrappers
		commands.add("\"${batchPath}\"")

		return commands
	}
}


internal fun gpuApptainerFlags(): List<String> {
	val rocm = envFlag("PYP_ROCM")
	val nv = envFlag("PYP_NV")
	return when {
		rocm && nv -> listOf("--nv", "--rocm")
		rocm -> listOf("--rocm")
		else -> listOf("--nv")
	}
}

private fun envFlag(name: String): Boolean =
	when (System.getenv(name)?.lowercase()) {
		"true", "on", "yes" -> true
		else -> false
	}

/**
 * Returns a function that wraps a command within a apptainer launch command
 */
private fun apptainerWrapper(job: ClusterJob, container: Container): (String) -> String {

	val prefix = mutableListOf(
		"\"\$NEXTPYP_CONTAINERIZE\"",
		"--id", "\"${container.id}\""
	)
	// Pin the chain to the container it started with. The launcher falls back to the live
	// symlink when this is absent, which is every job from before pinning was recorded.
	job.containerPath?.let { path ->
		prefix.add("--sif")
		prefix.add(Posix.quote(path))
	}
	// and to the code made for that container
	job.codePath?.let { path ->
		prefix.add("--code")
		prefix.add(Posix.quote(path))
	}
	prefix.add("--pwd")
	prefix.add("\"${job.dir}\"")

	// Bind the GPU vendor this install recorded. PYP_ROCM without PYP_NV is AMD.
	// Both set passes both flags. Neither set keeps --nv, which is what existing
	// NVIDIA clusters already do.
	val requestedGpu = job.argsParsed
		.firstOrNull { (name, _) -> name == "gres" }
		?.let { (_, value) -> Gres.parseAll(value) }
		?.any { it.isGpu }
		?: false
	if (requestedGpu) {
		prefix.addAll(gpuApptainerFlags())
	}

	// multi-node jobs start their remote MPI daemons with the host srun,
	// which needs the host SLURM client bound into the container
	val nodes = job.argsParsed
		.firstOrNull { (name, _) -> name == "nodes" }
		?.second
		?.toIntOrNull()
		?: 1
	if (nodes > 1) {
		prefix.add("--host-srun")
	}

	return { command ->
		"${prefix.joinToString(" ")} -- $command"
	}
}


typealias Wrapper = (String) -> String


fun String.wrap(vararg wrappers: Wrapper?): String {
	var c = this
	wrappers
		.filterNotNull()
		.forEach {
			c = it(c)
		}
	return c
}
