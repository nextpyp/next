package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.AlarmEmail
import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.DiscordWebhookClient
import edu.duke.bartesaghi.micromon.SlackWebhookClient
import edu.duke.bartesaghi.micromon.TeamsWebhookClient
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.StoredAlarmChannel
import edu.duke.bartesaghi.micromon.mongo.StoredAlarmSettings
import edu.duke.bartesaghi.micromon.sanitizeExceptions
import io.ktor.application.ApplicationCall
import io.kvision.remote.ServiceException


actual class AlarmsService : IAlarmsService {

	@Inject
	lateinit var call: ApplicationCall

	override suspend fun getMyAlarmSettings(): UserAlarmSettingsView = sanitizeExceptions {
		val user = call.authOrThrow()
		Database.instance.alarmSettings.getOrDefault(user.id).toView()
	}

	override suspend fun setMyAlarmSettings(settings: UserAlarmSettingsUpdate): UserAlarmSettingsView = sanitizeExceptions {
		val user = call.authOrThrow()
		val existing = Database.instance.alarmSettings.getOrDefault(user.id)

		val stored = StoredAlarmSettings(
			userId = user.id,
			enabled = settings.enabled,
			slack = resolveWebhookChannel(
				update = settings.slack,
				existing = existing.slack,
				validate = SlackWebhookClient::isValidWebhookUrl,
				invalidMessage = "Invalid Slack webhook URL. Use an Incoming Webhook URL from hooks.slack.com."
			),
			teams = resolveWebhookChannel(
				update = settings.teams,
				existing = existing.teams,
				validate = TeamsWebhookClient::isValidWebhookUrl,
				invalidMessage = "Invalid Teams webhook URL. Use a Microsoft Teams Incoming Webhook or Power Automate URL."
			),
			discord = resolveWebhookChannel(
				update = settings.discord,
				existing = existing.discord,
				validate = DiscordWebhookClient::isValidWebhookUrl,
				invalidMessage = "Invalid Discord webhook URL. Use https://discord.com/api/webhooks/..."
			),
			email = resolveEmailChannel(settings.email, existing.email)
		)
		Database.instance.alarmSettings.put(stored)
		stored.toView()
	}

	override suspend fun testMyAlarmChannel(channel: AlarmChannelKind): AlarmTestResult = sanitizeExceptions {
		val user = call.authOrThrow()
		val stored = Database.instance.alarmSettings.getOrDefault(user.id)
		if (!stored.enabled) {
			return@sanitizeExceptions AlarmTestResult(false, "Alarms are disabled. Enable them and save first.")
		}

		val text = "nextPYP alarm test (${channel.name.lowercase()}): notifications are working for ${user.id}."
		when (channel) {
			AlarmChannelKind.Slack -> testWebhook(
				label = "Slack",
				channel = stored.slack,
				send = { url -> SlackWebhookClient.send(url, text) }
			)
			AlarmChannelKind.Teams -> testWebhook(
				label = "Teams",
				channel = stored.teams,
				send = { url -> TeamsWebhookClient.send(url, text) }
			)
			AlarmChannelKind.Discord -> testWebhook(
				label = "Discord",
				channel = stored.discord,
				send = { url -> DiscordWebhookClient.send(url, text) }
			)
			AlarmChannelKind.Email -> {
				if (!stored.email.enabled) {
					AlarmTestResult(false, "Email is not enabled. Enable it and save first.")
				} else if (stored.email.emailAddress.isNullOrBlank()) {
					AlarmTestResult(false, "No email address configured. Enter an address and save first.")
				} else {
					val err = AlarmEmail.send(
						Backend.instance.email,
						stored.email.emailAddress!!,
						"nextPYP alarm test",
						text
					)
					if (err == null) AlarmTestResult(true, "Email: ok")
					else AlarmTestResult(false, "Email: $err")
				}
			}
		}
	}

	private fun testWebhook(
		label: String,
		channel: StoredAlarmChannel,
		send: (String) -> String?
	): AlarmTestResult {
		if (!channel.enabled) {
			return AlarmTestResult(false, "$label is not enabled. Enable it and save first.")
		}
		val url = channel.webhookUrl
		if (url.isNullOrBlank()) {
			return AlarmTestResult(false, "No $label webhook configured. Paste a webhook URL and save first.")
		}
		val err = send(url)
		return if (err == null) AlarmTestResult(true, "$label: ok")
		else AlarmTestResult(false, "$label: $err")
	}

	private fun resolveWebhookChannel(
		update: AlarmChannelUpdate,
		existing: StoredAlarmChannel,
		validate: (String) -> Boolean,
		invalidMessage: String
	): StoredAlarmChannel {
		val webhookUrl = when (update.webhookUrl) {
			null -> existing.webhookUrl
			"" -> null
			else -> {
				val trimmed = update.webhookUrl.trim()
				if (!validate(trimmed)) throw ServiceException(invalidMessage)
				trimmed
			}
		}
		return StoredAlarmChannel(
			enabled = update.enabled,
			events = update.events,
			webhookUrl = webhookUrl
		)
	}

	private fun resolveEmailChannel(
		update: AlarmChannelUpdate,
		existing: StoredAlarmChannel
	): StoredAlarmChannel {
		val emailAddress = when (update.emailAddress) {
			null -> existing.emailAddress
			"" -> null
			else -> {
				val trimmed = update.emailAddress.trim()
				if (!AlarmEmail.isValidAddress(trimmed)) {
					throw ServiceException("Invalid email address.")
				}
				trimmed
			}
		}
		return StoredAlarmChannel(
			enabled = update.enabled,
			events = update.events,
			emailAddress = emailAddress
		)
	}
}


fun StoredAlarmSettings.toView(): UserAlarmSettingsView =
	UserAlarmSettingsView(
		enabled = enabled,
		slack = slack.toWebhookView(SlackWebhookClient::maskWebhookUrl),
		teams = teams.toWebhookView(TeamsWebhookClient::maskWebhookUrl),
		discord = discord.toWebhookView(DiscordWebhookClient::maskWebhookUrl),
		email = AlarmChannelView(
			enabled = email.enabled,
			events = email.events,
			emailAddress = email.emailAddress
		)
	)

private fun StoredAlarmChannel.toWebhookView(mask: (String) -> String): AlarmChannelView =
	AlarmChannelView(
		enabled = enabled,
		events = events,
		webhookConfigured = !webhookUrl.isNullOrBlank(),
		webhookMasked = webhookUrl?.let(mask)
	)
