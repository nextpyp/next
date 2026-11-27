package edu.duke.bartesaghi.micromon.cluster

import edu.duke.bartesaghi.micromon.Config
import edu.duke.bartesaghi.micromon.User
import edu.duke.bartesaghi.micromon.cluster.slurm.Gres
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.pyp.capMemoryPerThread
import edu.duke.bartesaghi.micromon.pyp.capThreads


/**
 * What one element of a cluster job holds while it runs, read from its sbatch arguments.
 *
 * @property cpus every core across all of the element's tasks and nodes
 * @property gpus every GPU across all of the element's nodes
 * @property memMiB memory across all of the element's nodes, or null when the job does not say.
 *   0 asks SLURM for all the memory of each node.
 */
data class ResourceRequest(
	val cpus: Int,
	val gpus: Int,
	val memMiB: Long? = null
) {

	companion object {

		/**
		 * @param args the job arguments, already tokenized into name/value pairs (see [ClusterJob.argsParsed])
		 * @throws IllegalArgumentException when a resource value cannot be read
		 */
		fun parse(args: List<Pair<String?,String>>): ResourceRequest {

			fun count(name: String): Int? =
				args.lastOrNull { (n, _) -> n == name }
					?.let { (_, value) ->
						value.trim().toIntOrNull()
							?.takeIf { it >= 1 }
							?: throw IllegalArgumentException("--$name value unrecognizable: $value")
					}

			val cpusPerTask = count("cpus-per-task") ?: 1
			val nodes = count("nodes") ?: 1
			val tasks = maxOf(
				count("ntasks") ?: 1,
				nodes*(count("ntasks-per-node") ?: 1)
			)

			// gres is per node; a bare "gpu" asks for one
			val gpusPerNode = args
				.filter { (name, _) -> name == "gres" }
				.flatMap { (_, value) -> Gres.parseAll(value) }
				.filter { it.isGpu }
				.sumOf { it.count?.expand() ?: 1L }

			val cpus = cpusPerTask.toLong()*tasks
			val gpus = gpusPerNode*nodes
			if (cpus > Int.MAX_VALUE || gpus > Int.MAX_VALUE) {
				throw IllegalArgumentException("resource request is too large: $cpus threads, $gpus GPUs")
			}

			// mem is per node
			val memMiB = args
				.lastOrNull { (name, _) -> name == "mem" }
				?.let { (_, value) -> parseMemMiB(value) }
				?.let { it*nodes }

			return ResourceRequest(cpus.toInt(), gpus.toInt(), memMiB)
		}

		/** SLURM's --mem: a number with an optional K, M, G or T suffix, in MiB when there is none. */
		private fun parseMemMiB(value: String): Long {
			val str = value.trim()
			val suffix = str.lastOrNull()?.uppercaseChar()
			val (digits, mibPerUnit) = when (suffix) {
				'K' -> str.dropLast(1) to 1.0/1024
				'M' -> str.dropLast(1) to 1.0
				'G' -> str.dropLast(1) to 1024.0
				'T' -> str.dropLast(1) to 1024.0*1024
				else -> str to 1.0
			}
			val n = digits.toDoubleOrNull()
				?.takeIf { it >= 0 && it.isFinite() }
				?: throw IllegalArgumentException("--mem value unrecognizable: $value")
			return kotlin.math.ceil(n*mibPerUnit).toLong()
		}
	}
}


/**
 * Site limits on what one cluster job may hold at once, from the [web] section of config.toml.
 * Null means no limit.
 */
