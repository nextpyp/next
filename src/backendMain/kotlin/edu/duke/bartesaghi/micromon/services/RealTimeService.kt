package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.cluster.ClusterJobPermission
import edu.duke.bartesaghi.micromon.cluster.arrayElementsAreNamed
import edu.duke.bartesaghi.micromon.cluster.authClusterJobOrThrow
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.linux.DF
import edu.duke.bartesaghi.micromon.linux.TransferWatcher
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.authJobOrThrow
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.mongo.permissions
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.projects.ProjectEventListeners
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.sessions.*
import io.ktor.features.*
import io.ktor.http.cio.websocket.*
import io.ktor.routing.*
import io.ktor.util.cio.*
import io.ktor.websocket.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger


object RealTimeService {

	fun init(routing: Routing) {

		routing.webSocket(RealTimeServices.project) handler@{

			val user = call.authOrThrow()

			// wait to hear which project the user wants
			val msg = incoming.receiveMessage<RealTimeC2S.ListenToProject>(outgoing) ?: return@handler

			// authenticate the user for this project
			val project = user.authProjectOrThrow(ProjectPermission.Read, msg.userId, msg.projectId)

			// route job events to the client
			// NOTE: start listening before reading the current status, so nothing that happens
			//       while the status is on its way gets lost: see EventQueue
			val events = EventQueue(this)
			val listenerId = Backend.instance.projectEventListeners.add(
				msg.userId,
				msg.projectId,
				listeners = object : ProjectEventListeners.Listeners {

					// translate job events into websocket messages

					override suspend fun onRunInit(runId: Int, timestamp: Instant, jobIds: List<String>) {
						events.send(RealTimeS2C.ProjectRunInit(runId, timestamp.toEpochMilli(), jobIds))
					}

					override suspend fun onRunStart(runId: Int) {
						events.send(RealTimeS2C.ProjectRunStart(runId))
					}

					override suspend fun onJobStart(runId: Int, jobId: String) {
						events.send(RealTimeS2C.JobStart(runId, jobId))
					}

					override suspend fun onJobUpdate(job: JobData) {
						events.send(RealTimeS2C.JobUpdate(job))
					}

					override suspend fun onJobFinish(runId: Int, job: JobData, status: RunStatus, errorMessage: String?) {
						events.send(RealTimeS2C.JobFinish(runId, job, status, errorMessage))
					}

					override suspend fun onRunFinish(runId: Int, status: RunStatus) {
						events.send(RealTimeS2C.ProjectRunFinish(runId, status))
					}


					// translate cluster job events into websocket messages

					override suspend fun onClusterJobSubmit(runId: Int, jobId: String, clusterJobId: String, clusterJobWebName: String?, arraySize: Int?) {
						events.send(RealTimeS2C.ClusterJobSubmit(runId, jobId, clusterJobId, clusterJobWebName, arraySize))
					}

					override suspend fun onClusterJobStart(runId: Int, jobId: String, clusterJobId: String) {
						events.send(RealTimeS2C.ClusterJobStart(runId, jobId, clusterJobId))
					}

					override suspend fun onClusterJobStartArray(runId: Int, jobId: String, clusterJobId: String, arrayIndex: Int, numStarted: Int) {
						events.send(RealTimeS2C.ClusterJobArrayStart(runId, jobId, clusterJobId, arrayIndex, numStarted))
					}

					override suspend fun onClusterJobFinishArray(runId: Int, jobId: String, clusterJobId: String, arrayIndex: Int, numEnded: Int, numCanceled: Int, numFailed: Int) {
						events.send(RealTimeS2C.ClusterJobArrayEnd(runId, jobId, clusterJobId, arrayIndex, numEnded, numCanceled, numFailed))
					}

					override suspend fun onClusterJobFinish(runId: Int, jobId: String, clusterJobId: String, resultType: ClusterJobResultType) {
						events.send(RealTimeS2C.ClusterJobEnd(runId, jobId, clusterJobId, resultType))
					}
				}
			)

			val transferListener = edu.duke.bartesaghi.micromon.transfers.ProjectTransferEvents.add(
				msg.userId,
				msg.projectId
			) { transfer ->
				events.send(RealTimeS2C.ProjectTransferUpdate(transfer))
			}

			try {

				// respond with current status of jobs
				val (olderRuns, recentRuns) = slowIOs {
					project.getRunsPartition()
				}
				outgoing.sendMessage(RealTimeS2C.ProjectStatus(
					recentRuns = recentRuns.map { it.toData() },
					hasOlderRuns = olderRuns.isNotEmpty(),
					blocks = Backend.instance.pypArgs.blocks
				))
				for (transfer in edu.duke.bartesaghi.micromon.transfers.ProjectTransfer.listForProject(msg.userId, msg.projectId)) {
					if (transfer.isActive()) {
						outgoing.sendMessage(RealTimeS2C.ProjectTransferUpdate(transfer.toData()))
					}
				}

				// the client has the current status now, so send it everything that happened since
				events.start()

				// wait for the connection to close, then cleanup the listeners
				incoming.waitForClose(outgoing)

			} finally {
				Backend.instance.projectEventListeners.remove(listenerId)
				edu.duke.bartesaghi.micromon.transfers.ProjectTransferEvents.remove(transferListener)
				events.close()
			}
		}

		routing.webSocket(RealTimeServices.runningProjects) handler@{

			val user = call.authOrThrow()
			val msg = incoming.receiveMessage<RealTimeC2S.ListenToRunningProjects>(outgoing)
				?: return@handler

			val listedUserId = user.listedUserId(msg.userId)
			val listenAll = user.isAdmin && listedUserId == user.id
			val known = ConcurrentHashMap.newKeySet<String>()

			fun projectKey(ownerId: String, projectId: String) =
				"$ownerId/$projectId"

			suspend fun visible(ownerId: String, projectId: String): Boolean {
				if (listenAll || projectKey(ownerId, projectId) in known) {
					return true
				}
				return slowIOs {
					val project = Project[ownerId, projectId] ?: return@slowIOs false
					if (ProjectPermission.Read !in user.permissions(project)) {
						return@slowIOs false
					}
					ownerId == listedUserId || listedUserId in project.readerUserIds
				}
			}

			fun numberedJobName(job: Job): String =
				job.jobNumber?.let { number -> "B$number-${job.name}" } ?: job.name

			fun snapshotOf(project: Project): RunningProjectSnapshot {
				val (_, recent) = project.getRunsPartition()
				val active = recent.filter { it.status == RunStatus.Running || it.status == RunStatus.Waiting }
				val jobIds = active.flatMap { run -> run.jobs.map { it.jobId } }.distinct()
				val names = jobIds.mapNotNull { id ->
					val job = Job.fromId(id) ?: return@mapNotNull null
					RunningJobName(id, numberedJobName(job))
				}
				return RunningProjectSnapshot(
					project = project.toData(user),
					recentRuns = active.map { run ->
						ProjectRunData(
							run.idOrThrow,
							run.timestamp.toEpochMilli(),
							run.status,
							run.jobs.map { JobRunData(it.jobId, it.status, emptyList()) }
						)
					},
					jobNames = names
				)
			}

			fun jobName(jobId: String): String? =
				Job.fromId(jobId)?.let { numberedJobName(it) }

			// NOTE: start listening before reading the current state, so nothing that happens
			//       while the snapshot is on its way gets lost: see EventQueue
			val events = EventQueue(this)

			val runnerId = JobRunner.addListener(object : JobRunner.Listener {

				override suspend fun onInit(userId: String, projectId: String, runId: Int, timestamp: Instant, jobIds: List<String>) {
					if (!visible(userId, projectId)) {
						return
					}
					val key = projectKey(userId, projectId)
					if (key !in known) {
						val snapshot = slowIOs {
							val project = Project[userId, projectId] ?: return@slowIOs null
							snapshotOf(project)
						} ?: return
						known.add(key)
						events.send(RealTimeS2C.RunningProjectAdded(snapshot))
						return
					}
					val names = slowIOs { jobIds.mapNotNull { id -> jobName(id)?.let { RunningJobName(id, it) } } }
					events.send(RealTimeS2C.RunningProjectRunInit(
						userId, projectId, runId, timestamp.toEpochMilli(), jobIds, names
					))
				}

				override suspend fun onStart(userId: String, projectId: String, runId: Int) {
					if (!visible(userId, projectId)) {
						return
					}
					events.send(RealTimeS2C.RunningProjectRunStart(userId, projectId, runId))
				}

				override suspend fun onStartJob(userId: String, projectId: String, runId: Int, jobId: String) {
					if (!visible(userId, projectId)) {
						return
					}
					val name = slowIOs { jobName(jobId) }
					events.send(RealTimeS2C.RunningProjectJobStart(userId, projectId, runId, jobId, name))
				}

				override suspend fun onFinishJob(userId: String, projectId: String, runId: Int, job: JobData, status: RunStatus, launchError: String?) {
					if (!visible(userId, projectId)) {
						return
					}
					events.send(RealTimeS2C.RunningProjectJobFinish(userId, projectId, runId, job.jobId, status))
				}

				override suspend fun onFinish(userId: String, projectId: String, runId: Int, status: RunStatus) {
					if (!visible(userId, projectId)) {
						return
					}
					events.send(RealTimeS2C.RunningProjectRunFinish(userId, projectId, runId, status))
				}
			})

			val transferListener = edu.duke.bartesaghi.micromon.transfers.ProjectTransferEvents.add(null, null) { transfer ->
				if (visible(transfer.userId, transfer.projectId)) {
					events.send(RealTimeS2C.RunningProjectTransfer(transfer))
				}
			}

			try {

				val initial = slowIOs {
					listRunningProjectsFor(user, listedUserId).map { project ->
						known.add(projectKey(project.userId, project.projectId))
						snapshotOf(project)
					}
				}
				val activeTransfers = slowIOs {
					edu.duke.bartesaghi.micromon.transfers.ProjectTransfer.listActive().filter { transfer ->
						visible(transfer.userId, transfer.projectId)
					}.map { it.toData() }
				}
				outgoing.sendMessage(RealTimeS2C.RunningProjectsSnapshot(initial, activeTransfers))

				// the client has the current state now, so send it everything that happened since
				events.start()

				incoming.waitForClose(outgoing)

			} finally {
				JobRunner.removeListener(runnerId)
				edu.duke.bartesaghi.micromon.transfers.ProjectTransferEvents.remove(transferListener)
				events.close()
			}
		}

		suspend fun DefaultWebSocketServerSession.micrographsService() {

			val user = call.authOrThrow()

			// wait to hear which job the user wants
			val msg = incoming.receiveMessage<RealTimeC2S.ListenToSingleParticlePreprocessing>(outgoing)
				?: return

			// authenticate the user for this job
			val job = user.authJobOrThrow(ProjectPermission.Read, msg.jobId)

			// route messages to the client
			val eventListeners = (job as? MicrographsJob)
				?.eventListeners
				?: throw BadRequestException("job ${job::class.simpleName} was not a MicrographsJob")
			eventListeners.add(job.idOrThrow)
				.apply {

					onParams = { values ->
						outgoing.trySendMessage(RealTimeS2C.UpdatedParameters(
							pypStats = PypStats.fromArgValues(values)
						))
					}

					onMicrograph = { micrograph ->
						outgoing.trySendMessage(RealTimeS2C.UpdatedMicrograph(micrograph.getMetadata()))
					}
				}
				.use {
					// wait for the connection to close, then cleanup the listeners
					incoming.waitForClose(outgoing)
				}
		}

		routing.webSocket(RealTimeServices.singleParticlePreprocessing) {
			micrographsService()
		}

		routing.webSocket(RealTimeServices.singleParticlePurePreprocessing) {
			micrographsService()
		}

		routing.webSocket(RealTimeServices.singleParticleDenoising) {
			micrographsService()
		}

		routing.webSocket(RealTimeServices.singleParticleDenoisingTrain) {
			micrographsService()
		}

		routing.webSocket(RealTimeServices.singleParticleDenoisingEval) {
			micrographsService()
		}

		routing.webSocket(RealTimeServices.singleParticleSegmentation) {
			micrographsService()
		}

		routing.webSocket(RealTimeServices.singleParticlePrismPyp) {
			micrographsService()
		}

		routing.webSocket(RealTimeServices.singleParticlePicking) {
			micrographsService()
		}

		routing.webSocket(RealTimeServices.singleParticleParticlesTrain) {
			micrographsService()
		}

		routing.webSocket(RealTimeServices.singleParticleParticlesEval) {
			micrographsService()
		}

		/**
		 * [onListen] can register extra per-job listeners for block-specific messages;
		 * whatever it returns is closed with the connection.
		 */
		suspend fun DefaultWebSocketServerSession.tiltSeriesesService(
			onListen: suspend DefaultWebSocketServerSession.(Job) -> AutoCloseable? = { null }
		) {

			val user = call.authOrThrow()

			// wait to hear which job the user wants
			val msg = incoming.receiveMessage<RealTimeC2S.ListenToTiltSerieses>(outgoing)
				?: return

			// authenticate the user for this job
			val job = user.authJobOrThrow(ProjectPermission.Read, msg.jobId)

			// route messages to the client via the listener
			val eventListeners = (job as? TiltSeriesesJob)
				?.eventListeners
				?: throw BadRequestException("job ${job::class.simpleName} was not a TiltSeriesesJob")
			eventListeners.add(job.idOrThrow)
				.apply {

					onParams = { values ->
						outgoing.trySendMessage(RealTimeS2C.UpdatedParameters(
							pypStats = PypStats.fromArgValues(values)
						))
					}

					onTiltSeries = { tiltSeries ->
						val fallback = tiltSeriesMotionXfFallbackIfMissing(job, tiltSeries)
						outgoing.trySendMessage(RealTimeS2C.UpdatedTiltSeries(
							tiltSeries = tiltSeries.getMetadata(job.pypParameters(), fallback)
						))
					}
				}
				.use {
					val extra = onListen(job)
					try {
						// wait for the connection to close, then cleanup the listeners
						incoming.waitForClose(outgoing)
					} finally {
						extra?.close()
					}
				}
		}

		routing.webSocket(RealTimeServices.tomographyPreprocessing) {
			tiltSeriesesService()
		}

		routing.webSocket(RealTimeServices.tomographyPurePreprocessing) {
			tiltSeriesesService()
		}

		routing.webSocket(RealTimeServices.tomographyWarpPreprocessing) {
			tiltSeriesesService()
		}

		routing.webSocket(RealTimeServices.tomographyRelionRefinement) {
			tiltSeriesesService()
		}

		routing.webSocket(RealTimeServices.tomographyDenoisingEval) {
			tiltSeriesesService()
		}

		routing.webSocket(RealTimeServices.tomographyMissAlignInfer) {
			tiltSeriesesService()
		}

		routing.webSocket(RealTimeServices.tomographyMissAlignTrain) {
			tiltSeriesesService { job ->
				val trainJob = job as? TomographyMissAlignTrainJob
					?: return@tiltSeriesesService null
				// listen first, then send what's stored, so no update falls in between
				TomographyMissAlignTrainJob.metricsListeners.add(trainJob.idOrThrow).apply {
					onMetrics = { metrics ->
						outgoing.trySendMessage(RealTimeS2C.MissAlignTrainingMetricsUpdated(metrics))
					}
					runCatching { trainJob.trainingMetrics() }.getOrNull()?.let { metrics ->
						outgoing.trySendMessage(RealTimeS2C.MissAlignTrainingMetricsUpdated(metrics))
					}
				}
			}
		}

		routing.webSocket(RealTimeServices.tomographyPicking) {
			tiltSeriesesService()
		}

		routing.webSocket(RealTimeServices.tomographySegmentationOpen) {
			tiltSeriesesService()
		}

		routing.webSocket(RealTimeServices.tomographySegmentationClosed) {
			tiltSeriesesService()
		}

		routing.webSocket(RealTimeServices.tomographyPickingOpen) {
			tiltSeriesesService()
		}

		routing.webSocket(RealTimeServices.tomographyPickingClosed) {
			tiltSeriesesService()
		}

		routing.webSocket(RealTimeServices.tomographyParticlesEval) {
			tiltSeriesesService()
		}

		routing.webSocket(RealTimeServices.tomographyFulltiltEval) {
			tiltSeriesesService()
		}

		routing.webSocket(RealTimeServices.tomographyEasymodeEval) {
			tiltSeriesesService()
		}

		routing.webSocket(RealTimeServices.tomographyMiloEval) {
			tiltSeriesesService()
		}

		routing.webSocket(RealTimeServices.tomographySessionData) {
			tiltSeriesesService()
		}

		routing.webSocket(RealTimeServices.reconstruction) handler@{

			val user = call.authOrThrow()

			// wait to hear which job the user wants
			val msg = incoming.receiveMessage<RealTimeC2S.ListenToReconstruction>(outgoing)
				?: return@handler

			// authenticate the user for this job
			val job = user.authJobOrThrow(ProjectPermission.Read, msg.jobId)

			// route messages to the client
			val listener = RefinementJobs.eventListeners.add(job.idOrThrow)
			listener.onParams = { values ->
				outgoing.trySendMessage(RealTimeS2C.UpdatedParameters(
					pypStats = PypStats.fromArgValues(values)
				))
			}
			listener.onReconstruction = { reconstruction ->
				outgoing.trySendMessage(RealTimeS2C.UpdatedReconstruction(reconstruction.toData()))
			}
			listener.onRefinement = { refinement ->
				outgoing.trySendMessage(RealTimeS2C.UpdatedRefinement(refinement.toData()))
			}
			listener.onRefinementBundle = { refinementBundle ->
				outgoing.trySendMessage(RealTimeS2C.UpdatedRefinementBundle(refinementBundle.toData()))
			}
			listener.onTwoDClasses = { twoDClasses ->
				outgoing.trySendMessage(RealTimeS2C.UpdatedTwoDClasses(twoDClasses.toData()))
			}
			listener.onCleared = {
				outgoing.trySendMessage(RealTimeS2C.ClearedTwoDClasses())
			}

			// wait for the connection to close, then cleanup the listeners
			incoming.waitForClose(outgoing)
			listener.close()
		}

		routing.webSocket(RealTimeServices.streamLog) handler@{

			val user = call.authOrThrow()

			// wait to hear which job the user wants
			var clusterJob: ClusterJob? = null
			var requestedArrayId: Int? = null
			when (val request = incoming.receiveMessage<RealTimeC2S>(outgoing)) {

				is RealTimeC2S.ListenToStreamLog -> {

					// authenticate the user for this cluster job
					clusterJob = user.authClusterJobOrThrow(ClusterJobPermission.Read, request.clusterJobId)
					requestedArrayId = request.arrayId
				}

				else -> Unit
			}
			if (clusterJob == null) {
				return@handler
			}
			val job = clusterJob

			// an array job is always watched one element at a time, so pick the first if the client
			// didn't name one; it doesn't know the array size until we answer
			val arraySize = try {
				job.commands.arraySize
			} catch (t: Throwable) {
				Backend.log.warn("Failed to read array size for stream log {}", job.id, t)
				null
			}
			val initialArrayId = when {
				arraySize == null -> null
				else -> (requestedArrayId ?: 1).coerceIn(1, arraySize)
			}

			// route log entries to the client
			// registered before the history is read, so a record arriving during that read is not lost
			val listener = StreamLog.addListener(job.idOrThrow, initialArrayId)

			// Drain the mailbox on this connection, not on pyp's JSON-RPC coroutine. add() offers
			// without waiting, so a slow tab cannot stall slurm_ended on the shared IO pool.
			val pump = launch {
				val batch = ArrayList<StreamLogMsg>(STREAM_LOG_LIVE_BATCH)
				suspend fun flush() {
					if (batch.isNotEmpty()) {
						outgoing.trySendMessage(RealTimeS2C.StreamLogMsgs(ArrayList(batch), listener.arrayId))
						batch.clear()
					}
				}
				suspend fun sendEnd(result: ClusterJob.Result) {
					flush()
					outgoing.trySendMessage(RealTimeS2C.StreamLogEnd(result.type, result.exitCode))
				}
				listener.deliver { first ->
					// drain whatever else is already waiting so a burst shares a frame, then send:
					// a lone line is not held until the batch fills
					var event: StreamLog.Event? = first
					while (event != null) {
						when (val e = event) {
							is StreamLog.Event.Msg -> {
								batch.add(e.msg)
								if (batch.size >= STREAM_LOG_LIVE_BATCH) {
									flush()
								}
								event = listener.poll()
							}
							is StreamLog.Event.End -> {
								sendEnd(e.result)
								event = listener.poll()
							}
						}
					}
					flush()
				}
			}

			suspend fun sendInit(arrayId: Int?) {
				job.sendStreamLogInit(outgoing, arrayId)
			}

			try {

				sendInit(initialArrayId)

				// wait for the connection to close, handling element switches while we do
				incoming.waitForClose(outgoing) { msg ->
					when (msg) {

						is RealTimeC2S.SwitchStreamLogElement -> {
							if (arraySize != null) {
								val arrayId = msg.arrayId.coerceIn(1, arraySize)
								// switched before the history is read, for the same reason as above
								listener.arrayId = arrayId
								sendInit(arrayId)
							}
						}

						else -> Unit
					}
				}

			} finally {
				listener.close()
				pump.cancel()
			}
		}

		routing.webSocket(RealTimeServices.singleParticleSession) handler@{

			val user = call.authOrThrow()

			// wait to hear which session the user wants
			val request = incoming.receiveMessage<RealTimeC2S.ListenToSession>(outgoing)
				?: return@handler
			user.authSessionOrThrow(request.sessionId, SessionPermission.Read)

			val session = SingleParticleSession.fromIdOrThrow(request.sessionId)

			// route all session events to the client
			// NOTE: start listening before reading the current status, so nothing that happens while
			//       the status and the large data are on their way gets lost: see EventQueue
			val events = EventQueue(this)
			val listener = makeSessionListener(session, events)

			// set up single-particle events
			listener.onParams = { values ->
				events.send(RealTimeS2C.UpdatedParameters(
					pypStats = PypStats.fromArgValues(values)
				))
			}
			listener.onMicrograph = listener@{ micrographId ->
				val micrograph = Micrograph.get(session.idOrThrow, micrographId) ?: return@listener
				events.send(RealTimeS2C.SessionMicrograph(micrograph.getMetadata()))
			}
			listener.onTwoDClasses = listener@{ twoDClasses ->
				val shown = slowIOs {
					twoDClasses.forSessionDisplay(TwoDClasses.imagePath(session, twoDClasses.twoDClassesId))
				}
				events.send(RealTimeS2C.SessionTwoDClasses(shown.toData()))
			}
			listener.onExport = listener@{ export ->
				events.send(RealTimeS2C.SessionExport(export.toData()))
			}

			try {

				// report the current session status
				outgoing.sendSessionStatus(session)

				// send the large data (can take a while, so send it after the session status)
				slowIOs {
					outgoing.sendSessionLargeData(
						autoParticlesCount = Database.instance.particles.countAllParticles(session.idOrThrow, ParticlesList.AutoParticles),
						twoDClasses = TwoDClasses.getAll(session.idOrThrow).map { classes ->
							classes.forSessionDisplay(TwoDClasses.imagePath(session, classes.twoDClassesId)).toData()
						}
					) { chunks ->
						Micrograph.getAllAsync(session.idOrThrow) { cursor ->
							for (micrograph in cursor) {
								chunks.addMicrograph(micrograph.getMetadata())
							}
						}
					}
				}

			} catch (t: Throwable) {
				attempt { listener.close() }
				events.close()
				throw t
			}

			// the client has the current state now, so send it everything that happened since
			events.start()

			val filesystemListener = makeFilesystemListener(outgoing)
			val transfers = makeTransferListener(session, outgoing)

			// start the transfer listener
			outgoing.trySendMessage(RealTimeS2C.SessionTransferInit(
				files = transfers.watchSession(session)
			))

			// wait for the connection to close, then cleanup the listeners
			try {
				incoming.waitForClose(outgoing) { msg ->
					when (msg) {

						// but if the session settings change, update the transfer listener
						is RealTimeC2S.SessionSettingsSaved -> {
							outgoing.trySendMessage(RealTimeS2C.SessionTransferInit(
								files = transfers.watchSession(session)
							))
						}

						// don't care about other messages
						else -> Unit
					}
				}
			} finally {

				// do all the cleanup steps, but independently
				// ie, if one step fails, still try to do the other steps
				attempt { Backend.instance.filesystems.listeners.remove(filesystemListener) }
				attempt { listener.close() }
				attempt { events.close() }
				slowIOs {
					attempt { transfers.stopAndWait() }
				}
			}
		}

		routing.webSocket(RealTimeServices.tomographySession) handler@{

			val user = call.authOrThrow()

			// wait to hear which session the user wants
			val request = incoming.receiveMessage<RealTimeC2S.ListenToSession>(outgoing)
				?: return@handler
			user.authSessionOrThrow(request.sessionId, SessionPermission.Read)

			val session = TomographySession.fromIdOrThrow(request.sessionId)

			// route all session events to the client
			// NOTE: start listening before reading the current status, so nothing that happens while
			//       the status and the large data are on their way gets lost: see EventQueue
			val events = EventQueue(this)
			val listener = makeSessionListener(session, events)

			// set up tomography events
			listener.onParams = { values ->
				events.send(RealTimeS2C.UpdatedParameters(
					pypStats = PypStats.fromArgValues(values)
				))
			}
			listener.onTiltSeries = listener@{ tiltSeriesId ->
				val tiltSeries = TiltSeries.get(session.idOrThrow, tiltSeriesId) ?: return@listener
				events.send(RealTimeS2C.SessionTiltSeries(
					tiltSeries = tiltSeries.getMetadata(session.pypParameters())
				))
			}
			listener.onTwoDClasses = listener@{ twoDClasses ->
				val shown = slowIOs {
					twoDClasses.forSessionDisplay(TwoDClasses.imagePath(session, twoDClasses.twoDClassesId))
				}
				events.send(RealTimeS2C.SessionTwoDClasses(shown.toData()))
			}
			listener.onExport = listener@{ export ->
				events.send(RealTimeS2C.SessionExport(export.toData()))
			}

			try {

				// report the current session status
				outgoing.sendSessionStatus(session)

				// send the large data (can take a while, so send it after the session status)
				val sessionPypValues = session.pypParameters()
				slowIOs {
					outgoing.sendSessionLargeData(
						autoVirionsCount = Database.instance.particles.countAllParticles(session.idOrThrow, ParticlesList.AutoVirions),
						autoParticlesCount = Database.instance.particles.countAllParticles(session.idOrThrow, ParticlesList.AutoParticles),
						twoDClasses = TwoDClasses.getAll(session.idOrThrow).map { classes ->
							classes.forSessionDisplay(TwoDClasses.imagePath(session, classes.twoDClassesId)).toData()
						}
					) { chunks ->
						TiltSeries.getAllAsync(session.idOrThrow) { cursor ->
							for (tiltSeries in cursor) {
								chunks.addTiltSeries(tiltSeries.getMetadata(sessionPypValues))
							}
						}
					}
				}

			} catch (t: Throwable) {
				attempt { listener.close() }
				events.close()
				throw t
			}

			// the client has the current state now, so send it everything that happened since
			events.start()

			val filesystemListener = makeFilesystemListener(outgoing)
			val transfers = makeTransferListener(session, outgoing)

			// start the transfer listener
			outgoing.trySendMessage(RealTimeS2C.SessionTransferInit(
				files = transfers.watchSession(session)
			))

			// wait for the connection to close, then cleanup the listeners
			try {
				incoming.waitForClose(outgoing) { msg ->
					when (msg) {

						// but if the session settings change, update the transfer listener
						is RealTimeC2S.SessionSettingsSaved -> {
							outgoing.trySendMessage(RealTimeS2C.SessionTransferInit(
								files = transfers.watchSession(session)
							))
						}

						// don't care about other messages
						else -> Unit
					}
				}
			} finally {

				// do all the cleanup steps, but independently
				// ie, if one step fails, still try to do the other steps
				attempt { Backend.instance.filesystems.listeners.remove(filesystemListener) }
				attempt { listener.close() }
				attempt { events.close() }
				slowIOs {
					attempt { transfers.stopAndWait() }
				}
			}
		}

		routing.webSocket(RealTimeServices.tomographyDrgnTrain) handler@{

			val user = call.authOrThrow()

			// wait to hear which job the user wants
			val msg = incoming.receiveMessage<RealTimeC2S.ListenToTomographyDrgnTrain>(outgoing)
				?: return@handler

			// authenticate the user for this job
			val job = user.authJobOrThrow(ProjectPermission.Read, msg.jobId)

			// route messages to the client
			val listener = TomographyDrgnTrainJob.eventListeners.add(job.idOrThrow)
			listener.onConvergence = { convergence ->
				outgoing.trySendMessage(RealTimeS2C.TomographyDrgnTrainConvergence(
					convergence = convergence
				))
			}

			// wait for the connection to close, then cleanup the listeners
			incoming.waitForClose(outgoing)
			listener.close()
		}
	}

