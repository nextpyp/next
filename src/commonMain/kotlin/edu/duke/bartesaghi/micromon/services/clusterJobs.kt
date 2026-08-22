package edu.duke.bartesaghi.micromon.services

import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


/**
 * Service for interacting with user projects
 */
@KVService
interface IClusterJobsService {

	@KVBindingRoute("clusterJobs/log")
	suspend fun log(clusterJobId: String): ClusterJobLog

	@KVBindingRoute("clusterJobs/arrayLog")
	suspend fun arrayLog(clusterJobId: String, arrayId: Int): ClusterJobArrayLog

	@KVBindingRoute("clusterJobs/arrayElementNames")
	suspend fun arrayElementNames(clusterJobId: String): ClusterJobArrayElementNames

	@KVBindingRoute("clusterJobs/waitingReason")
	suspend fun waitingReason(clusterJobId: String): String
}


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
