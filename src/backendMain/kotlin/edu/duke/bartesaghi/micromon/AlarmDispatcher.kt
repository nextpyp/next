package edu.duke.bartesaghi.micromon

import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.cluster.ClusterJobOwner
import edu.duke.bartesaghi.micromon.cluster.findOwner
import edu.duke.bartesaghi.micromon.jobs.JobRunner
import edu.duke.bartesaghi.micromon.linux.DF
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.StoredAlarmSettings
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.services.AlarmEventFlags
import edu.duke.bartesaghi.micromon.services.ClusterJobResultType
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.ProjectTransferStatus
import edu.duke.bartesaghi.micromon.services.RunStatus
import edu.duke.bartesaghi.micromon.services.SessionDaemon
import edu.duke.bartesaghi.micromon.services.SessionData
import edu.duke.bartesaghi.micromon.sessions.Session
import edu.duke.bartesaghi.micromon.transfers.ProjectTransferEvents
import org.slf4j.LoggerFactory


/**
 * Sends Slack / Teams / Discord / email notifications for opted-in users when
 * project runs, sessions, transfers, or filesystem low-space events fire.
 */
object AlarmDispatcher {

	private val log = LoggerFactory.getLogger(javaClass)

	private const val FS_ALERT_TYPE = "alarm_fs_low_space"
	private const val DEFAULT_INTERVAL_HRS = 6
	private const val NsPerHr = 60L * 60L * 1_000_000_000L

	private var started = false
	private var backend: Backend? = null

	fun init(backend: Backend) {
		if (started) return
		started = true
		this.backend = backend

		JobRunner.addListener(object : JobRunner.Listener {
			override suspend fun onInit(userId: String, projectId: String, runId: Int, timestamp: java.time.Instant, jobIds: List<String>) {}
			override suspend fun onStart(userId: String, projectId: String, runId: Int) {}
			override suspend fun onStartJob(userId: String, projectId: String, runId: Int, jobId: String) {}

			override suspend fun onFinishJob(
				userId: String,
				projectId: String,
				runId: Int,
				job: JobData,
				status: RunStatus,
				launchError: String?
			) {
				if (status != RunStatus.Failed) return
				notifyUser(userId, { it.projectJobFailed }) {
					val projectName = projectName(userId, projectId)
					val err = launchError?.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""
					"Project job failed: $projectName / run #$runId — ${job.numberedName}$err" +
						projectLink(userId, projectId)
				}
			}

			override suspend fun onFinish(userId: String, projectId: String, runId: Int, status: RunStatus) {
				when (status) {
					RunStatus.Succeeded -> notifyUser(userId, { it.projectRunSucceeded }) {
						val projectName = projectName(userId, projectId)
						"Project run succeeded: $projectName / run #$runId" +
							projectLink(userId, projectId)
					}
					RunStatus.Failed -> notifyUser(userId, { it.projectRunFailed }) {
						val projectName = projectName(userId, projectId)
						"Project run failed: $projectName / run #$runId" +
							projectLink(userId, projectId)
					}
					else -> {}
				}
			}
		})

		ClusterJob.addListener(object : ClusterJob.Listener {
			override suspend fun onEnd(ownerId: String?, dbid: String, resultType: ClusterJobResultType) {
				val clusterJob = ClusterJob.get(dbid) ?: return
				val owner = clusterJob.findOwner() as? ClusterJobOwner.Session ?: return
				val session = owner.session
				val daemon = SessionDaemon.getByClusterJobClusterName(clusterJob.clusterName)
				val sessionName = SessionData.numberedName(session.sessionNumber, session.newestArgs().name)

				if (daemon != null) {
					// Only the main daemon (streampyp) marks the session lifecycle end.
					// Sub-daemons (pypd, fypd) finish separately and would triple-notify.
					if (daemon.isMainDaemon) {
						notifyUser(session.userId, { it.sessionDaemonFinished }) {
							"Session daemon finished: $sessionName (${daemon.filename}) — ${resultType.name}" +
								sessionLink(session)
						}
					}
				} else if (resultType == ClusterJobResultType.Failure) {
					val jobLabel = clusterJob.webName ?: "session job"
					notifyUser(session.userId, { it.sessionJobFailed }) {
						"Session job failed: $sessionName — $jobLabel" +
							sessionLink(session)
					}
				}
			}
		})

		ProjectTransferEvents.add(null, null) { transfer ->
			when (transfer.status) {
				ProjectTransferStatus.Finished -> notifyUser(transfer.userId, { it.transferSucceeded }) {
					"Transfer finished: ${transfer.label}" +
						projectLink(transfer.userId, transfer.projectId)
				}
				ProjectTransferStatus.Failed, ProjectTransferStatus.Canceled ->
					notifyUser(transfer.userId, { it.transferFailed }) {
						val err = transfer.error?.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""
						"Transfer ${transfer.status.name.lowercase()}: ${transfer.label}$err" +
							projectLink(transfer.userId, transfer.projectId)
					}
				else -> {}
			}
		}

		backend.filesystems.listeners.add { filesystems ->
			checkFilesystemLowSpace(backend, filesystems)
		}

		log.info("AlarmDispatcher started")
	}

