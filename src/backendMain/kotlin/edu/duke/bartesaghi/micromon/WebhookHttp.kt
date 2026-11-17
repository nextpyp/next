package edu.duke.bartesaghi.micromon

import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration


internal object WebhookHttp {

	private val log = LoggerFactory.getLogger(javaClass)

	val client: HttpClient by lazy {
		HttpClient.newBuilder()
			.version(HttpClient.Version.HTTP_1_1)
			.followRedirects(HttpClient.Redirect.NORMAL)
			.connectTimeout(Duration.ofSeconds(10))
			.build()
	}

	fun jsonString(value: String): String =
		buildString(value.length + 8) {
			append('"')
			for (c in value) {
				when (c) {
					'\\' -> append("\\\\")
					'"' -> append("\\\"")
					'\n' -> append("\\n")
					'\r' -> append("\\r")
					'\t' -> append("\\t")
					else -> if (c.code < 0x20) {
						append("\\u%04x".format(c.code))
					} else {
						append(c)
					}
				}
			}
			append('"')
		}

	fun maskUrl(displayHost: String, url: String): String {
		val trimmed = url.trim()
		if (trimmed.length <= 8) return "****"
		return "https://$displayHost/...${trimmed.takeLast(4)}"
	}

	/** POST JSON body. Returns null on success, or an error message. */
	fun postJson(webhookUrl: String, jsonBody: String, label: String): String? =
		try {
			val request = HttpRequest.newBuilder(URI.create(webhookUrl.trim()))
				.timeout(Duration.ofSeconds(15))
				.header("Content-Type", "application/json; charset=utf-8")
				.POST(HttpRequest.BodyPublishers.ofString(jsonBody))
				.build()

			val response = client.send(request, HttpResponse.BodyHandlers.ofString())
			if (response.statusCode() in 200..299) {
				null
			} else {
				val detail = response.body().take(200)
				"$label returned HTTP ${response.statusCode()}: $detail"
			}
		} catch (t: Throwable) {
			log.warn("$label send failed", t)
			t.message ?: "$label send failed"
		}
}
