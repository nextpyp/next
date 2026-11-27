package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.Group
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import io.kvision.remote.RemoteOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass


/**
 * Arguments common to all session types
 */
interface SessionArgs {
	val name: String
	val path: String
	val groupId: String
	val values: ArgValuesToml
}

interface SessionDisplay {
	val groupName: String
}

sealed interface SessionData {

	val userId: String
	val sessionId: String
	val sessionNumber: Int?
	val created: Long
	val permissions: Set<SessionPermission>
	val path: String
	/** urls of representative images for the session, small size */
	val images: List<String>
	/** SLURM login node (cluster) for new session jobs; null follows the server default */
	val slurmLogin: String?
	/** display name of the login the session uses; null when SLURM is not configured */
	val slurmLoginName: String?

	val newestArgs: SessionArgs?
	val newestDisplay: SessionDisplay?

	/** does this node have changes that haven't been run on the server yet? */
	fun isChanged(): Boolean

	// sadly, KVision doesn't expose serialization library config
	// so we have to add another seriaization layer to support polymorphism
	fun serialize(): String =
		json.encodeToString(this)

	@ExportServiceProperty(skip=true)
	val name: String get() =
		newestArgs?.name ?: "(unnamed session)"

	@ExportServiceProperty(skip=true)
	val numberedName: String get() =
		numberedName(sessionNumber, name)

	companion object {

		fun numberedName(number: Int?, name: String): String {
			return if (number != null) {
				"S${number}-$name"
			} else {
				name
			}
		}

		private val json = Json {
			serializersModule = SerializersModule {
				// NOTE: kotlinx.serialization still doesn't work automatically for sealed interfaces,
				// so we still have to explicitly list all the polymorphic subclasses
				polymorphic(SessionData::class) {
					subclass(SingleParticleSessionData::class)
					subclass(TomographySessionData::class)
				}
			}
		}

		fun deserialize(serialized: String): SessionData =
			json.decodeFromString(serialized)
	}
}

@Serializable
data class SingleParticleSessionArgs(
	override val name: String,
	override val path: String,
	override val groupId: String,
	override val values: ArgValuesToml
) : SessionArgs

@Serializable
data class SingleParticleSessionDisplay(
	override val groupName: String
) : SessionDisplay

@Serializable
data class SingleParticleSessionData(
	override val userId: String,
	override val sessionId: String,
	override val sessionNumber: Int?,
	override val created: Long,
	override val permissions: Set<SessionPermission>,
	override val path: String,
	val args: JobArgs<SingleParticleSessionArgs>,
	val display: JobArgs<SingleParticleSessionDisplay>,
	val numMicrographs: Long,
	val numFrames: Long,
	override val images: List<String> = emptyList(),
	override val slurmLogin: String? = null,
	override val slurmLoginName: String? = null
) : SessionData {
	override fun isChanged() = args.hasNext()

	@ExportServiceProperty(skip=true)
	override val newestArgs get() = args.newest()?.args

	@ExportServiceProperty(skip=true)
	override val newestDisplay get() = display.newest()?.args

	companion object {
		const val ID = "single-particle"
	}
}


@Serializable
data class TomographySessionArgs(
	override val name: String,
	override val path: String,
	override val groupId: String,
	override val values: ArgValuesToml
) : SessionArgs

@Serializable
data class TomographySessionDisplay(
	override val groupName: String
) : SessionDisplay

@Serializable
data class TomographySessionData(
	override val userId: String,
	override val sessionId: String,
	override val sessionNumber: Int?,
	override val created: Long,
	override val permissions: Set<SessionPermission>,
	override val path: String,
	val args: JobArgs<TomographySessionArgs>,
	val display: JobArgs<TomographySessionDisplay>,
	val numTiltSeries: Long,
	val numTilts: Long,
	override val images: List<String> = emptyList(),
	override val slurmLogin: String? = null,
	override val slurmLoginName: String? = null
) : SessionData {
	override fun isChanged() = args.hasNext()

	@ExportServiceProperty(skip=true)
	override val newestArgs get() = args.newest()?.args

	@ExportServiceProperty(skip=true)
	override val newestDisplay get() = display.newest()?.args

	companion object {
		const val ID = "tomography"
	}
}

