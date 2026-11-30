package edu.duke.bartesaghi.micromon.cluster.slurm

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.cluster.Cluster
import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.cluster.Commands
import com.mongodb.client.model.Projections
import edu.duke.bartesaghi.micromon.linux.Command
import edu.duke.bartesaghi.micromon.linux.CommandExecutor
import edu.duke.bartesaghi.micromon.linux.LocalCommandExecutor
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.ClusterJobResultType
import edu.duke.bartesaghi.micromon.services.ClusterMode
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap


class SBatch(val config: Config.Slurm) : Cluster {

	companion object {

		val BANNED_ARGS = setOf(
			"output",
			"error",
			"chdir",
			"array"
		)

		val SUPPORTED_ARGS = setOf(
			"cpus-per-task",
			"mem",
			"time",
			"gres",
			"nodes",
			"ntasks",
			"ntasks-per-node"
		)
	}

	override val clusterMode = ClusterMode.SLURM

	override val commandsConfig: Commands.Config get() =
		config.commandsConfig

	/** One pool per remote login. A login with no host runs commands on this machine. */
	private val localExecutor = LocalCommandExecutor()
	private val sshPools = ConcurrentHashMap<String,SSHPool>()

	private val userPools = ConcurrentHashMap<String,SSHPool>()

	private fun executor(login: Config.Slurm.Login, osUsername: String? = null): CommandExecutor {
		val host = login.host
			?: return localExecutor
		val sshKey = Config.instance.loginUserSwitch() == "sshkey" && !osUsername.isNullOrBlank()
		if (sshKey) {
			val userName = osUsername ?: return localExecutor
			val key = Config.instance.web.sharedDir.resolve("os-users").resolve(userName).resolve("id_ed25519")
			return userPools.getOrPut("${login.id}:$userName") {
				SSHPool(SshPoolConfig(
					userName,
					host,
					key,
					login.port,
					maxConnections = 2,
					timeoutSeconds = login.timeoutSeconds
				))
			}
		}
		return sshPools.getOrPut(login.id) {
			SSHPool(SshPoolConfig(
				login.user,
				host,
				login.key,
				login.port,
				login.maxConnections,
				login.timeoutSeconds
			))
		}
	}

	/**
	 * Login that should receive sbatch, squeue, and scancel for this job.
	 * Null when the job names a login that is no longer in the config.
	 */
	fun loginFor(clusterJob: ClusterJob): Config.Slurm.Login? =
		config.loginForJob(clusterJob.loginId)

	override fun validate(job: ClusterJob) {

		val login = SlurmTargets.choose(
			requestedId = job.loginId,
			dependencyLoginIds = dependencyLoginIds(job),
			logins = config.logins,
			defaultLoginId = config.defaultLoginId,
		)
		job.assignLogin(login.id)

		val args = job.argsParsed

		// look for any banned arguments
		BANNED_ARGS
			.filter { bannedName -> args.any { (name, _) -> name == bannedName } }
			.takeIf { it.isNotEmpty() }
			?.let { found ->
				throw IllegalArgumentException("The sbatch argument(s) $found are handled automatically by nextPYP, no need to specify them explicitly")
			}

		// look for any unsupported arguments
		args
			.filter { (name, _) -> name !in SUPPORTED_ARGS }
			.takeIf { it.isNotEmpty() }
			?.let { found ->
				throw IllegalArgumentException("unsupported sbatch argument(s): $found\nMicromon must be updated to support these arguments.")
			}

		// these are errors caused by users (rather than programmers),
		// so remap the error types so the errors can be shown in the UI
		try {

			// validate any gres arguments
			args.filter { (name, _) -> name == "gres" }
				.forEach { (_, value) -> Gres.parseAll(value) }

		} catch (t: Throwable) {
			throw ClusterJob.ValidationFailedException(t)
		}
	}