	private fun TransferWatcher.watchSession(session: Session): List<RealTimeS2C.SessionTransferInit.FileInfo> {

		val transferFolders = session.transferFolders()
			?: return emptyList()

		return watch(transferFolders.source, transferFolders.dest)
			.map { fileInfo ->
				RealTimeS2C.SessionTransferInit.FileInfo(
					fileInfo.path.fileName.toString(),
					fileInfo.bytesTotal,
					fileInfo.bytesTransfered
				)
			}
	}

	private suspend fun SendChannel<Frame>.sendSessionStatus(session: Session) {

		slowIOs {
			// send the initial status
			// NOTE: this should be FAST so the UI feels responsive
			sendMessage(RealTimeS2C.SessionStatus(

			daemonsRunning = SessionDaemon.values()
				.map { daemon -> session.isRunning(daemon) },

			daemonsCanceling = SessionDaemon.values()
				.map { daemon -> session.isCanceling(daemon) },

			jobsRunning = session.runningJobs()
				.map { job ->
					val log = job.getLog()
					val arrayInfo = log?.arrayProgress?.let {
						ClusterJobData.ArrayInfo(
							size = job.commands.numJobs,
							started = it.numStarted,
							ended = it.numEnded,
							canceled = it.numCanceled,
							failed = it.numFailed
						)
					}
					RealTimeS2C.SessionRunningJob(
						jobId = job.idOrThrow,
						name = job.webName ?: "(unknown)",
						size = job.commands.numJobs,
						status = log?.runStatus() ?: RunStatus.Waiting,
						arrayInfo = arrayInfo,
						launchedTimestamp = log?.launchedTimestamp(),
						finishedTimestamp = log?.finishedTimestamp(),
						submittedTimestamp = log?.submittedTimestamp(),
					)
				}
		))

		// send the small data
		sendMessage(RealTimeS2C.SessionSmallData(
			exports = SessionExport.getAll(session.idOrThrow)
				.map { it.toData() }
		))
		}
	}

