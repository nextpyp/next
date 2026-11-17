package edu.duke.bartesaghi.micromon

import java.net.URI


object TeamsWebhookClient {

	fun isValidWebhookUrl(url: String): Boolean {
		val trimmed = url.trim()
		if (trimmed.isEmpty() || trimmed.contains("/...")) return false
		return try {
			val uri = URI(trimmed)
			if (!uri.scheme.equals("https", ignoreCase = true)) return false
			val host = uri.host?.lowercase() ?: return false
			val path = uri.path ?: ""
			when {
				host.endsWith(".webhook.office.com") || host == "webhook.office.com" -> true
				host == "outlook.office.com" && path.contains("/webhook") -> true
				host.endsWith(".logic.azure.com") -> true
				host.endsWith(".azure.com") && host.contains("logic") -> true
				else -> false
			}
		} catch (_: Exception) {
			false
		}
	}

	fun maskWebhookUrl(url: String): String {
		val host = try {
			URI(url.trim()).host ?: "teams.webhook"
		} catch (_: Exception) {
			"teams.webhook"
		}
		return WebhookHttp.maskUrl(host, url)
	}

	/** Returns null on success, or an error message on failure. */
	fun send(webhookUrl: String, text: String): String? {
		if (!isValidWebhookUrl(webhookUrl)) {
			return "Invalid Teams webhook URL (use an Incoming Webhook from Microsoft Teams / Power Automate)."
		}
		val body = """{"text":${WebhookHttp.jsonString(text)}}"""
		return WebhookHttp.postJson(webhookUrl, body, "Teams webhook")
	}
}
