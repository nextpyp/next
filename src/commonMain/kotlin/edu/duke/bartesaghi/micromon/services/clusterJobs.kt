package edu.duke.bartesaghi.micromon.services

import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


/**
 * Service for reading the logs and status of cluster jobs
 * launched by your projects and sessions
 */
@KVService
@ExportService("ClusterJobs")
interface IClusterJobsService {

	/**
	 * The cluster job's launch details and, for a single (non-array) job, its output.
	 */
	@ExportServiceFunction(AppPermission.ClusterJobRead)
	@KVBindingRoute("clusterJobs/log")
	suspend fun log(clusterJobId: String): ClusterJobLog

	/**
	 * One array element's output.
	 *
	 * `seriesName`, when set, is one tilt series or micrograph inside a bundle. The response is that
	 * series' own log file rather than the element's combined output, which is several series long.
	 */
	@ExportServiceFunction(AppPermission.ClusterJobRead)
	@KVBindingRoute("clusterJobs/arrayLog")
	suspend fun arrayLog(clusterJobId: String, arrayId: Int, seriesName: String? = null): ClusterJobArrayLog

	/**
	 * The micrograph or tilt-series names each element of an array job works on.
	 */
	@ExportServiceFunction(AppPermission.ClusterJobRead)
	@KVBindingRoute("clusterJobs/arrayElementNames")
	suspend fun arrayElementNames(clusterJobId: String): ClusterJobArrayElementNames

	/**
	 * The files one array element works on.
	 *
	 * A bundle can hold hundreds of micrographs. This is that one element's names, rather than every
	 * element's, so opening its log does not ship the whole grid.
	 *
	 * `errorsOnly` keeps the files whose own log contains an error record. That is what Failed only
	 * shows inside a bundle: the element's exit code covers every file it ran.
	 */
	@ExportServiceFunction(AppPermission.ClusterJobRead)
	@KVBindingRoute("clusterJobs/seriesNames")
	suspend fun seriesNames(clusterJobId: String, arrayId: Int, errorsOnly: Boolean = false): ClusterJobSeriesNames

	/**
	 * Why the cluster job is still waiting in the queue, if it is.
	 */
	@ExportServiceFunction(AppPermission.ClusterJobRead)
	@KVBindingRoute("clusterJobs/waitingReason")
	suspend fun waitingReason(clusterJobId: String): String

	@KVBindingRoute("clusterJobs/queue")
	suspend fun queue(): List<SlurmQueueRow>
}


/**
 * One unfinished nextPYP cluster job joined with live `squeue` fields when available.
 */
@Serializable
data class SlurmLoginOption(
	val id: String,
	val name: String,
	/** Logins that share an instance talk to the same SLURM controller. */
	val instance: String,
	val host: String?,
	val default: Boolean,
)

@Serializable
data class SlurmQueueRow(
	val clusterJobId: String,
	val slurmId: Long?,
	/** Login node the job was submitted through, when this server has more than one. */
	val loginId: String? = null,
	val loginName: String? = null,
	val webName: String?,
	val clusterName: String?,
	val osUsername: String?,
	val slurmUser: String?,
	val state: String?,
	val partition: String?,
	val reason: String?,
	val reasonDescription: String?,
	val nodes: String?,
	val timeUsed: String?,
	val timeLimit: String?,
	val runStatus: RunStatus,
	val arrayInfo: ClusterJobData.ArrayInfo?,
	val projectOwnerId: String? = null,
	val projectOwnerName: String? = null,
	val projectId: String? = null,
	val projectName: String? = null,
	val jobId: String? = null,
	val jobName: String? = null,
	val sessionId: String? = null,
	val sessionName: String? = null,
	val sessionTypeId: String? = null
)


@Serializable
class ClusterJobLog(
	val representativeCommand: String,
	val commandParams: String?,
	val submitFailure: String?,
	val template: String?,
	val launchScript: String?,
	val launchResult: ClusterJobLaunchResultData?,
	val resultType: ClusterJobResultType?,
	val exitCode: Int?,
	val log: String?,
	val arraySize: Int?,
	val failedArrayIds: List<Int>
)


@Serializable
class ClusterJobLaunchResultData(
	val command: String?,
	val out: String,
	val success: Boolean
)


/** The files one array element works on. */
@Serializable
class ClusterJobSeriesNames(
	val names: List<String>
)


/**
 * The micrograph or tilt-series each element of an array job works on, for finding an element by name.
 *
 * Fetched only when someone searches, since a big array's worth of names is not worth sending to
 * everyone who opens a log.
 */
@Serializable
class ClusterJobArrayElementNames(
	/**
	 * Element 1's names first, and several for one element when the array was bundled.
	 *
	 * Empty when this job's elements have no names, eg when they are refinement iterations rather than
	 * files, so nothing can be found this way.
	 */
	val names: List<List<String>>
)


@Serializable
class ClusterJobArrayLog(
	val resultType: ClusterJobResultType?,
	val exitCode: Int?,
	val log: String?
)