	private fun dependencyLoginIds(job: ClusterJob): List<String?> =
		job.deps.map { dep ->
			val depJobId = dep.substringBefore('_')
			val doc = Database.instance.cluster.launches.get(
				depJobId,
				Projections.include("loginId"),
			) ?: throw ClusterJob.ValidationFailedException(
				"Dependency $depJobId was not found, so its SLURM login node is unknown"
			)
			doc.getString("loginId")
		}

	override suspend fun buildScript(clusterJob: ClusterJob, commands: String): String {

		val templates = TemplateEngine(config)
		val template = templates.templateOrThrow(clusterJob.template)

		// set args from the user
		clusterJob.osUsername?.let {
			template.args.user["os_username"] = it
		}
		clusterJob.userProperties?.let {
			template.args.user["properties"] = it
		}

		// set args from the job
		for ((name, value) in clusterJob.argsParsed) {
			if (name != null) {
				template.args.job[name] = value
			}
		}

		// handle cluster job dependencies
		val deps = clusterJob.dependencies()
		if (deps.isNotEmpty()) {
			val launchIds = deps.joinToString(",") { it.launchIdOrThrow }
			template.args.job["dependency"] = "afterany:$launchIds"
		}

		// render the array arguments
		clusterJob.commands.arraySize?.let { arraySize ->
			val bundleInfo = (clusterJob.arrayThrottle ?: clusterJob.commands.bundleSize)
				?.let { "%$it" }
				?: ""
			template.args.job["array"] = "1-$arraySize$bundleInfo"
		}

		// set the job name, if any
		clusterJob.clusterName?.let {
			template.args.job["name"] = it
		}

		// set the job type, if any
		clusterJob.type?.let {
			template.args.job["type"] = it
		}

		// which login node, and which SLURM controller, this script is being submitted through
		loginFor(clusterJob)?.let { login ->
			template.args.job["login"] = login.id
			template.args.job["login_name"] = login.name
			template.args.job["slurm_instance"] = login.instance
		}

		template.args.job["commands"] = commands

		return templates.eval(template)
	}

	override suspend fun launch(clusterJob: ClusterJob, scriptPath: Path): ClusterJob.LaunchResult? {

		val login = loginFor(clusterJob)
			?: throw ClusterJob.LaunchFailedException(
				"SLURM login node \"${clusterJob.loginId}\" is not configured",
				emptyList(),
				null
			)

		// build the sbatch command and add any args
		// NOTE: argument sanitization is handled by Command.toSafeShellString(), so we don't need to double-sanitize each argument here
		var sbatch = Command(login.cmdSbatch)
		sbatch.args.add("--output=${clusterJob.outPathMask()}")
		sbatch.args.add("$scriptPath")

		// Environment is moved into --env by the sudo and sshkey backends, so it
		// has to be on the command before wrap.
		sbatch.envvars.addAll(clusterJob.env)

		// run the job as the specified OS user, if needed
		if (clusterJob.osUsername != null) {
			sbatch = Backend.instance.userProcessors.get(clusterJob.osUsername).wrapRemote(sbatch)
		}

		// call sbatch on the chosen login node and wait for the job to submit
		val result = executor(login, clusterJob.osUsername)
			.connection {

				// last chance to abort submission before SLURM gets the job
				if (clusterJob.getLog()?.wasCanceled() == true) {
					// don't submit the command
					null
				} else {
					// submit the command to the login node
					exec(sbatch)
				}
			}
			?: return null

		// get the job id from sbatch stdout
		val sbatchId = result.console
			.lastOrNull { it.isNotBlank() }
			// NOTE: the user-processor can add messages before the sbatch output,
			//       so just look at the last line of the console output
			?.takeIf { it.trim().startsWith("Submitted batch job ") }
			?.trim()
			?.split(" ")
			?.last()
			?.toLongOrNull()
			?: throw ClusterJob.LaunchFailedException("unable to read job id from sbatch output", result.console, sbatch.toShellSafeString())

		return ClusterJob.LaunchResult(
			sbatchId,
			result.console.joinToString("\n"),
			sbatch.toShellSafeString(),
			login.id
		)
	}