	private suspend fun checkFilesystemLowSpace(backend: Backend, filesystems: List<DF.Filesystem>) {
		val configs = backend.filesystems.configs
		if (configs.isEmpty()) return

		val recipients = try {
			Database.instance.alarmSettings.listFilesystemLowSpaceRecipients()
		} catch (t: Throwable) {
			log.warn("Failed to load filesystem alarm recipients", t)
			return
		}
		if (recipients.isEmpty()) return

		for (cfs in configs) {
			val alertConfig = cfs.lowSpaceAlert ?: continue
			val fs = matchFilesystem(cfs, filesystems) ?: continue
			if (fs.gibFree >= alertConfig.GiB) continue

			val message =
				"Low space: ${cfs.name} (${fs.gibFree} GiB free, alert below ${alertConfig.GiB} GiB)"

			for (recipient in recipients) {
				if (!shouldSendFilesystemAlert(recipient.userId, cfs.name, alertConfig.intervalHrs)) {
					continue
				}
				deliver(recipient, { it.filesystemLowSpace }, message)
				markFilesystemAlertSent(recipient.userId, cfs.name)
			}
		}
	}

	private fun matchFilesystem(cfs: Config.Web.Filesystem, filesystems: List<DF.Filesystem>): DF.Filesystem? =
		filesystems
			.filter { cfs.dir.startsWith(it.mountedOn) }
			.maxByOrNull { it.mountedOn.nameCount }

	private fun shouldSendFilesystemAlert(userId: String, fsName: String, intervalHrs: Int): Boolean {
		val alert = Database.instance.alerts.get(FS_ALERT_TYPE, "$userId:$fsName")
		val last = alert.lastNotificationNs ?: return true
		val elapsedHrs = (System.nanoTime() - last) / NsPerHr
		val interval = if (intervalHrs > 0) intervalHrs else DEFAULT_INTERVAL_HRS
		return elapsedHrs > interval
	}

	private fun markFilesystemAlertSent(userId: String, fsName: String) {
		val alert = Database.instance.alerts.get(FS_ALERT_TYPE, "$userId:$fsName")
		alert.lastNotificationNs = System.nanoTime()
		Database.instance.alerts.put(alert)
	}

	private fun notifyUser(
		userId: String,
		flag: (AlarmEventFlags) -> Boolean,
		message: () -> String
	) {
		try {
			val settings = Database.instance.alarmSettings.get(userId) ?: return
			if (!settings.enabled) return
			if (!settings.hasActiveChannel()) return
			deliver(settings, flag, message())
		} catch (t: Throwable) {
			log.warn("Alarm dispatch failed for $userId", t)
		}
	}

	/** Send [text] only on channels that are active and have [flag] enabled. */
	private fun deliver(
		settings: StoredAlarmSettings,
		flag: (AlarmEventFlags) -> Boolean,
		text: String
	) {
		val userId = settings.userId
		if (settings.slack.isActiveWebhook() && settings.slack.wants(flag)) {
			val error = SlackWebhookClient.send(settings.slack.webhookUrl!!, text)
			if (error != null) log.warn("Slack alarm failed for $userId: $error")
		}
		if (settings.teams.isActiveWebhook() && settings.teams.wants(flag)) {
			val error = TeamsWebhookClient.send(settings.teams.webhookUrl!!, text)
			if (error != null) log.warn("Teams alarm failed for $userId: $error")
		}
		if (settings.discord.isActiveWebhook() && settings.discord.wants(flag)) {
			val error = DiscordWebhookClient.send(settings.discord.webhookUrl!!, text)
			if (error != null) log.warn("Discord alarm failed for $userId: $error")
		}
		if (settings.email.isActiveEmail() && settings.email.wants(flag)) {
			val email = backend?.email ?: Backend.instance.email
			val error = AlarmEmail.send(email, settings.email.emailAddress!!, "nextPYP alarm", text)
			if (error != null) log.warn("Email alarm failed for $userId: $error")
		}
	}

	private fun projectName(userId: String, projectId: String): String =
		try {
			Project.get(userId, projectId)?.name ?: projectId
		} catch (_: Throwable) {
			projectId
		}

	private fun projectLink(userId: String, projectId: String): String {
		val base = Config.instance.web.alarmLinkBase()
		// Frontend routes are hash-based (/#/...), same as AuthService redirects.
		return "\n$base/#/project/$userId/$projectId"
	}

	private fun sessionLink(session: Session): String {
		val base = Config.instance.web.alarmLinkBase()
		val kind = when (session.type.id) {
			"single-particle" -> "singleParticle"
			else -> session.type.id
		}
		return "\n$base/#/session/$kind/${session.idOrThrow}"
	}
}