	/**
	 * The state of one stream: an array element's when [arrayId] is given, the whole job's when not.
	 *
	 * Sent on connect and again after each element switch, so a switch replays that element's history
	 * instead of leaving an empty pane waiting for the next record.
	 */
	private suspend fun ClusterJob.sendStreamLogInit(outgoing: SendChannel<Frame>, arrayId: Int?) {

		slowIOs {
			val result = streamLogResult(arrayId)
			val failedArrayIds = if (arrayId != null) {
				Database.instance.cluster.log
					.findArrayIdsByResultType(idOrThrow, ClusterJobResultType.Failure)
					.sorted()
			} else {
				emptyList()
			}
			val elementsAreNamed = try {
				arrayId != null && commands.arrayElementsAreNamed()
			} catch (t: Throwable) {
				Backend.log.warn("Failed to read array element names for stream log {}", id, t)
				false
			}
			val chunk = ArrayList<StreamLogMsg>(STREAM_LOG_INIT_CHUNK)

			suspend fun flush(last: Boolean) {
				outgoing.sendMessage(RealTimeS2C.StreamLogInit(
					messages = ArrayList(chunk),
					resultType = result?.type,
					exitCode = result?.exitCode,
					arrayId = arrayId,
					arraySize = if (arrayId != null) {
						try {
							commands.arraySize
						} catch (t: Throwable) {
							Backend.log.warn("Failed to read array size for stream log init {}", id, t)
							arrayId
						}
					} else {
						null
					},
					failedArrayIds = failedArrayIds,
					elementsAreNamed = elementsAreNamed,
					last = last
				))
				chunk.clear()
			}

			StreamLog.forEachCollapsed(idOrThrow, arrayId) { msg ->
				chunk.add(msg)
				if (chunk.size >= STREAM_LOG_INIT_CHUNK) {
					flush(last = false)
				}
			}
			flush(last = true)
		}
	}