@Serializable
enum class SessionDaemon(
	val label: String,
	/** ie, the `clusterName` of the `ClusterJob`, a value which is chosen by pyp */
	val clusterJobClusterName: String,
	val filename: String,
	val isSubDaemon: Boolean
) {

	Streampyp("File transfer", "pyp_sess_dta", "streampyp", false),
	Pypd("Data pre-processing", "pyp_sess_pre", "pypd", true),
	Fypd("2D classification", "pyp_sess_ref", "fypd", true);

	companion object {

		fun getByClusterJobClusterName(clusterJobClusterName: String?): SessionDaemon? =
			values().firstOrNull { it.clusterJobClusterName == clusterJobClusterName }

		fun mainDaemon(): SessionDaemon =
			values().first { it.isMainDaemon }

		fun subDaemons(): List<SessionDaemon> =
			values().filter { it.isSubDaemon }
	}

	@ExportServiceProperty(skip=true)
	val isMainDaemon: Boolean get() = !isSubDaemon
}

/**
 * because polymorphic serialization in KVision is too much of a pain
 */
@Serializable
data class RunningSessions(
	val singleParticle: List<SingleParticleSessionData>,
	val tomography: List<TomographySessionData>
)

@Serializable
data class SessionLogs(
	val logs: List<SessionLogData>
)

@Serializable
data class SessionLogData(
	val clusterJobId: String,
	val daemon: SessionDaemon,
	val timestamp: Long,
	val status: RunStatus,
	val launchedTimestamp: Long? = null,
	val finishedTimestamp: Long? = null,
)

@Serializable
data class SessionSpeeds(
	/** for file transfers, in Gbps */
	val transfers: List<Double>
)

@Serializable
data class SessionJobsLogs(
	val jobs: List<SessionJobLogData>
)

@Serializable
data class SessionJobLogData(
	val clusterJobId: String,
	val name: String,
	val timestamp: Long,
	val size: Int,
	val status: RunStatus,
	val arrayInfo: ClusterJobData.ArrayInfo? = null,
	val launchedTimestamp: Long? = null,
	val finishedTimestamp: Long? = null,
	val submittedTimestamp: Long? = null,
)

@Serializable
data class CopySessionArgs(
	val name: String,
	val path: String
)

@Serializable
enum class SessionPermission {
	Read,
	Write
}


/**
 * WARNING: be very careful changing these classes!
 * They get saved in the sessionExports database in serialized form,
 * so deserializing old data could cause problems depending on how backwards compatible kotlinx.serialization is.
 * Making changes here may require database migrations.
 */
sealed interface SessionExportRequest {

	fun serialize(): String =
		json.encodeToString(this)

	companion object {

		private val json = Json {
			// NOTE: kotlinx.serialization still doesn't work automatically for sealed interfaces,
			// so we still have to explicitly list all the polymorphic subclasses
			serializersModule = SerializersModule {
				polymorphic(SessionExportRequest::class) {
					subclass(Filter::class)
				}
			}
		}

		fun deserialize(encoded: String): SessionExportRequest =
			json.decodeFromString(encoded)
	}

	@Serializable
	@ExportClass(polymorphicSerialization=true)
	data class Filter(
		val name: String,
		/** Table export by default. A combination export writes the intersected id list. */
		val filterType: PreprocessingFilterType = PreprocessingFilterType.TABLE
		// TODO: do we need to add args here? eg:
		//var args: Args? = null
	) : SessionExportRequest
}


@Serializable
data class SessionExportData(
	val sessionId: String,
	val exportId: String,
	val request: Serialized<SessionExportRequest>,
	val created: Long,
	val clusterJobId: String?,
	val result: Serialized<SessionExportResult>? = null
) {
	fun getRequest(): SessionExportRequest =
		SessionExportRequest.deserialize(request)

	fun getResult(): SessionExportResult? =
		result?.let { SessionExportResult.deserialize(it) }
}

/**
 * WARNING: be very careful changing these classes!
 * They get saved in the sessionExports database in serialized form,
 * so deserializing old data could cause problems depending on how backwards compatible kotlinx.serialization is.
 * Making changes here may require database migrations.
 */
sealed interface SessionExportResult {

	fun serialize(): String =
		json.encodeToString(this)

	companion object {

		private val json = Json {
			// NOTE: kotlinx.serialization still doesn't work automatically for sealed interfaces,
			// so we still have to explicitly list all the polymorphic subclasses
			serializersModule = SerializersModule {

				polymorphic(SessionExportResult::class) {
					subclass(Canceled::class)
					subclass(Failed::class)
					subclass(Succeeded::class)
				}

				polymorphic(Succeeded.Output::class) {
					subclass(Succeeded.Output.Filter::class)
				}
			}
		}

		fun deserialize(encoded: String): SessionExportResult =
			json.decodeFromString(encoded)
	}