	override suspend fun waitingReason(clusterJob: ClusterJob, launchResult: ClusterJob.LaunchResult): String? {
		val login = loginFor(clusterJob)
			?: return "Unknown SLURM login node \"${clusterJob.loginId}\""
		return launchResult.jobId
			?.let { SQueue(executor(login, clusterJob.osUsername), login, clusterJob.osUsername).reason(it) }
			?.let { "Job has been submitted through ${login.name}. The SLURM status is: ${it.name}: ${it.description}" }
	}

	override suspend fun isKnownToCluster(clusterJob: ClusterJob, launchResult: ClusterJob.LaunchResult): Boolean? {
		val jobId = launchResult.jobId
			?: return false
		val login = loginFor(clusterJob)
			?: return null
		return SQueue(executor(login, clusterJob.osUsername), login, clusterJob.osUsername).isActive(jobId)
	}

	/**
	 * Asks each login node only about the jobs that were submitted through it.
	 * Job ids from different SLURM instances are not interchangeable.
	 */
	suspend fun listQueue(keys: Collection<QueueKey>): Map<QueueKey,SQueue.ListedJob> {
		if (keys.isEmpty()) {
			return emptyMap()
		}
		val out = LinkedHashMap<QueueKey,SQueue.ListedJob>()
		for ((loginId, group) in keys.groupBy { it.loginId }) {
			val login = config.loginById[loginId]
			if (login == null) {
				Backend.log.warn("Skipping queue lookup for unknown SLURM login {}", loginId)
				continue
			}
			// One login's squeue or SSH failure used to discard every other login too,
			// which is how the admin tab came back empty while a single-login lookup still worked.
			val listed = try {
				SQueue(executor(login), login).list(group.map { it.slurmId })
			} catch (t: Throwable) {
				Backend.log.warn("Failed to list Slurm queue on login {}", loginId, t.cleanupStackTrace())
				continue
			}
			for ((slurmId, job) in listed) {
				out[QueueKey(loginId, slurmId)] = job
			}
		}
		return out
	}

	data class QueueKey(val loginId: String, val slurmId: Long)

	override suspend fun cancel(clusterJobs: List<ClusterJob>) {

		// short circuit, just in case
		if (clusterJobs.isEmpty()) {
			return
		}

		// build the cancel commands
		val launchedClusterJobs = clusterJobs
			.mapNotNull f@{ clusterJob ->
				// get the SLURM job id for this job, if any
				val slurmId = clusterJob.getLogOrThrow().launchResult?.jobId
					?: return@f null
				clusterJob to slurmId
			}

		val byLogin = launchedClusterJobs.groupBy { (clusterJob, _) ->
			loginFor(clusterJob)?.id
		}
		val unknown = byLogin[null]
		if (unknown != null) {
			for ((clusterJob, slurmId) in unknown) {
				Backend.log.warn(
					"Not cancelling cluster job {} (SLURM id {}): login node \"{}\" is not configured",
					clusterJob.id, slurmId, clusterJob.loginId
				)
			}
		}

		for ((loginId, jobs) in byLogin) {
			if (loginId == null) {
				continue
			}
			val login = config.loginById[loginId]
				?: continue
			val commands = jobs.map { (clusterJob, slurmId) ->
				var scancel = Command(login.cmdScancel, slurmId.toString())
				if (clusterJob.osUsername != null) {
					scancel = Backend.instance.userProcessors.get(clusterJob.osUsername).wrapRemote(scancel)
				}
				clusterJob to scancel
			}
			for ((clusterJob, slurmId) in jobs) {
				Backend.log.debug(
					"calling scancel clusterJob={}  SLURMid={}  login={} ...",
					clusterJob.id, slurmId, loginId
				)
			}
			val results = ArrayList<edu.duke.bartesaghi.micromon.linux.CommandExecutor.ExecResult>()
			for ((clusterJob, cmd) in commands) {
				val result = executor(login, clusterJob.osUsername).connection {
					exec(cmd)
				}
				results.add(result)
			}
			for ((launchedClusterJob, result) in jobs.zip(results)) {
				val (clusterJob, slurmId) = launchedClusterJob
				Backend.log.debug(
					"scancel result (clusterJob={}, SLURMid={}, login={})  exit={}  console:\n\t{}",
					clusterJob.id, slurmId, loginId, result.exitCode, result.console.joinToString("\n\t")
				)
			}
		}
	}

