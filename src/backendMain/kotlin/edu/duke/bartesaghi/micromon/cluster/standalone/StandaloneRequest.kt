package edu.duke.bartesaghi.micromon.cluster.standalone

import edu.duke.bartesaghi.micromon.Config
import edu.duke.bartesaghi.micromon.cluster.slurm.Gres


/**
 * The resources a standalone job asks for, read from its SLURM-style arguments.
 *
 * Parsed once at submit time so a request this instance can never satisfy is refused
 * right away, instead of waiting forever as "waiting for more resources".
 */
data class StandaloneRequest(
	val numCpus: Int?,
	val memGiB: Int?,
	val numGpus: Int?
) {

	companion object {

		/**
		 * @param args the job arguments, already tokenized into name/value pairs
		 * @param warn receives a message for a value that could not be read; that resource is then unconstrained
		 * @throws IllegalArgumentException when a gres argument is malformed
		 */
		fun parse(args: List<Pair<String?,String>>, warn: (String) -> Unit): StandaloneRequest {

			// CPU arguments will look like: --cpus-per-task=5
			val numCpus = args
				.firstOrNull { (name, _) -> name == "cpus-per-task" }
				?.let { (_, value) ->
					when (val i = value.toIntOrNull()) {
						null -> {
							warn("--cpus-per-task value unrecognizable: $value")
							null
						}
						else -> i
					}
				}

			// memory arguments will look like: --mem=5G
			val memGiB = args
				.firstOrNull { (name, _) -> name == "mem" }
				?.let { (_, value) ->
					if (value.endsWith('G') || value.endsWith('g')) {
						value.substring(0, value.length - 1)
							.toIntOrNull()
					} else {
						warn("--mem value unrecognizable: $value")
						null
					}
				}

			// generic resources (including GPU) arguments will look like:
			// --gres=gpu:1
			// --gres=foo:bar,cow:moo:5g
			val numGpus = args
				.firstOrNull { (name, _) -> name == "gres" }
				?.let { (_, value) -> Gres.parseAll(value) }
				?.firstOrNull { it.isGpu }
				?.count
				?.expand()
				?.let { count ->
					if (count <= Int.MAX_VALUE) {
						count.toInt()
					} else {
						// unlikely to ever happen in the real world,
						// but someone could easily request 6G gpus if they really wanted ...
						throw IllegalArgumentException("number of GPUs requested overflows int: $count")
					}
				}

			return StandaloneRequest(numCpus, memGiB, numGpus)
		}
	}

	/**
	 * One sentence for each resource this instance does not have enough of, even when idle.
	 * Empty when the job could run.
	 */
	fun overCapacity(config: Config.Standalone): List<String> {

		fun plural(n: Int, one: String, many: String) =
			if (n == 1) "$n $one" else "$n $many"

		val problems = ArrayList<String>()

		if (numCpus != null && numCpus > config.availableCpus) {
			problems.add(
				"This job asks for ${plural(numCpus, "CPU", "CPUs")}, but this standalone instance has ${config.availableCpus}." +
				" Lower the job's CPU count, or raise availableCpus under [standalone] in config.toml."
			)
		}

		if (memGiB != null && memGiB > config.availableMemoryGiB) {
			problems.add(
				"This job asks for $memGiB GiB of memory, but this standalone instance has ${config.availableMemoryGiB} GiB." +
				" Lower the job's memory, or raise availableMemoryGiB under [standalone] in config.toml."
			)
		}

		if (numGpus != null && numGpus > config.availableGpus) {
			val hint = if (config.availableGpus == 0) {
				" The website counted no GPUs. If this machine has one, add PYP_NV=true or PYP_ROCM=true to install.env and run nextpyp restart," +
				" or set availableGpus under [standalone] in config.toml."
			} else {
				" Lower the job's GPU count, or raise availableGpus under [standalone] in config.toml."
			}
			problems.add(
				"This job asks for ${plural(numGpus, "GPU", "GPUs")}, but this standalone instance has ${config.availableGpus}.$hint"
			)
		}

		return problems
	}
}