data class ResourceCap(
	val maxCpus: Int?,
	val maxGpus: Int?,
	val maxCpusPerGpu: Int?,
	val maxMemoryGiBPerCpu: Int? = null
) {

	companion object {

		fun from(web: Config.Web): ResourceCap? =
			ResourceCap(web.maxCpusPerJob, web.maxGpusPerJob, web.maxCpusPerGpu, web.maxMemoryGiBPerCpu)
				.takeIf { it.isSet }
	}

	val isSet: Boolean get() =
		maxCpus != null || maxGpus != null || maxCpusPerGpu != null || maxMemoryGiBPerCpu != null

	/**
	 * One sentence for each limit a single element of the job breaks on its own.
	 * Empty when the job may run.
	 */
	fun problems(request: ResourceRequest): List<String> {

		val problems = ArrayList<String>()

		if (maxCpus != null && request.cpus > maxCpus) {
			problems.add(
				"This job asks for ${plural(request.cpus, "thread", "threads")}, but this site allows $maxCpus per job." +
				" Lower the threads in the Resources tab."
			)
		}

		if (maxGpus != null && request.gpus > maxGpus) {
			problems.add(
				if (maxGpus == 0) {
					"This job asks for ${plural(request.gpus, "GPU", "GPUs")}, but this site does not allow GPU jobs."
				} else {
					"This job asks for ${plural(request.gpus, "GPU", "GPUs")}, but this site allows $maxGpus per job." +
					" Lower the GPUs in the Resources tab."
				}
			)
		}

		if (maxCpusPerGpu != null && request.gpus > 0 && request.cpus.toLong() > maxCpusPerGpu.toLong()*request.gpus) {
			problems.add(
				"This job uses ${plural(request.gpus, "GPU", "GPUs")} and asks for ${plural(request.cpus, "thread", "threads")}," +
				" but this site allows $maxCpusPerGpu threads per GPU." +
				" Lower the threads in the Resources tab."
			)
		}

		val memMiB = request.memMiB
		if (maxMemoryGiBPerCpu != null && memMiB != null) {
			if (memMiB == 0L) {
				problems.add(
					"This job asks for all the memory of a node, but this site allows $maxMemoryGiBPerCpu GB per thread." +
					" Set the memory per thread in the Resources tab to $maxMemoryGiBPerCpu or less."
				)
			} else if (memMiB > maxMemoryGiBPerCpu.toLong()*1024*request.cpus) {
				problems.add(
					"This job asks for ${formatGiB(memMiB)} GB of memory for ${plural(request.cpus, "thread", "threads")}," +
					" but this site allows $maxMemoryGiBPerCpu GB per thread." +
					" Lower the memory per thread in the Resources tab."
				)
			}
		}

		return problems
	}

	/**
	 * How many elements of an array job may run at once, so the running elements together stay within the limits.
	 * Call only when [problems] is empty, so every element fits on its own.
	 *
	 * @param arraySize number of elements in the array
	 * @param requested the limit the job already asked for (pyp's "Total threads"), if any
	 * @return the limit to submit with, or null when every element may run at once
	 */
	fun throttle(request: ResourceRequest, arraySize: Int, requested: Int?): Int? {

		var limit = requested
			?.takeIf { it in 1 until arraySize }
			?: arraySize

		if (maxCpus != null && request.cpus > 0) {
			limit = minOf(limit, maxCpus/request.cpus)
		}
		if (maxGpus != null && request.gpus > 0) {
			limit = minOf(limit, maxGpus/request.gpus)
		}

		return limit
			.coerceAtLeast(1)
			.takeIf { it < arraySize }
	}

	private fun plural(n: Int, one: String, many: String) =
		if (n == 1) "$n $one" else "$n $many"

	private fun formatGiB(mib: Long): String =
		if (mib % 1024 == 0L) "${mib/1024}" else String.format("%.1f", mib/1024.0)
}


/**
 * Stops the form's thread and memory-per-thread fields at the site's limits for [user].
 * Admins, and sites without the limits, get the arguments unchanged.
 */
fun Args.capResourcesFor(user: User?): Args {
	val web = Config.instance.web
	if (user?.isAdmin == true || !web.auth.hasUsers) {
		return this
	}
	var args = this
	web.maxCpusPerJob?.let { args = args.capThreads(it) }
	web.maxMemoryGiBPerCpu?.let { args = args.capMemoryPerThread(it) }
	return args
}