	private fun makeSessionListener(session: Session, events: EventQueue): SessionEvents.Listener {

		val listener = session.type.events.addListener(session.idOrThrow)

		listener.onDaemonSubmitted = { jobId, daemon ->
			events.send(RealTimeS2C.SessionDaemonSubmitted(jobId, daemon))
		}
		listener.onDaemonStarted = { jobId, daemon ->
			events.send(RealTimeS2C.SessionDaemonStarted(jobId, daemon))
		}
		listener.onDaemonFinished = { jobId, daemon ->
			events.send(RealTimeS2C.SessionDaemonFinished(jobId, daemon))
		}
		listener.onJobSubmitted = { jobId, name, size ->
			events.send(RealTimeS2C.SessionJobSubmitted(jobId, name, size))
		}
		listener.onJobStarted = { jobId ->
			events.send(RealTimeS2C.SessionJobStarted(jobId))
		}
		listener.onJobArrayStart = { jobId, numStarted ->
			events.send(RealTimeS2C.SessionJobArrayStart(jobId, numStarted))
		}
		listener.onJobArrayEnd = { jobId, numEnded, numCanceled, numFailed ->
			events.send(RealTimeS2C.SessionJobArrayEnd(jobId, numEnded, numCanceled, numFailed))
		}
		listener.onJobFinished = { jobId, resultType ->
			events.send(RealTimeS2C.SessionJobFinished(jobId, resultType))
		}

		return listener
	}

