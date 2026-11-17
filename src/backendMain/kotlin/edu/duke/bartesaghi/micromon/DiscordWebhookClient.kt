package edu.duke.bartesaghi.micromon

import java.net.URI


object DiscordWebhookClient {

	fun isValidWebhookUrl(url: String): Boolean {
		val trimmed = url.trim()
		if (trimmed.isEmpty() || trimmed.contains("/...")) return false
		return try {
			val uri = URI(trimmed)
			uri.scheme.equals("https", ignoreCase = true) &&
				(uri.host.equals("discord.com", ignoreCase = true) ||
					uri.host.equals("discordapp.com", ignoreCase = true)) &&
				uri.path.startsWith("/api/webhooks/")
		} catch (_: Exception) {
			false
		}
	}

	fun maskWebhookUrl(url: String): String =
		WebhookHttp.maskUrl("discord.com", url)

	/** Returns null on success, or an error message on failure. */
	fun send(webhookUrl: String, text: String): String? {
		if (!isValidWebhookUrl(webhookUrl)) {
			return "Invalid Discord webhook URL (must be https://discord.com/api/webhooks/...)"
		}
		// Discord Incoming Webhooks use "content", not "text".
		val body = """{"content":${WebhookHttp.jsonString(text)}}"""
		return WebhookHttp.postJson(webhookUrl, body, "Discord webhook")
	}
}
