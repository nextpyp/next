package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import com.sun.management.UnixOperatingSystemMXBean
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.auth
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.auth.generateLoginToken
import edu.duke.bartesaghi.micromon.auth.lookupName
import edu.duke.bartesaghi.micromon.auth.revokeAllLoginTokens
import edu.duke.bartesaghi.micromon.cluster.Cluster
import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.cluster.slurm.SlurmQueue
import edu.duke.bartesaghi.micromon.cluster.slurm.Template
import edu.duke.bartesaghi.micromon.cluster.slurm.TemplateEngine
import edu.duke.bartesaghi.micromon.cluster.standalone.PseudoCluster
import edu.duke.bartesaghi.micromon.delete
import edu.duke.bartesaghi.micromon.exists
import edu.duke.bartesaghi.micromon.linux.userprocessor.LoginNodeProbe
import edu.duke.bartesaghi.micromon.linux.userprocessor.UserProcessor
import edu.duke.bartesaghi.micromon.linux.userprocessor.UserProcessorException
import edu.duke.bartesaghi.micromon.linux.userprocessor.UserSwitchCommands
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.pyp.Pyp
import io.ktor.application.*
import io.kvision.remote.ServiceException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.time.withTimeout
import java.lang.management.ManagementFactory
import java.lang.management.MemoryPoolMXBean
import java.nio.file.Paths
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit


actual class AdminService : IAdminService {

	@Inject
	lateinit var call: ApplicationCall

	private fun usersOnOrThrow(butAllowIfDev: Boolean = false) {

		// don't bother if auth is disabled
		if (!Config.instance.web.auth.hasUsers) {

			// but allow in dev mode if explicitly enabled
			if (butAllowIfDev && Config.instance.web.debug) {
				return
			}

			throw ServiceException("User authentication is disabled")
		}
	}

	override suspend fun containerFetch(): Option<ContainerNotice> = sanitizeExceptions {
		return ContainerFetch.notice().toOption()
	}

	override suspend fun getInfo(): AdminInfo = sanitizeExceptions {

		val user = call.auth()

		// don't need to authenticate for this one
		// Keep this path cheap: every page chrome call hits getInfo. Heavy probes
		// (container retention counts, database du/reflink) belong on dedicated endpoints.
		return AdminInfo(
			needsBootstrap = Config.instance.web.auth.hasUsers && Database.instance.users.countUsers() <= 0,
			adminLoggedIn = user?.isAdmin ?: false,
			demoLoggedIn = user?.isDemo ?: false,
			authType = Config.instance.web.auth,
			debug = Config.instance.web.debug,
			clusterMode = Cluster.instance.clusterMode,
			groups = user?.groups ?: emptySet(),
			maintenance = MaintenanceNotice.read(),
			containerNotice = ContainerFetch.notice(),
			commit = BuildData.commit,
			// read on each call: the pyp checkout moves forward without restarting the website
			pypCommit = Config.instance.pyp.sources?.let { GitCommit.read(it) }
		)
	}

	override suspend fun databaseSnapshot(): Option<DatabaseSnapshotReport> = sanitizeExceptions {
		call.authOrThrow().adminOrThrow()
		DatabaseSnapshot.read().toOption()
	}

	override suspend fun getUsers(): List<User> = sanitizeExceptions {

		// authenticate the user as an admin
		call.authOrThrow().adminOrThrow()

		return Database.instance.users.getAllUsers()
	}

	override suspend fun createUser(user: User) = sanitizeExceptions {

		// authenticate the user as an admin
		call.authOrThrow().adminOrThrow()
		usersOnOrThrow(butAllowIfDev = true)

		// don't create duplicate users
		val oldUser = Database.instance.users.getUser(user.id)
		if (oldUser != null) {
			throw ServiceException("User already exists")
		}

		Database.instance.users.create(user)
	}

	override suspend fun editUser(user: User) = sanitizeExceptions {

		// authenticate the user as an admin
		val me = call.authOrThrow()
		me.adminOrThrow()
		usersOnOrThrow(butAllowIfDev = true)

		// make sure we can't remove our own admin permission
		if (me.id == user.id && User.Permission.Admin !in user.permissions) {
			throw ServiceException("can't de-admin yourself")
		}

		val previous = Database.instance.users.getUser(user.id)?.osUsername
		Database.instance.users.edit(user)
		if (previous != null && previous != user.osUsername) {
			deleteClusterKey(previous)
		}
	}

	override suspend fun deleteUser(userId: String) = sanitizeExceptions {

		// authenticate the user as an admin
		val me = call.authOrThrow()
		me.adminOrThrow()
		usersOnOrThrow(butAllowIfDev = true)

		// make sure we're not deleting our own account
		if (me.id == userId) {
			throw ServiceException("can't delete yourself")
		}

		val previous = Database.instance.users.getUser(userId)?.osUsername
		Database.instance.users.delete(userId)
		if (previous != null) {
			deleteClusterKey(previous)
		}
	}

	private fun deleteClusterKey(osUsername: String) {
		val dir = Config.instance.web.sharedDir.resolve("os-users").resolve(osUsername)
		dir.resolve("id_ed25519").toFile().delete()
		dir.resolve("id_ed25519.pub").toFile().delete()
	}

	override suspend fun deleteUserPassword(userId: String) = sanitizeExceptions {

		// authenticate the user as an admin
		val me = call.authOrThrow()
		me.adminOrThrow()
		usersOnOrThrow()

		// make sure we're not deleting our own password
		if (me.id == userId) {
			throw ServiceException("can't delete your own password")
		}

		Database.instance.users.removePasswordHash(userId)
	}

	override suspend fun generateLoginLink(userId: String): String = sanitizeExceptions {

		// authenticate the user as an admin
		call.authOrThrow().adminOrThrow()
		usersOnOrThrow()

		// generate a secure login token
		val token = generateLoginToken(userId)

		return "/auth/token/${userId.urlEncode()}/${token.base62Encode()}"
	}

	override suspend fun revokeUserLogins(userId: String) = sanitizeExceptions {

		// authenticate the user as an admin
		val me = call.authOrThrow()
		me.adminOrThrow()
		usersOnOrThrow()

		// This signs the user out too, and an administrator who signs in
		// only with links would have no way back in.
		if (me.id == userId) {
			throw ServiceException("can't revoke your own logins")
		}

		revokeAllLoginTokens(userId)
	}

	override suspend fun pypRpcPing(): Option<PingResponse> = sanitizeExceptions {

		// authenticate the user as an admin
		val me = call.authOrThrow()
		me.adminOrThrow()

		// register a ping listener
		val listener = addPingListener(me, call)

		// make a unique id for this ping request
		// assuming we only get one request per user per millisecond
		val ownerId = "${me.id}/ping/${Instant.now().toEpochMilli()}"

		// launch a PYP job to send the ping
		// If this throws (the container is still downloading, for example), the wait
		// has not started, so drop the listener or the next ping is refused forever.
		try {
			Pyp.webrpc.launch(
				me.id,
				me.osUsername,
				"ping",
				"ping",
				ownerId,
				Companion,
				Paths.get("/tmp"),
				args = listOf(
					"ping"
				)
			)
		} catch (t: Throwable) {
			listener.remove()
			throw t
		}

		return listener.waitForResponse(Duration.ofSeconds(30))
			.toOption()
	}

	override suspend fun getGroups(): List<Group> = sanitizeExceptions {

		// authenticate the user as an admin
		call.authOrThrow().adminOrThrow()

		return Database.instance.groups.getAll()
	}

	override suspend fun createGroup(group: Group): Group = sanitizeExceptions {

		// authenticate the user as an admin
		call.authOrThrow().adminOrThrow()

		return Database.instance.groups.create(group)
	}

	override suspend fun editGroup(group: Group) = sanitizeExceptions {

		// authenticate the user as an admin
		call.authOrThrow().adminOrThrow()

		// make sure the group exists
		val groupId = group.id
			?: return
		val oldGroup = Database.instance.groups.get(groupId)
			?: return

		Database.instance.groups.edit(group)

		// look for name changes
		if (oldGroup.name != group.name) {
			LinkTree.groupRenamed(oldGroup.name, group)
		}
	}

	override suspend fun deleteGroup(groupId: String) = sanitizeExceptions {

		// authenticate the user as an admin
		call.authOrThrow().adminOrThrow()

		val group = Database.instance.groups.get(groupId)
			?: return

		Database.instance.groups.delete(groupId)

		LinkTree.groupDeleted(group)
	}

	override suspend fun standaloneData(): Option<StandaloneData> = sanitizeExceptions {

		// authenticate the user as an admin
		call.authOrThrow().adminOrThrow()

		// are we even running in standalone mode?
		val cluster = Cluster.instance as? PseudoCluster
			?: return null.toOption()

		return cluster.state().toOption()
	}

	override suspend fun jobs(): JobsAdminData = sanitizeExceptions {

		// authenticate the user as an admin
		call.authOrThrow().adminOrThrow()

		// get all the projects currently running
		val projects = Database.instance.projects.getAllRunningOrWaiting { docs ->
			docs
				.map { Project(it) }
				.toList()
		}

		// get all the project runs currently running or waiting
		val projectsAndRuns = projects.flatMap { project ->
			project.getRuns()
				.filter { it.status in listOf(RunStatus.Running, RunStatus.Waiting) }
				.map { project to it }
		}

		return JobsAdminData(
			projectRuns = projectsAndRuns.map { (project, projectRun) ->
				val projectRunData = projectRun.toData()
				ProjectRunAdminData(
					project.userId,
					User.lookupName(project.userId),
					project.projectId,
					project.name,
					projectRunData,
					clusterJobs = projectRunData.jobs.flatMap { jobRun ->
						jobRun.clusterJobs.map { clusterJob ->
							val log = ClusterJob.getLog(clusterJob.clusterJobId)
							ClusterJobAdminData(
								clusterJob.clusterJobId,
								clusterId = log?.launchResult?.jobId,
								launchResult = log?.launchResult?.toData(),
								history = log?.history
									?.map { historyEntry ->
										ClusterJobAdminData.HistoryEntry(
											historyEntry.status.name,
											historyEntry.timestamp
										)
									}
									?: emptyList()
							)
						}
					}
				)
			}
		)
	}

	override suspend fun slurmQueue(): List<SlurmQueueRow> = sanitizeExceptions {

		call.authOrThrow().adminOrThrow()
		return SlurmQueue.list(user = null)
	}

	override suspend fun perf(): PerfData = sanitizeExceptions {

		call.authOrThrow().adminOrThrow()

		val bytesPerMiB = 1024L*1024L


		val os = ManagementFactory.getOperatingSystemMXBean() as UnixOperatingSystemMXBean
		val osinfo = PerfData.OSInfo(
			hostname = hostname ?: "(unknown)",
			mem = PerfData.MemPool.fromFree(
				os.freePhysicalMemorySize/bytesPerMiB,
				os.totalPhysicalMemorySize/bytesPerMiB
			),
			numCpus = os.availableProcessors,
			systemCpuLoad = os.systemCpuLoad,
			processCpuLoad = os.processCpuLoad,
			loadAvg = os.systemLoadAverage,
			openFileDescriptors = os.openFileDescriptorCount,
			maxFileDescriptors = os.maxFileDescriptorCount
		)

		// get basic JVM memory info
		val jvmMem = Runtime.getRuntime()
			.let {
				val freeMiB = it.freeMemory()/bytesPerMiB // NOTE: relative to total, not max
				val totalMiB = it.totalMemory()/bytesPerMiB
				val usedMiB = totalMiB - freeMiB
				val maxMiB = it.maxMemory()/bytesPerMiB
				PerfData.MemPool.fromUsed(usedMiB, totalMiB, maxMiB)
			}

		// get more detailed JVM memory info
		// the pools we care about on a v17 JVM are:
		//   `G1 Eden Space` - for brand new objects
		//   `G1 Survivor Space` - for not-quite-brand-new objects
		//   `G1 Old Gen` - for long-term storage
		fun MemoryPoolMXBean.memPoolOld() =
			usage.let {
				PerfData.MemPool.fromUsed(
					it.used/bytesPerMiB,
					it.committed/bytesPerMiB,
					it.max/bytesPerMiB
				)
			}
		fun MemoryPoolMXBean.memPoolYoung() =
			usage.let {
				// NOTE: young generations have max=0, so just ignore it
				PerfData.MemPool.fromUsed(
					it.used/bytesPerMiB,
					it.committed/bytesPerMiB
				)
			}
		operator fun List<MemoryPoolMXBean>.get(name: String) =
			find { it.name == name }
				?: throw NoSuchElementException("no memory pool named \"$name\"")
		val pools = ManagementFactory.getMemoryPoolMXBeans()
		val jvmHeapEden = pools["G1 Eden Space"].memPoolYoung()
		val jvmHeapSurvivor = pools["G1 Survivor Space"].memPoolYoung()
		val jvmHeapOld = pools["G1 Old Gen"].memPoolOld()

		// get request metrics
		val requests = call.application.feature(RequestMetrics).report()

		return PerfData(
			osinfo,
			jvmMem,
			jvmHeapEden,
			jvmHeapSurvivor,
			jvmHeapOld,
			requests
		)
	}

	override suspend fun checkUserProcessor(osUsername: String): UserProcessorCheck = sanitizeExceptions {

		// authenticate the user as an admin
		call.authOrThrow().adminOrThrow()

		// explicitly (re)run the user-processor checks, even if a user processor is already running,
		// in case changes were made to the user-processor executable while it's running
		try {
			slowIOs {
				UserProcessor.find(Backend.instance.hostProcessor, osUsername)
			}
		} catch (ex: UserProcessorException) {
			return UserProcessorCheck.failure(ex.path.toString(), ex.problems)
		}

		// get (or start) a user-processor for this user
		val userProcessor = try {
			Backend.instance.userProcessors.get(osUsername)
		} catch (ex: UserProcessorException) {
			return UserProcessorCheck.failure(ex.path.toString(), ex.problems)
		}

		// try using the user processor
		val uids = try {
			userProcessor.uids()
		} catch (t: Throwable) {
			return UserProcessorCheck.failure(userProcessor.path.toString(), listOf(
				"Failed to query UIDs: ${t.message ?: "(no error message)"}"
			))
		}

		// look up the username, very carefully
		val username = try {
			Backend.instance.hostProcessor.username(uids.euid)
		} catch (t: Throwable) {
			return UserProcessorCheck.failure(userProcessor.path.toString(), listOf(
				"Failed to lookup username from UID ${uids.euid}"
			))
		}
		if (username == null) {
			return UserProcessorCheck.failure(userProcessor.path.toString(), listOf(
				"Effective user (UID=${uids.euid}) has no username"
			))
		}

		val hostProblems = loginSwitchProblems(osUsername)
		if (hostProblems.isNotEmpty()) {
			return UserProcessorCheck.failure(userProcessor.path.toString(), hostProblems)
		}
		return UserProcessorCheck.success(userProcessor.path.toString(), username)
	}

	private fun loginSwitchProblems(osUsername: String): List<String> {
		val config = Config.instance
		val slurm = config.slurm ?: return emptyList()
		val kind = config.loginUserSwitch()
		if (kind != "sudo" && kind != "sshkey") {
			return emptyList()
		}
		val helper = slurm.helperPath.toString()
		val problems = ArrayList<String>()
		for (login in slurm.logins) {
			val name = login.host ?: continue
			val addresses = try {
				java.net.InetAddress.getAllByName(name).map { it.hostAddress }.distinct()
			} catch (t: Throwable) {
				listOf(name)
			}
			for (address in addresses) {
				val (code, output) = LoginNodeProbe.run(address, osUsername, helper, kind)
				problems.addAll(UserSwitchCommands.loginProblems(address, code, output))
			}
		}
		return problems
	}

	override suspend fun userSwitchStatus(): UserSwitchStatus = sanitizeExceptions {
		call.authOrThrow().adminOrThrow()
		val config = Config.instance
		val helper = UserSwitchCommands.DEFAULT_HELPER
		val loginHelper = config.slurm?.helperPath?.toString()
		val failed = ArrayList<String>()
		val slurm = config.slurm
		if (slurm != null && config.loginUserSwitch() != "setuid") {
			for (login in slurm.logins) {
				val name = login.host ?: continue
				val addresses = try {
					java.net.InetAddress.getAllByName(name).map { it.hostAddress }.distinct()
				} catch (t: Throwable) {
					listOf(name)
				}
				for (address in addresses) {
					val (code, output) = LoginNodeProbe.run(address, "", loginHelper ?: helper, "sshkey")
					if (code != 0 || !output.contains("user-processor")) {
						failed.add(address)
					}
				}
			}
		}
		UserSwitchStatus(config.web.userSwitch, config.loginUserSwitch(), helper, loginHelper, failed)
	}

	override suspend fun clusterAccount(): ClusterAccount = sanitizeExceptions {
		val user = call.authOrThrow()
		val kind = Config.instance.loginUserSwitch()
		val os = user.osUsername
		if (kind != "sshkey" || os.isNullOrBlank()) {
			return@sanitizeExceptions ClusterAccount(kind, os, null, emptyList())
		}
		val helper = Config.instance.slurm?.helperPath?.toString() ?: UserSwitchCommands.DEFAULT_HELPER
		val allow = Config.instance.slurm?.defaultLogin?.path?.toString() ?: "/usr/bin"
		val dir = Config.instance.web.sharedDir.resolve("os-users").resolve(os)
		val priv = dir.resolve("id_ed25519")
		val pub = dir.resolve("id_ed25519.pub")
		if (!pub.exists()) {
			dir.toFile().mkdirs()
			val proc = ProcessBuilder("ssh-keygen", "-t", "ed25519", "-N", "", "-f", priv.toString())
				.redirectErrorStream(true)
				.start()
			val text = proc.inputStream.bufferedReader().readText()
			if (proc.waitFor() != 0) {
				return@sanitizeExceptions ClusterAccount(kind, os, null, listOf(text.ifBlank { "ssh-keygen failed" }))
			}
		}
		val line = UserSwitchCommands.authorizedKeysLine(helper, allow, pub.toFile().readText().trim())
		ClusterAccount(kind, os, line, emptyList())
	}

	override suspend fun getUserProperties(userId: String): UserProperties = sanitizeExceptions {

		// authenticate the user as an admin
		call.authOrThrow().adminOrThrow()

		Database.instance.users.getProperties(userId)
			.let { UserProperties(it) }
	}

	override suspend fun setUserProperties(userId: String, properties: UserProperties) = sanitizeExceptions {

		// authenticate the user as an admin
		call.authOrThrow().adminOrThrow()

		Database.instance.users.setProperties(userId, properties.props)
	}

	override suspend fun getClusterTemplates(): List<TemplateData> = sanitizeExceptions {

		call.authOrThrow().adminOrThrow()

		val config = Config.instance.slurm
			?: return emptyList()

		return TemplateEngine.findTemplates(config)
			.mapNotNull { template ->
				try {
					template.readData()
				} catch (t: Throwable) {
					Backend.log.error("Failed to read template front matter from: ${template.absPath}", t)
					null
				}
			}
			.sortedBy { it.path }
	}

	override suspend fun getClusterTemplate(path: String): ClusterTemplateEdit = sanitizeExceptions {

		call.authOrThrow().adminOrThrow()

		val template = resolveTemplateOrThrow(path, mustExist = true)
		try {
			template.readEdit()
		} catch (t: ServiceException) {
			throw t
		} catch (t: Throwable) {
			throw ServiceException("Failed to read template: ${t.message ?: t}")
		}
	}

	override suspend fun createClusterTemplate(edit: ClusterTemplateEdit): TemplateData = sanitizeExceptions {

		call.authOrThrow().adminOrThrow()

		val normalized = normalizeClusterTemplateEdit(edit)
		val template = resolveTemplateOrThrow(normalized.path, mustExist = false)
		if (template.absPath.exists()) {
			throw ServiceException("Template already exists: ${normalized.path}")
		}

		try {
			template.writeEdit(normalized)
			template.readData()
		} catch (t: ServiceException) {
			throw t
		} catch (t: Throwable) {
			// clean up a partially written file
			template.absPath.delete()
			throw ServiceException("Failed to create template: ${t.message ?: t}")
		}
	}

	override suspend fun editClusterTemplate(edit: ClusterTemplateEdit): TemplateData = sanitizeExceptions {

		call.authOrThrow().adminOrThrow()

		val normalized = normalizeClusterTemplateEdit(edit)
		val template = resolveTemplateOrThrow(normalized.path, mustExist = true)

		try {
			template.writeEdit(normalized)
			template.readData()
		} catch (t: ServiceException) {
			throw t
		} catch (t: Throwable) {
			throw ServiceException("Failed to save template: ${t.message ?: t}")
		}
	}

	override suspend fun deleteClusterTemplate(path: String) = sanitizeExceptions {

		call.authOrThrow().adminOrThrow()

		val normalizedPath = normalizeClusterTemplatePath(path)
		if (normalizedPath == Template.Key.DEFAULT) {
			throw ServiceException("Cannot delete the default template (${Template.Key.DEFAULT})")
		}

		val template = resolveTemplateOrThrow(normalizedPath, mustExist = true)
		template.absPath.delete()
	}

	private fun slurmConfigOrThrow(): Config.Slurm =
		Config.instance.slurm
			?: throw ServiceException("SLURM is not configured")

	private fun resolveTemplateOrThrow(path: String, mustExist: Boolean): Template {
		val config = slurmConfigOrThrow()
		val key = Template.Key(config, path)
		val absPath = key.absPath
			?: throw ServiceException("Invalid template path: $path")
		if (mustExist && !absPath.exists()) {
			throw ServiceException("Template not found: $path")
		}
		return Template(key.path, absPath)
	}

	private fun normalizeClusterTemplatePath(path: String): String {
		var p = path.trim().trimStart('/')
		if (p.isBlank()) {
			throw ServiceException("Template path is required")
		}
		if (!p.endsWith(".peb", ignoreCase = true)) {
			p = "$p.peb"
		}
		// reject unsafe path segments early (Template.Key also enforces this)
		if (p.startsWith("/") || p.contains("..") || p.contains('\\')) {
			throw ServiceException("Invalid template path: $path")
		}
		return p
	}

	private fun normalizeClusterTemplateEdit(edit: ClusterTemplateEdit): ClusterTemplateEdit {
		val path = normalizeClusterTemplatePath(edit.path)
		val title = edit.title.trim()
		if (title.isBlank()) {
			throw ServiceException("Title is required")
		}
		if (edit.body.isBlank()) {
			throw ServiceException("Template body is required")
		}
		return edit.copy(
			path = path,
			title = title,
			description = edit.description?.trim()?.takeIf { it.isNotEmpty() },
			comment = edit.comment?.trim()?.takeIf { it.isNotEmpty() },
			body = edit.body.trimEnd() + "\n"
		)
	}


	companion object : ClusterJob.OwnerListener {

		override val id = "AdminService"

		private val pingListeners = HashMap<String,PingListener>()

		fun init() {
			ClusterJob.ownerListeners.add(this)
		}

		fun addPingListener(user: User, call: ApplicationCall): PingListener {
			synchronized(pingListeners) {

				if (user.id in pingListeners) {
					throw ServiceException("Already waiting for a ping")
				}

				return PingListener(user, call).apply {
					pingListeners[user.id] = this
				}
			}
		}

		fun removePingListener(listener: PingListener) {
			synchronized(pingListeners) {
				pingListeners.remove(listener.user.id)
			}
		}

		override suspend fun ended(ownerId: String, resultType: ClusterJobResultType) {

			// parse the owner id to get the listener
			val userId = ownerId.split("/").firstOrNull() ?: return
			val listener = pingListeners[userId] ?: return

			// get the job result from the log
			val job = ClusterJob.getByOwner(ownerId).firstOrNull() ?: return
			val result = job.getLog()?.result

			listener.finished(PingResponse(
				resultType,
				output = result?.out,
				exitCode = result?.exitCode
			))
		}

		val hostname: String? by lazy {

			// NOTE: all the simple tricks for getting the hostname in the dev environment don't seem to work
			// like the HOSTNAME envvar (empty), or the /etc/hostname file (localhost.localdomain)
			// so fall back to the linux `hostname` command

			val process = Runtime.getRuntime()
				.exec("hostname")
			process.waitFor(2, TimeUnit.SECONDS)
			process.inputStream
				.use { stdout ->
					stdout.bufferedReader().use { reader ->
						reader.readLine()
					}
				}
				.takeIf { it.isNotBlank() }
		}
	}

	override suspend fun getSetupStatus(): SetupStatus = sanitizeExceptions {
		call.authOrThrow().adminOrThrow()
		return SetupChecklist.read()
	}

	override suspend fun savePendingConfig(changes: List<PendingChange>) = sanitizeExceptions {
		val user = call.authOrThrow()
		user.adminOrThrow()
		if (Config.instance.web.auth == AuthType.None) {
			throw ServiceException("Setup forms are disabled when authentication is off. Use nextpyp config set.")
		}
		SetupChecklist.savePending(user.id, changes)
	}
}


class PingListener(
	val user: User,
	val call: ApplicationCall
) {

	private val channel = Channel<PingResponse>()

	suspend fun waitForResponse(timeout: Duration): PingResponse? =
		try {
			withTimeout(timeout) {

				// wait for the result from the ClusterJob listener
				channel.receive()
			}
		} catch (ex: TimeoutCancellationException) {
			null
		} finally {
			remove()
		}

	suspend fun finished(result: PingResponse) {

		// send the result to the waiting coroutine
		channel.send(result)
	}

	fun remove() {
		AdminService.removePingListener(this)
	}
}