	@Serializable
	@ExportClass(polymorphicSerialization = true)
	class Canceled : SessionExportResult

	@Serializable
	@ExportClass(polymorphicSerialization = true)
	class Failed(
		/** This message is displayed to the user, so make it readable */
		val reason: String
	) : SessionExportResult

	@Serializable
	@ExportClass(polymorphicSerialization = true)
	class Succeeded(
		val output: Output
	) : SessionExportResult {

		sealed interface Output {

			@Serializable
			@ExportClass(polymorphicSerialization = true)
			data class Filter(
				/** relative to the session folder */
				val path: String
			) : Output
		}
	}
}


@Serializable
enum class SessionExportStatus(val id: String) {
	Preparing("preparing"),
	Launched("launched"),
	Canceled("canceled"),
	Finished("finished")
}


@Serializable
data class SessionDaemonsStatus(
	/** in order of SessionDaemon.values() */
	val running: List<Boolean>,
	/** asked to cancel, and not heard to end yet; in order of SessionDaemon.values() */
	val canceling: List<Boolean>
) {

	/** true while the daemon's job is still around, whether running normally or on its way out */
	fun isActive(daemon: SessionDaemon): Boolean =
		(running.getOrNull(daemon.ordinal) ?: false) || (canceling.getOrNull(daemon.ordinal) ?: false)
}


@KVService
@ExportService("Sessions")
interface ISessionsService {

	@KVBindingRoute("sessions/canStart")
	suspend fun canStart(): Boolean

	@ExportServiceFunction(AppPermission.SessionList)
	@KVBindingRoute("sessions/sessionOptions")
	suspend fun sessionOptions(search: String?, initial: String?, state: String?): List<RemoteOption>

	@ExportServiceFunction(AppPermission.GroupList)
	@KVBindingRoute("sessions/groups")
	suspend fun groups(): List<Group>

	@ExportServiceFunction(AppPermission.GroupList)
	@KVBindingRoute("sessions/groupOptions")
	suspend fun groupOptions(search: String?, initial: String?, state: String?): List<RemoteOption>

	@ExportServiceFunction(AppPermission.SessionList)
	@KVBindingRoute("sessions/running")
	suspend fun running(): RunningSessions

	@ExportServiceFunction(AppPermission.SessionRead)
	@KVBindingRoute("sessions/isRunning")
	suspend fun isRunning(sessionId: String, daemon: SessionDaemon): Boolean

	/**
	 * Which daemons are running, and which were asked to cancel but haven't ended yet.
	 * The session page asks for this while a cancel is underway, in case it missed hearing a daemon end.
	 */
	@KVBindingRoute("sessions/daemonsStatus")
	suspend fun daemonsStatus(sessionId: String): SessionDaemonsStatus

	@ExportServiceFunction(AppPermission.SessionControl)
	@KVBindingRoute("sessions/start")
	suspend fun start(sessionId: String, daemon: SessionDaemon)

	@ExportServiceFunction(AppPermission.SessionControl)
	@KVBindingRoute("sessions/restart")
	suspend fun restart(sessionId: String, daemon: SessionDaemon)

	@ExportServiceFunction(AppPermission.SessionControl)
	@KVBindingRoute("sessions/clear")
	suspend fun clear(sessionId: String, daemon: SessionDaemon, deleteSessionFiles: Boolean = false)

	@ExportServiceFunction(AppPermission.SessionControl)
	@KVBindingRoute("sessions/stop")
	suspend fun stop(sessionId: String, daemon: SessionDaemon)

	/** Set the SLURM login node (cluster) for the session's jobs; null follows the server default. Applies on the next start. */
	@KVBindingRoute("sessions/setSlurmLogin")
	suspend fun setSlurmLogin(sessionId: String, slurmLogin: String?)

	@ExportServiceFunction(AppPermission.SessionControl)
	@KVBindingRoute("sessions/cancel")
	suspend fun cancel(sessionId: String)

	/** Cancel one processing job of the session (not a daemon); the daemons keep running. */
	@KVBindingRoute("sessions/cancelJob")
	suspend fun cancelJob(sessionId: String, clusterJobId: String)

	@ExportServiceFunction(AppPermission.SessionRead)
	@KVBindingRoute("sessions/logs")
	suspend fun logs(sessionId: String, daemon: SessionDaemon): SessionLogs

	@ExportServiceFunction(AppPermission.SessionRead)
	@KVBindingRoute("sessions/speeds")
	suspend fun speeds(sessionId: String): SessionSpeeds