	override suspend fun jobResult(clusterJob: ClusterJob, arrayIndex: Int?): ClusterJob.Result {

		// read the job output and cleanup the log file
		val outPath = clusterJob.outPath(arrayIndex)
		val out: String? = try {
			clusterJob.readOutput(arrayIndex)
		} catch (t: Throwable) {
			Backend.log.warn("Failed to retrieve cluster job output log file from: $outPath", t)
			// maybe it doesn't exist? probably the process just didn't write to stdout or stderr?
			// or maybe there's some kind of network delay and we just can't see the log file yet?
			// TODO: wait a bit and try to download the log file again?
			null
		}

		// determine the job result
		val cancelReason = findSlurmCancel(out)

		return if (cancelReason != null) {
			ClusterJob.Result(
				slurmCancelResultType(cancelReason, clusterJob.stopRequested(arrayIndex)),
				out,
				cancelReason.takeIf { it.isNotBlank() }
			)
		} else {
			ClusterJob.Result(ClusterJobResultType.Success, out)
		}
	}
}


/**
 * When SLURM terminates a job, it writes a line like one of these to the output:
 *
 *     slurmstepd-mathpad: error: *** JOB 13 ON mathpad CANCELLED AT 2020-07-16T11:37:37 DUE TO TIME LIMIT ***
 *     slurmstepd: error: *** JOB 937 ON localhost CANCELLED AT 2022-11-17T14:56:35 ***
 *     [2026-05-27T14:23:03.300] error: *** JOB 7935478 ON hpc-bartesaghi-ferc-u-x29-27 CANCELLED AT 2026-05-27T14:23:03 DUE to SIGNAL Terminated ***
 *
 * The prefix differs between SLURM versions (a timestamp on this cluster) and host names have dashes,
 * so only the part between the asterisks is matched, anywhere in the line.
 *
 * Returns the reason after the time ("" when there is none), or null when the output has no cancel line.
 */
fun findSlurmCancel(out: String?): String? =
	out
		?.lines()
		?.firstNotNullOfOrNull { slurmCancelPattern.find(it) }
		?.groupValues
		?.getOrNull(1)
		?.trim()

/**
 * SLURM writes the same cancel line when it kills a job itself, e.g. "DUE TO TIME LIMIT", "DUE TO PREEMPTION"
 * or "DUE TO NODE FAILURE": those are failures. Only a stop someone asked for (here, or with scancel,
 * which gives no reason or a signal) is a cancel.
 */
fun slurmCancelResultType(reason: String, stopRequested: Boolean): ClusterJobResultType =
	if (stopRequested || reason.isBlank() || reason.startsWith("DUE TO SIGNAL", ignoreCase = true)) {
		ClusterJobResultType.Canceled
	} else {
		ClusterJobResultType.Failure
	}

private val slurmCancelPattern = Regex("""\*\*\* JOB \d+ ON \S+ CANCELLED AT \S+ ?(.*?) ?\*\*\*""")


fun ArgValues.toSbatchArgs(): List<String> =
	ArrayList<String>().apply {
		add("--cpus-per-task=$slurmLaunchCpus")
		add("--mem=${slurmLaunchCpus*slurmLaunchMemory}G")
		add("--time=$slurmLaunchWalltime")
		slurmLaunchGres?.let { add("--gres=$it") }
	}
	// NOTE: argument sanitization is handled by the job submitter, so we don't need to double-sanitize each argument here