	private suspend fun makeFilesystemListener(outgoing: SendChannel<Frame>): Long {

		suspend fun List<DF.Filesystem>.send() {
			outgoing.sendMessage(RealTimeS2C.SessionFilesystems(
				filesystems = this
					.filter { fs ->
						// don't show temporary filesystems
						fs.type !in listOf("tmpfs", "devtmpfs", "overlay", "xfs") && fs.mountedOn.isDirectory()
					}
					.map { fs ->
						RealTimeS2C.SessionFilesystem(
							path = fs.mountedOn.toString(),
							type = fs.type,
							bytes = fs.bytes,
							bytesUsed = fs.bytesUsed
						)
					}
			))
		}

		// report the current filesystems
		Backend.instance.filesystems.filesystems().send()

		// route filesystem events to the client
		return Backend.instance.filesystems.listeners.add { filesystems ->
			filesystems.send()
		}
	}

	private fun makeTransferListener(session: Session, outgoing: SendChannel<Frame>): TransferWatcher {

		// TODO: should we filter out certain files?
		val transfers = TransferWatcher().apply {
			onWaiting = { path ->
				outgoing.trySendMessage(RealTimeS2C.SessionTransferWaiting(path.fileName.toString()))
			}
			onStarted = { path, bytesTotal ->
				outgoing.trySendMessage(RealTimeS2C.SessionTransferStarted(path.fileName.toString(), bytesTotal))
			}
			onProgress = { path, bytesTransferred ->
				outgoing.trySendMessage(RealTimeS2C.SessionTransferProgress(path.fileName.toString(), bytesTransferred))
			}
			onFinished = { path ->
				outgoing.trySendMessage(RealTimeS2C.SessionTransferFinished(path.fileName.toString()))
			}
			onSpeedSample = { gbps ->
				session.appendTransferSpeed(gbps)
			}
		}

		return transfers
	}

