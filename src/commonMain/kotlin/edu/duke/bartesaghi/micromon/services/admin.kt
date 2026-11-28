package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.Group
import edu.duke.bartesaghi.micromon.User
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable
import kotlin.math.roundToLong


/**
 * Functions for administrators.
 */
@KVService
interface IAdminService {

	@KVBindingRoute("admin/info")
	suspend fun getInfo(): AdminInfo

	/** Database size / reflink probe for the dashboard footer. Kept off getInfo so page chrome stays fast. */
	@KVBindingRoute("admin/databaseSnapshot")
	suspend fun databaseSnapshot(): Option<DatabaseSnapshotReport>

	/** Download progress for the banner. Cheap enough to poll while a fetch is running. */
	@KVBindingRoute("admin/containerFetch")
	suspend fun containerFetch(): Option<ContainerNotice>

	@KVBindingRoute("admin/users")
	suspend fun getUsers(): List<User>

	@KVBindingRoute("admin/user/create")
	suspend fun createUser(user: User)

	@KVBindingRoute("admin/user/edit")
	suspend fun editUser(user: User)

	@KVBindingRoute("admin/user/delete")
	suspend fun deleteUser(userId: String)

	@KVBindingRoute("admin/user/deletepw")
	suspend fun deleteUserPassword(userId: String)

	@KVBindingRoute("admin/user/genlink")
	suspend fun generateLoginLink(userId: String): String

	/** Cancels every unused login link for the user. Also signs the user out of all browsers. */
	@KVBindingRoute("admin/user/revokelogins")
	suspend fun revokeUserLogins(userId: String)

	@KVBindingRoute("admin/pypRpcPing")
	suspend fun pypRpcPing(): Option<PingResponse>

	@KVBindingRoute("admin/groups")
	suspend fun getGroups(): List<Group>

	@KVBindingRoute("admin/group/create")
	suspend fun createGroup(group: Group): Group

	@KVBindingRoute("admin/group/edit")
	suspend fun editGroup(group: Group)

	@KVBindingRoute("admin/group/delete")
	suspend fun deleteGroup(groupId: String)

	@KVBindingRoute("admin/standalone/state")
	suspend fun standaloneData(): Option<StandaloneData>

	@KVBindingRoute("admin/jobs")
	suspend fun jobs(): JobsAdminData

	@KVBindingRoute("admin/slurmQueue")
	suspend fun slurmQueue(): List<SlurmQueueRow>

	@KVBindingRoute("admin/perf")
	suspend fun perf(): PerfData

	@KVBindingRoute("admin/userProcessor/check")
	suspend fun checkUserProcessor(osUsername: String): UserProcessorCheck

	@KVBindingRoute("admin/userSwitch")
	suspend fun userSwitchStatus(): UserSwitchStatus

	@KVBindingRoute("admin/clusterAccount")
	suspend fun clusterAccount(): ClusterAccount

	@KVBindingRoute("admin/userProperties/get")
	suspend fun getUserProperties(userId: String): UserProperties

	@KVBindingRoute("admin/userProperties/set")
	suspend fun setUserProperties(userId: String, properties: UserProperties)

	@KVBindingRoute("admin/clusterTemplates")
	suspend fun getClusterTemplates(): List<TemplateData>

	@KVBindingRoute("admin/clusterTemplate/get")
	suspend fun getClusterTemplate(path: String): ClusterTemplateEdit

	@KVBindingRoute("admin/clusterTemplate/create")
	suspend fun createClusterTemplate(edit: ClusterTemplateEdit): TemplateData

	@KVBindingRoute("admin/clusterTemplate/edit")
	suspend fun editClusterTemplate(edit: ClusterTemplateEdit): TemplateData

	@KVBindingRoute("admin/clusterTemplate/delete")
	suspend fun deleteClusterTemplate(path: String)

	@KVBindingRoute("admin/setup")
	suspend fun getSetupStatus(): SetupStatus

	@KVBindingRoute("admin/setup/pending")
	suspend fun savePendingConfig(changes: List<PendingChange>)
}

@Serializable
data class PendingChange(
	val key: String,
	val value: String
)

@Serializable
data class SetupItem(
	val id: String,
	val title: String,
	val pending: Boolean,
	val detail: String,
	val command: String,
	/** True when this item has no form and the command is the only way to finish it. */
	val manual: Boolean
)

