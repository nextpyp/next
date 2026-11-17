package edu.duke.bartesaghi.micromon

import java.net.URI


object SlackWebhookClient {

	fun isValidWebhookUrl(url: String): Boolean {
		val trimmed = url.trim()
		if (trimmed.isEmpty() || trimmed.contains("/...")) return false
		return try {
			val uri = URI(trimmed)
			uri.scheme.equals("https", ignoreCase = true) &&
				uri.host.equals("hooks.slack.com", ignoreCase = true) &&
				(uri.path.startsWith("/services/") || uri.path.startsWith("/triggers/"))
		} catch (_: Exception) {
			false
		}
	}

	fun maskWebhookUrl(url: String): String =
		WebhookHttp.maskUrl("hooks.slack.com", url)

	/** Returns null on success, or an error message on failure. */
	fun send(webhookUrl: String, text: String): String? {
		if (!isValidWebhookUrl(webhookUrl)) {
			return "Invalid Slack webhook URL (must be https://hooks.slack.com/services/...)"
		}
		val body = """{"text":${WebhookHttp.jsonString(text)}}"""
		return WebhookHttp.postJson(webhookUrl, body, "Slack webhook")
	}
}