	private fun attempt(block: () -> Unit) {
		try {
			block()
		} catch (t: Throwable) {
			Backend.log.error("Error cleaning up real-time connection", t)
		}
	}
}


 fun Route.webSocket(
	path: String,
	handler: suspend DefaultWebSocketServerSession.() -> Unit
) {
	webSocket(path, null) {
		try {
			handler()
		} catch (t: Throwable) {
			when (t) {

				// don't handle low-level IO exceptions, let ktor deal with them
				is CancellationException,
				is ChannelIOException -> throw t

				// translate exceptions we want the client to see into error messages and send them back
				is AuthException ->
					outgoing.trySendMessage(RealTimeS2C.Error(
						name = t::class.simpleName,
						msg = t.message
					))

				// send back external info only on these exceptions
				is AuthExceptionWithInternal -> {
					val e = t.external()
					outgoing.trySendMessage(RealTimeS2C.Error(
						name = e::class.simpleName,
						msg = e.message
					))
				}

				// hide everything else from the caller, these error details should stay internal
				else -> {
					outgoing.trySendMessage(RealTimeS2C.Error(
						name = "InternalError",
						msg = "See the server error log for more details"
					))

					// rethrow the error so it actually makes it into the server log
					throw t
				}
			}
		}
	}
}


private const val SESSION_LARGE_DATA_CHUNK = 500
private const val STREAM_LOG_INIT_CHUNK = 250
private const val STREAM_LOG_LIVE_BATCH = 32