@Serializable
data class SetupStatus(
	val configPath: String,
	val bindsEmpty: Boolean,
	val hostIsLocalOnly: Boolean,
	val authType: AuthType,
	val formsEnabled: Boolean,
	val slurmConfigured: Boolean,
	val webhostWarning: String?,
	/** Browser-facing URL for alarm links (`web.publicUrl`), empty when unset. */
	val publicUrl: String,
	val installedVersion: String?,
	val latestVersion: String?,
	val fetchState: String?,
	val pendingConfig: Boolean,
	val items: List<SetupItem>,
	/** Resource limits for shared sites, editable from the Setup tab. */
	val limits: List<SetupLimit> = emptyList()
)

/** One resource limit in the [web] section of config.toml, as the Setup tab shows it. */
@Serializable
data class SetupLimit(
	/** Full config key, eg web.maxCpusPerJob */
	val key: String,
	val label: String,
	val help: String,
	/** True for an on/off setting, false for a whole number where empty means no limit */
	val isBool: Boolean,
	/** Smallest whole number accepted. Null for an on/off setting. */
	val min: Int? = null,
	/** The value the website runs with now. Empty for no limit. */
	val value: String,
	/** The value saved on the Setup tab and waiting for nextpyp config apply, if any */
	val pending: String?
)


@Serializable
enum class AuthType(val id: String, val hasUsers: Boolean) {

	None("none", false),
	Login("login", true),
	ReverseProxy("reverse-proxy", true);

	companion object {

		private fun String.normalize(): String =
			lowercase()

		operator fun get(id: String?): AuthType? =
			values().find { id?.normalize() == it.id.lowercase() }
	}
}

@Serializable
data class AdminInfo(
	val needsBootstrap: Boolean,
	val adminLoggedIn: Boolean,
	val demoLoggedIn: Boolean,
	val authType: AuthType,
	val debug: Boolean,
	val clusterMode: ClusterMode,
	val groups: Set<Group> = emptySet(),
	/** Set while new jobs are paused. Includes the recorded reason and how to clear it. */
	val maintenance: String? = null,
	/** Set while the compute container is downloading, being checked, or missing. */
	val containerNotice: ContainerNotice? = null,
	/** Unused by getInfo; kept for wire compatibility. */
	val retainedContainers: List<RetainedContainer> = emptyList(),
	/** Unused by getInfo; use [IAdminService.databaseSnapshot] instead. */
	val databaseSnapshot: DatabaseSnapshotReport? = null,
	/** The git commit the running website was built from, or "unknown". */
	val commit: String? = null,
	/** The git commit of the pyp sources the website runs jobs from, or null when it has none. */
	val pypCommit: String? = null
)

@Serializable
data class ContainerNotice(
	val message: String,
	val state: String,
	val bytes: Long = 0,
	val total: Long = 0
)

fun formatFetchBytes(bytes: Long): String {
	val gib = bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
	if (gib >= 1.0) {
		val tenths = (gib * 10.0).roundToLong() / 10.0
		val text = if (tenths == tenths.toLong().toDouble()) {
			tenths.toLong().toString()
		} else {
			tenths.toString()
		}
		return "$text GiB"
	}
	val mib = (bytes.toDouble() / (1024.0 * 1024.0)).roundToLong()
	return "$mib MiB"
}

@Serializable
data class DatabaseSnapshotReport(
	val gib: String,
	val instant: Boolean
) {
	fun sentence(): String =
		if (instant) {
			"Database: $gib GiB. A snapshot would be instant."
		} else {
			"Database: $gib GiB. A snapshot would be a full copy."
		}
}

@Serializable
data class RetainedContainer(
	val name: String,
	val jobs: Int,
	val current: Boolean
)

@Serializable
enum class ClusterMode {
	SLURM,
	Standalone,
	LoadTesting
}

@Serializable
data class PingResponse(
	val resultType: ClusterJobResultType,
	val output: String?,
	val exitCode: Int?
)


