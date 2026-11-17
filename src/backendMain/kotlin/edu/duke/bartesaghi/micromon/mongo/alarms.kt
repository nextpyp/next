package edu.duke.bartesaghi.micromon.mongo

import com.mongodb.client.MongoDatabase
import com.mongodb.client.model.Filters
import com.mongodb.client.model.ReplaceOptions
import edu.duke.bartesaghi.micromon.services.AlarmEventFlags
import org.bson.Document


data class StoredAlarmChannel(
	val enabled: Boolean,
	val events: AlarmEventFlags,
	val webhookUrl: String? = null,
	val emailAddress: String? = null
) {
	fun isActiveWebhook(): Boolean =
		enabled && !webhookUrl.isNullOrBlank()

	fun isActiveEmail(): Boolean =
		enabled && !emailAddress.isNullOrBlank()

	fun wants(flag: (AlarmEventFlags) -> Boolean): Boolean =
		flag(events)
}


data class StoredAlarmSettings(
	val userId: String,
	val enabled: Boolean,
	val slack: StoredAlarmChannel,
	val teams: StoredAlarmChannel,
	val discord: StoredAlarmChannel,
	val email: StoredAlarmChannel
) {
	fun hasActiveChannel(): Boolean =
		slack.isActiveWebhook() ||
			teams.isActiveWebhook() ||
			discord.isActiveWebhook() ||
			email.isActiveEmail()

	fun wantsFilesystemLowSpace(): Boolean =
		(slack.isActiveWebhook() && slack.events.filesystemLowSpace) ||
			(teams.isActiveWebhook() && teams.events.filesystemLowSpace) ||
			(discord.isActiveWebhook() && discord.events.filesystemLowSpace) ||
			(email.isActiveEmail() && email.events.filesystemLowSpace)
}


class AlarmSettings(db: MongoDatabase) {

	private val collection = db.getCollection("alarmSettings")

	init {
		collection.createIndex(Document().apply {
			this["enabled"] = 1
		})
	}

	private fun filter(userId: String) =
		Filters.eq("_id", userId)

	fun get(userId: String): StoredAlarmSettings? =
		collection.find(filter(userId)).useCursor { cursor ->
			cursor.firstOrNull()?.let { fromDoc(it) }
		}

	fun getOrDefault(userId: String): StoredAlarmSettings =
		get(userId) ?: empty(userId)

	fun put(settings: StoredAlarmSettings) {
		collection.replaceOne(
			filter(settings.userId),
			toDoc(settings),
			ReplaceOptions().upsert(true)
		)
	}

	fun delete(userId: String) {
		collection.deleteOne(filter(userId))
	}

	/** Users who may receive filesystem low-space alarms on any active channel. */
	fun listFilesystemLowSpaceRecipients(): List<StoredAlarmSettings> =
		collection.find(Filters.eq("enabled", true)).useCursor { cursor ->
			cursor
				.map { fromDoc(it) }
				.filter { it.wantsFilesystemLowSpace() }
				.toList()
		}