private class SessionLargeDataChunks {

	val micrographs = ArrayList<MicrographMetadata>(SESSION_LARGE_DATA_CHUNK)
	val tiltSerieses = ArrayList<TiltSeriesData>(SESSION_LARGE_DATA_CHUNK)
	private var first = true

	suspend fun addMicrograph(outgoing: SendChannel<Frame>, item: MicrographMetadata, header: SessionLargeDataHeader) {
		micrographs.add(item)
		if (micrographs.size >= SESSION_LARGE_DATA_CHUNK) {
			flush(outgoing, header, last = false)
		}
	}

	suspend fun addTiltSeries(outgoing: SendChannel<Frame>, item: TiltSeriesData, header: SessionLargeDataHeader) {
		tiltSerieses.add(item)
		if (tiltSerieses.size >= SESSION_LARGE_DATA_CHUNK) {
			flush(outgoing, header, last = false)
		}
	}

	suspend fun flush(outgoing: SendChannel<Frame>, header: SessionLargeDataHeader, last: Boolean) {
		outgoing.sendMessage(RealTimeS2C.SessionLargeData(
			autoVirionsCount = if (first) header.autoVirionsCount else 0,
			autoParticlesCount = if (first) header.autoParticlesCount else 0,
			micrographs = ArrayList(micrographs),
			tiltSerieses = ArrayList(tiltSerieses),
			twoDClasses = if (first) header.twoDClasses else emptyList(),
			last = last
		))
		micrographs.clear()
		tiltSerieses.clear()
		first = false
	}
}

private class SessionLargeDataHeader(
	val autoVirionsCount: Long,
	val autoParticlesCount: Long,
	val twoDClasses: List<TwoDClassesData>
)

private class SessionCatalogEmitter(
	private val outgoing: SendChannel<Frame>,
	private val header: SessionLargeDataHeader,
	private val chunks: SessionLargeDataChunks = SessionLargeDataChunks()
) {
	suspend fun addMicrograph(item: MicrographMetadata) =
		chunks.addMicrograph(outgoing, item, header)

	suspend fun addTiltSeries(item: TiltSeriesData) =
		chunks.addTiltSeries(outgoing, item, header)

	suspend fun finish() =
		chunks.flush(outgoing, header, last = true)
}

