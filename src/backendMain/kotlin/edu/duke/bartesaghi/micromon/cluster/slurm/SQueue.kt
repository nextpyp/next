package edu.duke.bartesaghi.micromon.cluster.slurm

import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.Config
import edu.duke.bartesaghi.micromon.linux.Command
import edu.duke.bartesaghi.micromon.linux.CommandExecutor


class SQueue(
	val commandExecutor: CommandExecutor,
	val login: Config.Slurm.Login,
	val osUsername: String? = null
) {

	companion object {

		const val LIST_DELIMITER = "|"

		/**
		 * Parent job id, job/task id, name, user, state, partition, reason, nodelist, elapsed, time limit.
		 * https://slurm.schedmd.com/squeue.html#OPT_format
		 */
		const val LIST_FORMAT = "%A|%i|%j|%u|%T|%P|%r|%N|%M|%l"

		private val invalidJobLine = "slurm_load_jobs error: Invalid job id specified"

		fun parentIdFrom(jobIdField: String): Long? {
			val parent = jobIdField.substringBefore('_')
			return parent.toLongOrNull()
		}

		fun parseLine(line: String): RawLine? {
			val trimmed = line.trim()
			if (trimmed.isEmpty() || trimmed.contains(invalidJobLine)) {
				return null
			}
			val parts = trimmed.split(LIST_DELIMITER, limit = 10)
			if (parts.size < 7) {
				return null
			}
			val taskId = parts[1].trim()
			val parentId = parts[0].trim().toLongOrNull()
				?: parentIdFrom(taskId)
				?: return null
			return RawLine(
				parentId = parentId,
				taskId = taskId,
				name = parts[2].trim(),
				user = parts[3].trim(),
				state = parts[4].trim(),
				partition = parts[5].trim(),
				reason = blankToNull(parts[6]),
				nodes = parts.getOrNull(7)?.let { blankToNull(it) },
				timeUsed = parts.getOrNull(8)?.let { blankToNull(it) },
				timeLimit = parts.getOrNull(9)?.let { blankToNull(it) }
			)
		}

		/**
		 * Console readers deliver stdout in chunks, not necessarily one line each.
		 * A chunk that contains [invalidJobLine] still has to yield the real job lines in it.
		 */
		fun parseLines(lines: List<String>): List<RawLine> =
			lines.flatMap { chunk ->
				chunk.lineSequence().mapNotNull { parseLine(it) }
			}

		fun aggregate(lines: List<RawLine>): Map<Long, ListedJob> {
			if (lines.isEmpty()) {
				return emptyMap()
			}
			return lines.groupBy { it.parentId }.mapValues { (parentId, group) ->
				val first = group.first()
				ListedJob(
					slurmId = parentId,
					name = first.name,
					user = first.user,
					state = preferredState(group.map { it.state }),
					partition = first.partition,
					reason = group.mapNotNull { it.reason }.firstOrNull(),
					nodes = group.mapNotNull { it.nodes }.distinct().joinToString(",").ifBlank { null },
					timeUsed = group.mapNotNull { it.timeUsed }.firstOrNull(),
					timeLimit = first.timeLimit
				)
			}
		}

		private val stateRank = listOf(
			"RUNNING",
			"COMPLETING",
			"CONFIGURING",
			"PENDING",
			"SUSPENDED"
		)

		internal fun preferredState(states: List<String>): String {
			if (states.isEmpty()) {
				return ""
			}
			return states.minByOrNull { state ->
				val i = stateRank.indexOf(state.uppercase())
				if (i < 0) stateRank.size else i
			} ?: states.first()
		}

		private fun blankToNull(value: String): String? {
			val trimmed = value.trim()
			return trimmed.takeIf { it.isNotEmpty() && !it.equals("None", ignoreCase = true) && it != "(null)" }
		}

		fun reasonDescription(reason: String?): String? {
			if (reason == null) {
				return null
			}
			return JobReason[reason]?.description
		}
	}

	/** One squeue row before array tasks are folded onto their parent job. */
	data class RawLine(
		val parentId: Long,
		val taskId: String,
		val name: String,
		val user: String,
		val state: String,
		val partition: String,
		val reason: String?,
		val nodes: String?,
		val timeUsed: String?,
		val timeLimit: String?
	)

	/** Live Slurm fields for one parent job (array tasks aggregated). */
	data class ListedJob(
		val slurmId: Long,
		val name: String,
		val user: String,
		val state: String,
		val partition: String,
		val reason: String?,
		val nodes: String?,
		val timeUsed: String?,
		val timeLimit: String?
	)

	/**
	 * SLURM squeue formats:
	 * https://slurm.schedmd.com/squeue.html#OPT_format
	 */
	private suspend fun call(jobId: Long, format: String): String? {

		var cmd = Command(login.cmdSqueue,
			"-j", jobId.toString(),
			"-h", "--format=$format"
		)

		// run the job as the specified OS user, if needed
		if (osUsername != null) {
			cmd = Backend.instance.userProcessors.get(osUsername).wrapRemote(cmd, quiet=true)
		}

		val lines = commandExecutor.connection {
			exec(cmd)
				.console
		}

		// get the result, or return null to signal no result
		return lines.firstOrNull()
			?.takeIf { it != invalidJobLine }
	}

	/**
	 * Live queue for this login, restricted to [jobIds]. Array tasks fold onto the parent id.
	 * Does not wrap as a per-job OS user; runs as the configured Slurm login identity.
	 *
	 * The listing is the whole queue, not `squeue -j`. NextPYP keeps unfinished logs for jobs
	 * Slurm has already forgotten, and a `-j` list that contains one of those ids fails the
	 * entire request on some controllers.
	 */
	suspend fun list(jobIds: Collection<Long>): Map<Long, ListedJob> {
		val wanted = jobIds.filter { it > 0 }.toSet()
		if (wanted.isEmpty()) {
			return emptyMap()
		}
		val cmd = Command(login.cmdSqueue,
			"-a", "-h", "--format=$LIST_FORMAT"
		)
		val lines = commandExecutor.connection {
			exec(cmd)
				.console
		}
		return aggregate(parseLines(lines)).filterKeys { it in wanted }
	}

	suspend fun isActive(jobId: Long): Boolean {

		// call squeue, should get something like:
		//RUNNING,None
		// or empty output if job isn't running or scheduled
		val out = call(jobId, "%T,%r")

		// if we got useful output, it's probably info about the job, right?
		return out != null
	}

	suspend fun reason(jobId: Long): JobReason? {

		val out = call(jobId, "%r")
			?: return null

		// the output should just be a job reason code
		return JobReason[out]
	}


	/**
	 * https://slurm.schedmd.com/squeue.html#SECTION_JOB-REASON-CODES
	 */
	enum class JobReason(val description: String) {

		AssociationJobLimit("The job's association has reached its maximum job count."),
		AssociationResourceLimit("The job's association has reached some resource limit."),
		AssociationTimeLimit("The job's association has reached its time limit."),
		BadConstraints("The job's constraints can not be satisfied."),
		BeginTime("The job's earliest start time has not yet been reached."),
		Cleaning("The job is being requeued and still cleaning up from its previous execution."),
		Dependency("This job is waiting for a dependent job to complete."),
		FrontEndDown("No front end node is available to execute this job."),
		InactiveLimit("The job reached the system InactiveLimit."),
		InvalidAccount("The job's account is invalid."),
		InvalidQOS("The job's QOS is invalid."),
		JobHeldAdmin("The job is held by a system administrator."),
		JobHeldUser("The job is held by the user."),
		JobLaunchFailure("The job could not be launched. This may be due to a file system problem, invalid program name, etc."),
		Licenses("The job is waiting for a license."),
		NodeDown("A node required by the job is down."),
		NonZeroExitCode("The job terminated with a non-zero exit code."),
		PartitionDown("The partition required by this job is in a DOWN state."),
		PartitionInactive("The partition required by this job is in an Inactive state and not able to start jobs."),
		PartitionNodeLimit("The number of nodes required by this job is outside of its partition's current limits. Can also indicate that required nodes are DOWN or DRAINED."),
		PartitionTimeLimit("The job's time limit exceeds its partition's current time limit."),
		Priority("One or more higher priority jobs exist for this partition or advanced reservation."),
		Prolog("Its PrologSlurmctld program is still running."),
		QOSJobLimit("The job's QOS has reached its maximum job count."),
		QOSResourceLimit("The job's QOS has reached some resource limit."),
		QOSTimeLimit("The job's QOS has reached its time limit."),
		ReqNodeNotAvail("Some node specifically required by the job is not currently available. The node may currently be in use, reserved for another job, in an advanced reservation, DOWN, DRAINED, or not responding. Nodes which are DOWN, DRAINED, or not responding will be identified as part of the job's \"reason\" field as \"UnavailableNodes\". Such nodes will typically require the intervention of a system administrator to make available."),
		Reservation("The job is waiting its advanced reservation to become available."),
		Resources("The job is waiting for resources to become available."),
		SystemFailure("Failure of the Slurm system, a file system, the network, etc."),
		TimeLimit("The job exhausted its time limit."),
		QOSUsageThreshold("Required QOS threshold has been breached."),
		WaitingForScheduling("No reason has been set for this job yet. Waiting for the scheduler to determine the appropriate reason.");


		companion object {

			operator fun get(name: String): JobReason? =
				values().find { it.name == name }
		}
	}
}