@Serializable
data class StandaloneData(
	val resources: List<Resource>,
	val availableGpus: List<Int>,
	val jobs: List<Job>,
	val tasksRunning: List<TaskRef>,
	val tasksWaiting: List<TaskRef>
) {

	@Serializable
	data class Resource(
		val name: String,
		val available: Int,
		val total: Int
	) {

		val used: Int get() = total - available
	}

	@Serializable
	data class Job(
		val standaloneId: Long,
		val clusterId: String,
		val ownerId: String?,
		val name: String?,
		val resources: List<Pair<String,Int>>,
		val tasks: List<Task>,
		val waitingReason: String,
		val canceled: Boolean
	) {

		fun ref(task: Task): TaskRef =
			TaskRef(standaloneId, task.taskId)
	}

	@Serializable
	data class Task(
		val taskId: Int,
		val arrayId: Int?,
		val resources: Map<String,Int>,
		val reservedGpus: List<Int>,
		val pid: Long?,
		val waitingReason: String?,
		val finished: Boolean
	)

	@Serializable
	data class TaskRef(
		val jobId: Long,
		val taskId: Int
	)
}

@Serializable
data class JobsAdminData(
	val projectRuns: List<ProjectRunAdminData>
)

@Serializable
data class ProjectRunAdminData(
	val userId: String,
	val userName: String,
	val projectId: String,
	val projectName: String,
	val data: ProjectRunData,
	val clusterJobs: List<ClusterJobAdminData>
)

@Serializable
data class ClusterJobAdminData(
	val clusterJobId: String,
	val clusterId: Long?,
	val launchResult: ClusterJobLaunchResultData?,
	val history: List<HistoryEntry>
) {

	@Serializable
	data class HistoryEntry(
		val status: String,
		val timestamp: Long
	)
}


@Serializable
data class PerfData(
	val osinfo: OSInfo,
	val jvmMem: MemPool,
	val jvmHeapEden: MemPool,
	val jvmHeapSurvivor: MemPool,
	val jvmHeapOld: MemPool,
	val requests: RequestStats
) {

	@Serializable
	data class OSInfo(
		val hostname: String,
		val mem: MemPool,
		val numCpus: Int,
		val systemCpuLoad: Double,
		val processCpuLoad: Double,
		val loadAvg: Double,
		val openFileDescriptors: Long,
		val maxFileDescriptors: Long
	)

	@Serializable
	data class MemPool(
		val usedMiB: Long,
		val totalMiB: Long?,
		val maxMiB: Long
	) {

		val usedPercent: Double get() =
			usedMiB*100.0/maxMiB

		companion object {

			fun fromUsed(usedMiB: Long, totalMiB: Long, maxMiB: Long) =
				MemPool(usedMiB, totalMiB, maxMiB)

			fun fromUsed(usedMiB: Long, maxMiB: Long) =
				MemPool(usedMiB, null, maxMiB)

			fun fromFree(freeMiB: Long, maxMiB: Long) =
				MemPool(maxMiB - freeMiB, null, maxMiB)
		}
	}

	/**
	 * Statistics on requests from the last 30 seconds
	 */
	@Serializable
	data class RequestStats(
		val numRequests: Int,
		val requestsPerSecond: Double,
		val requestLatency: Latency?
	) {
		@Serializable
		data class Latency(
			val ms0pct: Long,
			val ms5pct: Long,
			val ms10pct: Long,
			val ms25pct: Long,
			val ms50pct: Long,
			val ms75pct: Long,
			val ms95pct: Long,
			val ms90pct: Long,
			val ms100pct: Long,
		)
	}
}


@Serializable
data class UserSwitchStatus(
	val web: String,
	val login: String,
	val helper: String,
	val loginHelper: String?,
	val failedHosts: List<String>
)

@Serializable
data class ClusterAccount(
	val mode: String,
	val osUser: String?,
	val authorizedKeysLine: String?,
	val problems: List<String>
)

@Serializable
data class UserProcessorCheck(
	/** in the real filesystem, ie, outside the container */
	val path: String,
	val username: String?,
	val problems: List<String>?
) {

	companion object {

		fun failure(path: String, problems: List<String>) =
			UserProcessorCheck(path, null, problems)

		fun success(path: String, username: String) =
			UserProcessorCheck(path, username, null)
	}
}


@Serializable
class UserProperties(
	val props: Map<String,String> = HashMap()
)


/**
 * Editable SLURM cluster template (`.peb` file under templatesDir).
 */
@Serializable
data class ClusterTemplateEdit(
	/** Relative path under templatesDir, e.g. `gpu-a6000.peb` */
	val path: String,
	val title: String,
	val description: String? = null,
	val comment: String? = null,
	/** Pebble/shell body after the TOML front matter */
	val body: String
)