private suspend fun SendChannel<Frame>.sendSessionLargeData(
	autoVirionsCount: Long = 0,
	autoParticlesCount: Long = 0,
	twoDClasses: List<TwoDClassesData> = emptyList(),
	fill: suspend (SessionCatalogEmitter) -> Unit
) {
	val emitter = SessionCatalogEmitter(
		this,
		SessionLargeDataHeader(autoVirionsCount, autoParticlesCount, twoDClasses)
	)
	fill(emitter)
	emitter.finish()
}

fun Frame.toMessage(): RealTimeC2S {

	if (!fin) {
		throw Error("Frame is fragmented... shouldn't happen on a non-raw KTor websocket handler")
	}

	return when (this) {
		is Frame.Text -> RealTimeC2S.fromJson(data.toString(Charsets.UTF_8))
		else -> throw Error("not a text frame")
	}
}

/**
 * Waits for the next message and returns it.
 * Throws an excepion if the message has an unexpected type.
 * Returns null if the connection was closed.
 */
private suspend inline fun <reified M:RealTimeC2S> ReceiveChannel<Frame>.receiveMessage(outgoing: SendChannel<Frame>): M? {

	// listen to incoming messages
	for (frame in this) {

		// check for the expected message
		when (val msg = frame.toMessage()) {

			// but also respond to ping messages
			is RealTimeC2S.Ping -> outgoing.sendMessage(RealTimeS2C.Pong())

			// the message we wanted
			is M -> return msg

			// anything else is an error
			else -> throw UnexpectedMessageException(msg)
		}
	}

	// channel closed, no more messages
	return null
}

class UnexpectedMessageException(val msg: Any) : IllegalArgumentException("message type: ${msg::class.simpleName}")

private suspend fun ReceiveChannel<Frame>.waitForClose(outgoing: SendChannel<Frame>, messageHandler: suspend (RealTimeC2S) -> Unit = {}) {
	try {

		// listen for incoming messages until we can't anymore
		// respond to pings, but ignore the rest
		for (frame in this) {
			when (val msg = frame.toMessage()) {
				is RealTimeC2S.Ping -> outgoing.sendMessage(RealTimeS2C.Pong())
				else -> messageHandler(msg)
			}
		}

	} catch (ex: Throwable) {
		// ignore exceptions, usually they just mean the connection closed
		// which is what we wanted anyway
	}
}

private suspend inline fun <reified M:RealTimeS2C> SendChannel<Frame>.sendMessage(msg: M) {
	send(Frame.Text(msg.toJson()))
}

/**
 * The messages that event listeners want to send to one client, in the order the events happened.
 *
 * Listeners run inside whatever caused the event, like the request a cluster job makes when it ends.
 * Sending straight to the websocket from there has two problems this queue avoids:
 *
 * A client that stops reading makes the send wait, which holds up the event for every other listener,
 * and a client that just went away makes it throw. Queueing a message does neither.
 *
 * And a listener registered only after the client was sent the current state misses whatever happens
 * in between, for good. So register listeners first, send the current state, then call start():
 * anything that happened in the meantime is delivered right after the state it applies to.
 * That can repeat an event the state already reflects, so clients must tolerate that.
 */
private class EventQueue(private val session: WebSocketSession) {

	private val frames = Channel<Frame>(Channel.UNLIMITED)
	private val backlog = AtomicInteger(0)
	private val overflowed = AtomicBoolean(false)
	// NOTE: spelled out, since plain `Job` means a project block in this file
	private var pump: kotlinx.coroutines.Job? = null

	/** Queues a message for the client. Never waits and never throws, so any listener can call it. */
	fun send(msg: RealTimeS2C) {

		if (overflowed.get()) {
			return
		}

		// a client this far behind isn't reading anymore: stop holding messages for it and end the connection.
		// If it's still there after all, it reconnects and gets the current state again.
		if (backlog.incrementAndGet() > MAX_BACKLOG) {
			if (overflowed.compareAndSet(false, true)) {
				Backend.log.warn("A realtime client fell more than {} messages behind, closing its connection", MAX_BACKLOG)
				frames.close()
			}
			return
		}

		try {
			frames.trySend(Frame.Text(msg.toJson()))
		} catch (t: Throwable) {
			Backend.log.error("Failed to queue a realtime message", t)
		}
	}

	/** Starts sending the queued messages to the client. Call once the client has been sent the current state. */
	fun start() {
		pump = session.launch {
			try {
				for (frame in frames) {
					backlog.decrementAndGet()
					session.outgoing.send(frame)
				}
				if (overflowed.get()) {
					session.close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "too many pending messages"))
				}
			} catch (ex: ClosedSendChannelException) {
				// user disconnected, nothing left to do
			} catch (ex: CancellationException) {
				throw ex
			} catch (t: Throwable) {
				Backend.log.error("Failed to send realtime messages", t)
			}
		}
	}

	fun close() {
		frames.close()
		pump?.cancel()
	}

	companion object {
		const val MAX_BACKLOG = 5000
	}
}

/** try to send the message, but don't throw an exception if no one's listening anymore */
private suspend inline fun <reified M:RealTimeS2C> SendChannel<Frame>.trySendMessage(msg: M) {
	try {
		// see if anyone's listening first
		if (!isClosedForSend) {
			sendMessage(msg)
		}
			} catch (ex: ClosedSendChannelException) {
				// user disconnected, ignore the exception

			} catch (ex: CancellationException) {
				throw ex

			} catch (ex: Throwable) {
				ex.printStackTrace(System.err)
			}
}