	@ExportServiceFunction(AppPermission.SessionRead)
	@KVBindingRoute("sessions/jobsLogs")
	suspend fun jobsLogs(sessionId: String): SessionJobsLogs

	@ExportServiceFunction(AppPermission.SessionRead)
	@KVBindingRoute("sessions/avgRot")
	suspend fun getAvgRot(sessionId: String, dataId: String): Option<AvgRotData>

	@ExportServiceFunction(AppPermission.SessionRead)
	@KVBindingRoute("sessions/motion")
	suspend fun getMotion(sessionId: String, dataId: String): Option<MotionData>

	@ExportServiceFunction(AppPermission.SessionRead)
	@KVBindingRoute("sessions/dataLog")
	suspend fun dataLog(sessionId: String, dataId: String): String

	@ExportServiceFunction(AppPermission.SessionRead)
	@KVBindingRoute("sessions/listFilters")
	suspend fun listFilters(sessionId: String, filterType: PreprocessingFilterType = PreprocessingFilterType.TABLE): List<String>

	@ExportServiceFunction(AppPermission.SessionRead)
	@KVBindingRoute("sessions/getFilter")
	suspend fun getFilter(sessionId: String, name: String, filterType: PreprocessingFilterType = PreprocessingFilterType.TABLE): PreprocessingFilter

	@ExportServiceFunction(AppPermission.SessionWrite)
	@KVBindingRoute("sessions/saveFilter")
	suspend fun saveFilter(sessionId: String, filter: PreprocessingFilter, filterType: PreprocessingFilterType = PreprocessingFilterType.TABLE)

	@ExportServiceFunction(AppPermission.SessionWrite)
	@KVBindingRoute("sessions/deleteFilter")
	suspend fun deleteFilter(sessionId: String, name: String, filterType: PreprocessingFilterType = PreprocessingFilterType.TABLE)

	@ExportServiceFunction(AppPermission.SessionRead)
	@KVBindingRoute("sessions/filterOptions")
	suspend fun filterOptions(search: String?, initial: String?, state: String?): List<RemoteOption>

	@ExportServiceFunction(AppPermission.SessionExport)
	@KVBindingRoute("sessions/export")
	suspend fun export(sessionId: String, request: Serialized<SessionExportRequest>, slurmValues: ArgValuesToml)

	@ExportServiceFunction(AppPermission.SessionExport)
	@KVBindingRoute("sessions/cancelExport")
	suspend fun cancelExport(exportId: String)

	@ExportServiceFunction(AppPermission.SessionCreate)
	@KVBindingRoute("sessions/pickFolder")
	suspend fun pickFolder(): String

	@ExportServiceFunction(AppPermission.SessionCreate)
	@KVBindingRoute("sessions/suggestFolderName")
	suspend fun suggestFolderName(name: String): String

	@ExportServiceFunction(AppPermission.SessionRead)
	@KVBindingRoute("sessions/countSizes")
	suspend fun countSizes(sessionId: String): SessionSizes

	/**
	 * Launch a lightweight cluster job that previews the gain reference on one random movie or
	 * tilt-series, using the given (possibly unsaved) session parameters. Works before the session is started.
	 */
	@ExportServiceFunction(AppPermission.SessionControl)
	@KVBindingRoute("sessions/gainCheckLaunch")
	suspend fun gainCheckLaunch(sessionId: String, values: ArgValuesToml)

	@ExportServiceFunction(AppPermission.SessionRead)
	@KVBindingRoute("sessions/gainCheckStatus")
	suspend fun gainCheckStatus(sessionId: String): SessionGainCheckStatus
}


/** Status and results of the most recent session gain check job. */
@Serializable
data class SessionGainCheckStatus(
	/** null when no gain check was ever run for this session */
	val runStatus: RunStatus?,
	val clusterJobId: String? = null,
	/** when the most recent gain check was submitted, in epoch ms */
	val submittedTimestamp: Long? = null,
	/** when the most recent gain check ended, in epoch ms */
	val finishedTimestamp: Long? = null,
	/** true when the preview images exist on disk */
	val hasImages: Boolean = false,
	/** describes the previewed movie and gain, when a gain reference was configured */
	val gainCheck: GainCheckData? = null,
	/** the gain orientation the previews were made with: [fliph, flipv, rotation] */
	val gainFliph: Boolean = false,
	val gainFlipv: Boolean = false,
	val gainRotation: Int = 0,
	/** whether the preview was made with a gain reference configured */
	val hadGainReference: Boolean = false,
) {
	val isActive: Boolean get() =
		runStatus == RunStatus.Waiting || runStatus == RunStatus.Running
}


