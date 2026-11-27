package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.cluster.Cluster
import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.cluster.slurm.checkedSlurmLogin
import edu.duke.bartesaghi.micromon.linux.userprocessor.WebCacheDir
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.sessions.*
import io.ktor.application.*
import io.ktor.features.*
import io.ktor.routing.*
import io.ktor.util.*
import io.ktor.util.pipeline.*
import io.kvision.remote.RemoteOption
import io.kvision.remote.ServiceException
import kotlin.io.path.div


actual class SessionsService : ISessionsService, Service {

	companion object {

		private fun getMicrographOrThrow(session: Session, micrographId: String): Micrograph =
			Micrograph.get(session.idOrThrow, micrographId)
				?: throw NoSuchElementException("no micrograph with id $micrographId found in session ${session.idOrThrow}")

		private fun getTiltSeriesOrThrow(session: Session, tiltSeriesId: String): TiltSeries =
			TiltSeries.get(session.idOrThrow, tiltSeriesId)
				?: throw NoSuchElementException("no tilt series with id $tiltSeriesId found in session ${session.idOrThrow}")

		fun init(routing: Routing) {

			routing.route("kv/sessions/{sessionId}") {

				fun PipelineContext<Unit, ApplicationCall>.authSession(permission: SessionPermission): AuthInfo<Session> {
					val sessionId = call.parameters.getOrFail("sessionId")
					return call.authSession(sessionId, permission)
				}

				// gain check previews: same images as project raw-data blocks, from the session's gain_check folder
				route("gainCheck") {

					suspend fun PipelineContext<Unit, ApplicationCall>.respondGainCheckImage(
						path: (Session) -> java.nio.file.Path,
						cacheKey: WebCacheDir.Key
					) {
						call.respondExceptions {
							val session = authSession(SessionPermission.Read).session
							val size = parseSize()
							ImageType.Webp.respondSized(call, path(session), size.info(SessionGainCheck.wwwDir(session), cacheKey))
								?.respondPlaceholder(call, size)
						}
					}

					get("gainCorrectedImage/{size}") {
						respondGainCheckImage(SessionGainCheck::gainCorrectedPath, WebCacheDir.Keys.gainCorrected)
					}
					get("frameAverageImage/{size}") {
						respondGainCheckImage(SessionGainCheck::frameAveragePath, WebCacheDir.Keys.frameAverage)
					}
					get("gainReferenceImage/{size}") {
						respondGainCheckImage(SessionGainCheck::gainReferencePath, WebCacheDir.Keys.gainReference)
					}
				}

				route("data/{dataId}") {

					get("image/{size}") {
						call.respondExceptions {

							// parse args
							val session = authSession(SessionPermission.Read).session
							val dataId = call.parameters.getOrFail("dataId")
							val size = parseSize()

							// serve the image
							val imagePath = when (session) {
								is SingleParticleSession -> Micrograph.outputImagePath(session.dir, dataId)
								is TomographySession -> TiltSeries.outputImagePath(session.dir, dataId)
								else -> throw BadRequestException("unsupported session type: ${session::class.simpleName}")
							}
							val cacheKey = WebCacheDir.Keys.datum.parameterized(dataId)
							ImageType.Webp.respondSized(call, imagePath, size.info(session.wwwDir, cacheKey))
								?.respondPlaceholder(call, size)
						}
					}

					get("ctffind/{size}") {
						call.respondExceptions {

							// parse args
							val session = authSession(SessionPermission.Read).session
							val dataId = call.parameters.getOrFail("dataId")
							val size = parseSize()

							// serve the image
							val (imagePath, transformer) = when (session) {
								is SingleParticleSession ->
									Micrograph.ctffitImagePath(session.dir, dataId) to null
								is TomographySession ->
									TiltSeries.twodCtfTiltMontagePath(session.dir, dataId) to TiltSeries.montageCenterTiler(session.idOrThrow, dataId)
								else -> throw BadRequestException("unsupported session type: ${session::class.simpleName}")
							}
							val cacheKey = WebCacheDir.Keys.ctffit.parameterized(dataId)
							ImageType.Webp.respondSized(call, imagePath, size.info(session.wwwDir, cacheKey, transformer))
								?.respondPlaceholder(call, size)
						}
					}

					get("amyloid/{size}") {
						call.respondExceptions {

							val session = authSession(SessionPermission.Read).session
							val dataId = call.parameters.getOrFail("dataId")
							val size = parseSize()

							val imagePath = when (session) {
								is SingleParticleSession ->
									Micrograph.amyloidImagePath(session.dir, dataId)
								is TomographySession ->
									throw BadRequestException("amyloid image is only available for single particle sessions")
								else -> throw BadRequestException("unsupported session type: ${session::class.simpleName}")
							}
							val cacheKey = WebCacheDir.Keys.datum.parameterized("${dataId}_amyloid")
							ImageType.Webp.respondSized(call, imagePath, size.info(session.wwwDir, cacheKey))
								?.respondPlaceholder(call, size)
						}
					}
				}

				route("2dClasses/{twoDClassesId}") {

					get("image/{size}") {
						call.respondExceptions {

							// parse args
							val session = authSession(SessionPermission.Read).session
							val twoDClassesId = call.parameters.getOrFail("twoDClassesId")
							val size = parseSize()

							val imagePath = when (session) {
								is SingleParticleSession -> TwoDClasses.imagePath(session, twoDClassesId)
								is TomographySession -> TwoDClasses.imagePath(session, twoDClassesId)
								else -> throw BadRequestException("unsupported session type: ${session::class.simpleName}")
							}
							val cacheKey = WebCacheDir.Keys.twodClasses.parameterized(twoDClassesId)
							ImageType.Webp.respondSized(call, imagePath, size.info(session.wwwDir, cacheKey))
								?.respondPlaceholder(call, size)
						}
					}

					get("class/{classNum}/image/{size}") {
						call.respondExceptions {

							val session = authSession(SessionPermission.Read).session
							val twoDClassesId = call.parameters.getOrFail("twoDClassesId")
							val classNum = call.parameters.getOrFail("classNum").toIntOrNull()
								?: throw BadRequestException("classNum must be an integer")
							val size = parseSize()

							val classes = TwoDClasses.get(session.idOrThrow, twoDClassesId)?.classes.orEmpty()
							val numClasses = TwoDClasses.sessionMontageClassCount(classes)
							val tileIndex = TwoDClasses.sessionTilePosition(classes, classNum)
							val imagePath = when (session) {
								is SingleParticleSession -> TwoDClasses.imagePath(session, twoDClassesId)
								is TomographySession -> TwoDClasses.imagePath(session, twoDClassesId)
								else -> throw BadRequestException("unsupported session type: ${session::class.simpleName}")
							}
							val cachePath = Class2dTileCache.tile(
								wwwDir = session.wwwDir,
								imagePath = imagePath,
								twoDClassesId = twoDClassesId,
								classNum = classNum,
								numClasses = numClasses,
								size = size,
								tileIndex = tileIndex,
							)
							if (cachePath == null) {
								ImageType.Webp.respondPlaceholder(call, size)
								return@respondExceptions
							}
							ImageType.Webp.respond(call, cachePath)
								?.respondPlaceholder(call, size)
						}
					}
				}
			}
		}
	}


	@Inject
	override lateinit var call: ApplicationCall


	override suspend fun canStart(): Boolean = sanitizeExceptions {
		val user = call.authOrThrow()
		return user.isAdmin || user.hasPermission(User.Permission.EditSession)
	}

	override suspend fun sessionOptions(search: String?, initial: String?, state: String?): List<RemoteOption> = sanitizeExceptions {

		val user = call.authOrThrow()

		// load the session name for the initial options, if any
		val initialOptions = if (initial != null) {
			val sessionId = initial
			listOf(RemoteOption(
				value = sessionId,
				text = Database.instance.sessions.get(sessionId)
					?.let { Session.fromDoc(it).data(user).numberedName }
					?: "(unknown session)"
			))
		} else {
			emptyList()
		}

		val type = state
			?: return emptyList()

		// load sessions for the search query
		val searchOptions = if (search != null) {

			val normalizedSearch = search.lowercase()

			val sessions = Database.instance.sessions.getNamesAndGroupsByType(type) { items ->
 				items
					.filter { user.isAdmin || (it.newestGroupId?.let { gid -> user.hasGroup(gid) } == true) }
					.filter { it.newestNumberedName?.lowercase()?.contains(normalizedSearch) == true }
					.toList()
			}

			sessions.map { session ->
				RemoteOption(
					value = session.sessionId,
					text = session.newestNumberedName ?: "(unnamed session)"
				)
			}
		} else {
			emptyList()
		}

		initialOptions + searchOptions
	}

	override suspend fun groups(): List<Group> = sanitizeExceptions {
		val user = call.authOrThrow()
		return getGroups(user)
	}

	private fun getGroups(user: User): List<Group> =
		if (user.isAdmin || user.hasPermission(User.Permission.EditSession)) {

			// user can see all groups
			Database.instance.groups.getAll()

		} else {

			// show only the groups the user is a member of, if any
			user.groups.toList()
		}

	override suspend fun groupOptions(search: String?, initial: String?, state: String?): List<RemoteOption> = sanitizeExceptions {
		val user = call.authOrThrow()
		return getGroups(user)
			.filter(when {
				search != null -> {{ group -> group.name.lowercase().contains(search.lowercase()) }}
				initial != null -> {{ group -> group.id == initial }}
				else -> {{ false }}
			})
			.map { group ->
				RemoteOption(
					value = group.id,
					text = group.name
				)
			}
	}


	private fun auth(sessionId: String, permission: SessionPermission): AuthInfo<Session> =
		auth<Session>(sessionId, permission)

	override suspend fun running(): RunningSessions = sanitizeExceptions {

		val user = call.authOrThrow()

		// One launch query for all session daemons, then one log query — not N getLog() calls
		// against every historical pyp_sess_* job.
		val jobs = ClusterJob.find(clusterNames = SessionDaemon.values().map { it.clusterJobClusterName })
		val logs = ClusterJob.getLogs(jobs.map { it.idOrThrow })
		val startedOwnerIds = jobs.mapNotNull { job ->
			val log = logs[job.idOrThrow] ?: return@mapNotNull null
			if (log.status() == ClusterJob.Status.Started) job.ownerId else null
		}.toSet()

		val sessions = startedOwnerIds.mapNotNull { Session.fromId(it) }
			.filter { it.isReadableBy(user) }
		SessionListStats.refreshStale(sessions)
		val groupsById = Database.instance.groups.getAll().associateBy { it.idOrThrow }
		val data = sessions.map { session ->
			when (session) {
				is SingleParticleSession -> session.data(user, groupsById)
				is TomographySession -> session.data(user, groupsById)
				else -> error("unsupported session type: ${session::class.simpleName}")
			}
		}

		return RunningSessions(
			singleParticle = data.filterIsInstance<SingleParticleSessionData>(),
			tomography = data.filterIsInstance<TomographySessionData>()
		)
	}

	override suspend fun isRunning(sessionId: String, daemon: SessionDaemon): Boolean = sanitizeExceptions {
		val session = auth(sessionId, SessionPermission.Read).session
		return session.isRunning(daemon)
	}

	override suspend fun daemonsStatus(sessionId: String): SessionDaemonsStatus = sanitizeExceptions {
		val session = auth(sessionId, SessionPermission.Read).session
		return SessionDaemonsStatus(
			running = SessionDaemon.values().map { session.isRunning(it) },
			canceling = SessionDaemon.values().map { session.isCanceling(it) }
		)
	}

	override suspend fun start(sessionId: String, daemon: SessionDaemon) = sanitizeExceptions {
		val authed = auth(sessionId, SessionPermission.Write)
		authed.session.start(daemon)
	}

	override suspend fun restart(sessionId: String, daemon: SessionDaemon) = sanitizeExceptions {
		val session = auth(sessionId, SessionPermission.Write).session
		session.restart(daemon)
	}

	override suspend fun clear(sessionId: String, daemon: SessionDaemon, deleteSessionFiles: Boolean) = sanitizeExceptions {
		val session = auth(sessionId, SessionPermission.Write).session
		val id = session.idOrThrow
		if (deleteSessionFiles && daemon == SessionDaemon.Pypd) {
			session.deleteDataFilesExceptRaw()
			session.deleteLogs()
		}
		when {
			session is TomographySession && daemon == SessionDaemon.Pypd -> {
				// Match TomographyPreprocessingJob / session-data wipe so reload and websocket large data stay empty.
				Database.instance.tiltSeries.deleteAll(id)
				Database.instance.tiltSeriesAvgRot.deleteAll(id)
				Database.instance.tiltSeriesDriftMetadata.deleteAll(id)
				Database.instance.tiltExclusions.delete(id)
				Database.instance.jobPreprocessingFilters.deleteAll(id)
				Database.instance.jobPreprocessingFilters.deleteAll("$id/${PreprocessingFilterType.TABLE.name}")
				Database.instance.jobPreprocessingFilters.deleteAll("$id/${PreprocessingFilterType.PLOT.name}")
				Database.instance.jobPreprocessingFilters.deleteAll("$id/${PreprocessingFilterType.COMBO.name}")
				Database.instance.sessionPreprocessingFilters.deleteAll(id)
				Database.instance.sessionPreprocessingFilters.deleteAll("$id/${PreprocessingFilterType.PLOT.name}")
				Database.instance.sessionPreprocessingFilters.deleteAll("$id/${PreprocessingFilterType.COMBO.name}")
				Database.instance.particleLists.deleteAll(id)
				Database.instance.particles.deleteAllParticles(id)
				Database.instance.sessions.setListStats(id, SessionListStats.empty())
			}
			session is SingleParticleSession && daemon == SessionDaemon.Pypd -> {
				// Match SingleParticlePreprocessingJob wipe so reload and websocket large data stay empty.
				Database.instance.micrographs.deleteAll(id)
				Database.instance.micrographsAvgRot.deleteAll(id)
				Database.instance.jobPreprocessingFilters.deleteAll(id)
				Database.instance.jobPreprocessingFilters.deleteAll("$id/${PreprocessingFilterType.TABLE.name}")
				Database.instance.jobPreprocessingFilters.deleteAll("$id/${PreprocessingFilterType.PLOT.name}")
				Database.instance.jobPreprocessingFilters.deleteAll("$id/${PreprocessingFilterType.COMBO.name}")
				Database.instance.jobPreprocessingFilters.deleteAll("$id/${PreprocessingFilterType.PRISMPYP.name}")
				Database.instance.sessionPreprocessingFilters.deleteAll(id)
				Database.instance.sessionPreprocessingFilters.deleteAll("$id/${PreprocessingFilterType.PLOT.name}")
				Database.instance.sessionPreprocessingFilters.deleteAll("$id/${PreprocessingFilterType.COMBO.name}")
				Database.instance.particleLists.deleteAll(id)
				Database.instance.particles.deleteAllParticles(id)
				Database.instance.sessions.setListStats(id, SessionListStats.empty())
			}
		}
		session.clear(daemon)
	}

	override suspend fun stop(sessionId: String, daemon: SessionDaemon) = sanitizeExceptions {
		val session = auth(sessionId, SessionPermission.Write).session
		session.stop(daemon)
	}

	override suspend fun setSlurmLogin(sessionId: String, slurmLogin: String?) = sanitizeExceptions {
		val session = auth(sessionId, SessionPermission.Write).session
		// running daemons keep the login that accepted them, and their jobs follow them,
		// so the new login applies the next time the session starts
		session.saveSlurmLogin(checkedSlurmLogin(slurmLogin))
	}

	override suspend fun cancel(sessionId: String) = sanitizeExceptions {
		val session = auth(sessionId, SessionPermission.Write).session
		session.cancel()
	}

	override suspend fun cancelJob(sessionId: String, clusterJobId: String) = sanitizeExceptions {
		val auth = auth(sessionId, SessionPermission.Write)
		val clusterJob = auth.user.authSessionClusterJobOrThrow(auth.session, clusterJobId)
		// daemons have their own Stop controls, which let them shut down cleanly
		if (SessionDaemon.getByClusterJobClusterName(clusterJob.clusterName) != null) {
			throw IllegalArgumentException("cluster job $clusterJobId is a session daemon, stop it instead")
		}
		if (clusterJob.ownerId != auth.session.id) {
			throw IllegalArgumentException("cluster job $clusterJobId is not a processing job of this session")
		}
		Cluster.cancelOne(clusterJob)
		Unit
	}

	override suspend fun logs(sessionId: String, daemon: SessionDaemon): SessionLogs = sanitizeExceptions {

		val session = auth(sessionId, SessionPermission.Read).session

		return SessionLogs(
			session.findDaemonJobs(daemon)
				.mapNotNull { job ->
					val log = job.getLog() ?: return@mapNotNull null
					val timestamp = log.submittedTimestamp() ?: return@mapNotNull null
					SessionLogData(
						clusterJobId = job.idOrThrow,
						daemon = daemon,
						timestamp = timestamp,
						status = log.runStatus(),
						launchedTimestamp = log.launchedTimestamp(),
						finishedTimestamp = log.finishedTimestamp(),
					)
				}
		)
	}

	override suspend fun speeds(sessionId: String): SessionSpeeds = sanitizeExceptions {

		val session = auth(sessionId, SessionPermission.Read).session

		return SessionSpeeds(
			transfers = session.readTransferSpeeds()?.gbps ?: emptyList()
		)
	}

	override suspend fun jobsLogs(sessionId: String): SessionJobsLogs {

		val session = auth(sessionId, SessionPermission.Read).session

		return SessionJobsLogs(
			jobs = session.findNonDaemonJobs()
				.mapNotNull { job ->
					// filter down to jobs that have finished
					job.getLog()
						?.history
						?.lastOrNull { it.status == ClusterJob.Status.Ended }
						?.let { job to it }
				}
				.map { (job, historyEntry) ->
					val log = job.getLog()!!
					val arrayInfo = log.arrayProgress?.let {
						ClusterJobData.ArrayInfo(
							size = job.commands.numJobs,
							started = it.numStarted,
							ended = it.numEnded,
							canceled = it.numCanceled,
							failed = it.numFailed
						)
					}
					SessionJobLogData(
						clusterJobId = job.idOrThrow,
						name = job.webName ?: "(no name)",
						timestamp = historyEntry.timestamp,
						size = job.commands.numJobs,
						status = log.runStatus(),
						arrayInfo = arrayInfo,
						launchedTimestamp = log.launchedTimestamp(),
						finishedTimestamp = log.finishedTimestamp(),
						submittedTimestamp = log.submittedTimestamp(),
					)
				}
		)
	}

	override suspend fun getAvgRot(sessionId: String, dataId: String): Option<AvgRotData> = sanitizeExceptions {

		val session = auth(sessionId, SessionPermission.Read).session
		val pypValues = session.pypParametersOrThrow()

		val avgrot = when (session) {
			is SingleParticleSession -> getMicrographOrThrow(session, dataId).getAvgRot()
			is TomographySession -> getTiltSeriesOrThrow(session, dataId).getAvgRot()
			else -> throw ServiceException("unsupported session type: ${session::class.simpleName}")
		}

		return avgrot
			.data(pypValues)
			.toOption()
	}

	override suspend fun getMotion(sessionId: String, dataId: String): Option<MotionData> = sanitizeExceptions {

		val session = auth(sessionId, SessionPermission.Read).session

		val xf = when (session) {
			is SingleParticleSession -> getMicrographOrThrow(session, dataId).xf
			is TomographySession -> getTiltSeriesOrThrow(session, dataId).xf
			else -> throw ServiceException("unsupported session type: ${session::class.simpleName}")
		}

		return xf
			.let { data ->
				MotionData(
					x = data.samples.map { it.x },
					y = data.samples.map { it.y }
				)
			}
			.toOption()
	}

	override suspend fun dataLog(sessionId: String, dataId: String): String = sanitizeExceptions {

		val session = auth(sessionId, SessionPermission.Read).session

		val logs = when (session) {
			is SingleParticleSession -> getMicrographOrThrow(session, dataId).getLogs(session)
			is TomographySession -> getTiltSeriesOrThrow(session, dataId).getLogs(session)
			else -> throw ServiceException("unsupported session type: ${session::class.simpleName}")
		}

		return logs
			.filter { it.timestamp != null && it.type == "pypd" }
			.maxByOrNull { it.timestamp!! }
			?.read()
			?: "(no log for ${session.type} data $dataId)"
	}

	override suspend fun listFilters(sessionId: String, filterType: PreprocessingFilterType): List<String> = sanitizeExceptions {

		auth(sessionId, SessionPermission.Read)

		return PreprocessingFilters.ofSession(sessionId, filterType).getAll()
			.map { it.name }
	}

	override suspend fun getFilter(sessionId: String, name: String, filterType: PreprocessingFilterType): PreprocessingFilter = sanitizeExceptions {

		auth(sessionId, SessionPermission.Read)

		return PreprocessingFilters.ofSession(sessionId, filterType)[name]
			?: throw ServiceException("no filter named $name")
	}

	override suspend fun saveFilter(sessionId: String, filter: PreprocessingFilter, filterType: PreprocessingFilterType) = sanitizeExceptions {

		auth(sessionId, SessionPermission.Write)

		PreprocessingFilters.ofSession(sessionId, filterType).save(filter)
	}

	override suspend fun deleteFilter(sessionId: String, name: String, filterType: PreprocessingFilterType) = sanitizeExceptions {

		auth(sessionId, SessionPermission.Write)

		PreprocessingFilters.ofSession(sessionId, filterType).delete(name)
	}

	override suspend fun filterOptions(search: String?, initial: String?, state: String?): List<RemoteOption> = sanitizeExceptions {

		val sessionId = state
			?: throw BadRequestException("no session given")

		auth(sessionId, SessionPermission.Read)

		val header = listOf(
			RemoteOption(NoneFilterOption, "(None)"),
			RemoteOption(divider = true)
		)

		val options = PreprocessingFilters.ofSession(sessionId).getAll()
			.map { filter ->
				RemoteOption(filter.name)
			}

		return header + options
	}

	override suspend fun export(sessionId: String, request: String /* serialized SessionExportRequest */, slurmValues: ArgValuesToml) = sanitizeExceptions {

		val authed = auth(sessionId, SessionPermission.Write)

		val requestObj = SessionExportRequest.deserialize(request)
		val slurmArgValues = slurmValues.toArgValues(MicromonArgs.args)

		SessionExport.launch(authed.user, authed.session, requestObj, slurmArgValues)
	}

	override suspend fun gainCheckLaunch(sessionId: String, values: ArgValuesToml) = sanitizeExceptions {
		val session = auth(sessionId, SessionPermission.Write).session
		SessionGainCheck.launch(session, values)
	}

	override suspend fun gainCheckStatus(sessionId: String): SessionGainCheckStatus = sanitizeExceptions {
		val session = auth(sessionId, SessionPermission.Read).session
		return SessionGainCheck.status(session)
	}

	override suspend fun cancelExport(exportId: String) = sanitizeExceptions {

		val export = SessionExport.get(exportId)
			?: return
		val session = auth(export.sessionId, SessionPermission.Write).session

		export.cancel(session)
	}

	override suspend fun pickFolder(): String = sanitizeExceptions {

		// NOTE: Be sure to check session create permissions here, like the create function would,
		//       since this function could be used to mine information about the filesytem remotely,
		//       so we want to make sure it's only used by authorized people.
		val user = call.authOrThrow()
		user.authPermissionOrThrow(User.Permission.EditSession)

		// all good: look at the files in the sessions folder and pick a unique name
		val baseName = "new_session"
		fun makePath(name: String) =
			Session.defaultDir() / name

		var path = makePath(baseName)
		var counter = 1
		val numTries = 1000
		for (i in 0 until numTries) {

			if (!path.exists()) {
				return path.toString()
			}

			// already exists: pick a name variant (by adding _c to the end) and try again
			counter += 1
			path = makePath("${baseName}_$counter")
		}

		// no unique name found after a lot of tries
		throw ServiceException("Failed to find a unique folder for the session after $numTries attempts")
	}

	override suspend fun suggestFolderName(name: String): String = sanitizeExceptions {
		val user = call.authOrThrow()
		user.authPermissionOrThrow(User.Permission.EditSession)
		return name.toSafeFileName()
	}

	override suspend fun countSizes(sessionId: String): SessionSizes = sanitizeExceptions {
		val session = auth(sessionId, SessionPermission.Read).session
		SessionSizes(
			filesystemBytes = edu.duke.bartesaghi.micromon.linux.DU.countBytes(session.dir)
		)
	}
}