	companion object {

		fun empty(userId: String) = StoredAlarmSettings(
			userId = userId,
			enabled = false,
			slack = StoredAlarmChannel(false, AlarmEventFlags()),
			teams = StoredAlarmChannel(false, AlarmEventFlags()),
			discord = StoredAlarmChannel(false, AlarmEventFlags()),
			email = StoredAlarmChannel(false, AlarmEventFlags())
		)

		fun fromDoc(doc: Document): StoredAlarmSettings {
			val legacyEvents = doc.getDocument("events")?.let { readEvents(it) }
			val slackWebhook = doc.getString("slackWebhookUrl")?.takeIf { it.isNotBlank() }
				?: doc.getString("webhookUrl")?.takeIf { it.isNotBlank() }
			val hasLegacyWebhook = doc.containsKey("webhookUrl") && !doc.containsKey("slackWebhookUrl")
			val slackEnabled = when {
				doc.containsKey("slackEnabled") -> doc.getBoolean("slackEnabled", false)
				else -> hasLegacyWebhook && slackWebhook != null
			}

			fun channel(
				enabledKey: String,
				eventsKey: String,
				webhook: String?,
				email: String? = null,
				defaultEnabled: Boolean = false
			): StoredAlarmChannel {
				val enabled = if (doc.containsKey(enabledKey)) {
					doc.getBoolean(enabledKey, false)
				} else {
					defaultEnabled
				}
				val events = doc.getDocument(eventsKey)?.let { readEvents(it) }
					?: legacyEvents
					?: AlarmEventFlags()
				return StoredAlarmChannel(
					enabled = enabled,
					events = events,
					webhookUrl = webhook,
					emailAddress = email
				)
			}

			return StoredAlarmSettings(
				userId = doc.getString("_id"),
				enabled = doc.getBoolean("enabled", false),
				slack = channel(
					enabledKey = "slackEnabled",
					eventsKey = "slackEvents",
					webhook = slackWebhook,
					defaultEnabled = slackEnabled
				),
				teams = channel(
					enabledKey = "teamsEnabled",
					eventsKey = "teamsEvents",
					webhook = doc.getString("teamsWebhookUrl")?.takeIf { it.isNotBlank() }
				),
				discord = channel(
					enabledKey = "discordEnabled",
					eventsKey = "discordEvents",
					webhook = doc.getString("discordWebhookUrl")?.takeIf { it.isNotBlank() }
				),
				email = channel(
					enabledKey = "emailEnabled",
					eventsKey = "emailEvents",
					webhook = null,
					email = doc.getString("emailAddress")?.takeIf { it.isNotBlank() }
				)
			)
		}

		fun toDoc(settings: StoredAlarmSettings): Document =
			Document().apply {
				this["_id"] = settings.userId
				this["enabled"] = settings.enabled
				writeChannel(this, "slack", settings.slack)
				writeChannel(this, "teams", settings.teams)
				writeChannel(this, "discord", settings.discord)
				writeChannel(this, "email", settings.email, isEmail = true)
			}

		private fun writeChannel(doc: Document, prefix: String, channel: StoredAlarmChannel, isEmail: Boolean = false) {
			doc["${prefix}Enabled"] = channel.enabled
			doc["${prefix}Events"] = eventsDoc(channel.events)
			if (isEmail) {
				doc["emailAddress"] = channel.emailAddress
			} else {
				doc["${prefix}WebhookUrl"] = channel.webhookUrl
			}
		}

		private fun eventsDoc(events: AlarmEventFlags): Document =
			Document().apply {
				this["projectRunSucceeded"] = events.projectRunSucceeded
				this["projectRunFailed"] = events.projectRunFailed
				this["projectJobFailed"] = events.projectJobFailed
				this["sessionDaemonFinished"] = events.sessionDaemonFinished
				this["sessionJobFailed"] = events.sessionJobFailed
				this["transferSucceeded"] = events.transferSucceeded
				this["transferFailed"] = events.transferFailed
				this["filesystemLowSpace"] = events.filesystemLowSpace
			}

		private fun readEvents(doc: Document): AlarmEventFlags =
			AlarmEventFlags(
				projectRunSucceeded = doc.getBoolean("projectRunSucceeded", false),
				projectRunFailed = doc.getBoolean("projectRunFailed", false),
				projectJobFailed = doc.getBoolean("projectJobFailed", false),
				sessionDaemonFinished = doc.getBoolean("sessionDaemonFinished", false),
				sessionJobFailed = doc.getBoolean("sessionJobFailed", false),
				transferSucceeded = doc.getBoolean("transferSucceeded", false),
				transferFailed = doc.getBoolean("transferFailed", false),
				filesystemLowSpace = doc.getBoolean("filesystemLowSpace", false)
			)
	}
}