@Serializable
data class SessionSizes(
	/**
	 * The number of bytes used by the session in files and folders in the filesystem
	 */
	val filesystemBytes: Long?
) {

	companion object {

		fun empty() =
			SessionSizes(null)
	}
}


@KVService
@ExportService("SingleParticleSessions")
interface ISingleParticleSessionService {

	@ExportServiceFunction(AppPermission.SessionList)
	@KVBindingRoute("session/${SingleParticleSessionData.ID}/list")
	suspend fun list(): List<SingleParticleSessionData>

	@ExportServiceFunction(AppPermission.SessionCreate)
	@KVBindingRoute("session/${SingleParticleSessionData.ID}/create")
	suspend fun create(args: SingleParticleSessionArgs): SingleParticleSessionData

	@ExportServiceFunction(AppPermission.SessionWrite)
	@KVBindingRoute("session/${SingleParticleSessionData.ID}/edit")
	suspend fun edit(sessionId: String, args: SingleParticleSessionArgs): SingleParticleSessionData

	@ExportServiceFunction(AppPermission.SessionRead)
	@KVBindingRoute("session/${SingleParticleSessionData.ID}/get")
	suspend fun get(sessionId: String): SingleParticleSessionData

	@ExportServiceFunction(AppPermission.SessionDelete)
	@KVBindingRoute("session/${SingleParticleSessionData.ID}/delete")
	suspend fun delete(sessionId: String)

	@KVBindingRoute("session/${SingleParticleSessionData.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */

	// TODO: need read AND create permissions?
	@KVBindingRoute("session/${SingleParticleSessionData.ID}/copy")
	suspend fun copy(sessionId: String, args: CopySessionArgs): SingleParticleSessionData
}


@KVService
@ExportService("TomographySessions")
interface ITomographySessionService {

	@ExportServiceFunction(AppPermission.SessionList)
	@KVBindingRoute("session/${TomographySessionData.ID}/list")
	suspend fun list(): List<TomographySessionData>

	@ExportServiceFunction(AppPermission.SessionCreate)
	@KVBindingRoute("session/${TomographySessionData.ID}/create")
	suspend fun create(args: TomographySessionArgs): TomographySessionData

	@ExportServiceFunction(AppPermission.SessionWrite)
	@KVBindingRoute("session/${TomographySessionData.ID}/edit")
	suspend fun edit(sessionId: String, args: TomographySessionArgs): TomographySessionData

	@ExportServiceFunction(AppPermission.SessionRead)
	@KVBindingRoute("session/${TomographySessionData.ID}/get")
	suspend fun get(sessionId: String): TomographySessionData

	@ExportServiceFunction(AppPermission.SessionDelete)
	@KVBindingRoute("session/${TomographySessionData.ID}/delete")
	suspend fun delete(sessionId: String)

	@KVBindingRoute("session/${TomographySessionData.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */

	// TODO: need read AND create permissions?
	@KVBindingRoute("session/${TomographySessionData.ID}/copy")
	suspend fun copy(sessionId: String, args: CopySessionArgs): TomographySessionData

	@ExportServiceFunction(AppPermission.SessionRead)
	@KVBindingRoute("session/${TomographySessionData.ID}/driftMetadata")
	suspend fun getDriftMetadata(sessionId: String, tiltSeriesId: String): Option<DriftMetadata>

	@KVBindingRoute("session/${TomographySessionData.ID}/rec")
	suspend fun recData(sessionId: String, tiltSeriesId: String): Option<FileDownloadData>

	@KVBindingRoute("session/${TomographySessionData.ID}/recHalf1")
	suspend fun recDataHalf1(sessionId: String, tiltSeriesId: String): Option<FileDownloadData>

	@KVBindingRoute("session/${TomographySessionData.ID}/recHalf2")
	suspend fun recDataHalf2(sessionId: String, tiltSeriesId: String): Option<FileDownloadData>

	@KVBindingRoute("session/${TomographySessionData.ID}/den")
	suspend fun denData(sessionId: String, tiltSeriesId: String): Option<FileDownloadData>

	@KVBindingRoute("session/${TomographySessionData.ID}/seg")
	suspend fun segData(sessionId: String, tiltSeriesId: String): Option<FileDownloadData>

	@KVBindingRoute("session/${TomographySessionData.ID}/binAli")
	suspend fun binAliData(sessionId: String, tiltSeriesId: String): Option<FileDownloadData>
}
