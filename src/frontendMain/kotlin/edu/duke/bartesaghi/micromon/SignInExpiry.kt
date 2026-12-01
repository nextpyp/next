package edu.duke.bartesaghi.micromon

import io.kvision.require
import kotlinext.js.jsObject
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLElement
import org.w3c.fetch.RequestCache
import org.w3c.fetch.RequestCredentials
import org.w3c.fetch.RequestInit
import org.w3c.fetch.NO_STORE
import org.w3c.fetch.SAME_ORIGIN
import kotlin.js.Date


/**
 * Notices when the single sign-on session in front of the website has expired.
 *
 * Behind a sign-on proxy like Shibboleth, an expired session makes the proxy answer every request
 * with its sign-in page (HTML, status 200) instead of passing it to the server. KVision's RPC client
 * then reads the page as a reply and fails with "Invalid response ID", and websockets can't connect again.
 * The server never answers an RPC request with HTML, so such a reply means the sign-in has expired:
 * show one message that stays, with a Reload button, and drop the reply instead of reporting an error.
 *
 * The page never reloads by itself, so it can't loop through the sign-in page.
 */
object SignInExpiry {

	const val MESSAGE = "Your sign-in has expired. Reload the page to sign in again."

	/** a path the server answers with a 404, and a sign-on proxy with its sign-in page */
	private const val PROBE_URL = "/kv/signInCheck"
	private const val PROBE_INTERVAL_MS = 15_000.0

	var expired: Boolean = false
		private set

	private var banner: HTMLElement? = null
	private var probing = false
	private var lastProbeAt = 0.0

	/**
	 * True when the reply to a request for JSON is a sign-in page instead.
	 * Error pages of the proxy itself (502, 503 while the server restarts) are not sign-in pages.
	 */
	fun isSignInReply(status: Int, contentType: String?): Boolean {
		val type = contentType?.lowercase()
			?: return false
		if ("json" in type || "html" !in type) {
			return false
		}
		return status in 200 .. 399 || status == 401 || status == 403
	}

	/** True for the urls of the server's JSON-RPC and raw data routes */
	fun isRpcUrl(url: String): Boolean =
		url.startsWith("kv/") || url.contains("/kv/")

	/**
	 * Watches every jQuery request to the server, which includes all of KVision's RPC calls.
	 * A sign-in page as the reply shows the message, and the call is left unanswered,
	 * so no caller reports it as an error.
	 */
	fun install() {
		val jq: dynamic = require("jquery")
		jq.ajaxPrefilter({ options: dynamic, _: dynamic, _: dynamic ->
			wrapCallbacks(options)
		})
	}

	private fun wrapCallbacks(options: dynamic) {

		val url = options.url
		if (jsTypeOf(url) != "string" || !isRpcUrl(url as String)) {
			return
		}

		val success = options.success
		if (jsTypeOf(success) == "function") {
			options.success = { data: dynamic, status: dynamic, xhr: dynamic ->
				if (!caught(xhr)) {
					success(data, status, xhr)
				}
			}
		}

		val error = options.error
		if (jsTypeOf(error) == "function") {
			options.error = { xhr: dynamic, status: dynamic, errorText: dynamic ->
				if (!caught(xhr)) {
					error(xhr, status, errorText)
				}
			}
		}
	}

	private fun caught(xhr: dynamic): Boolean {
		// NOTE: no null checks on xhr: they would smart-cast it from dynamic to Any
		if (jsTypeOf(xhr) != "object" || jsTypeOf(xhr.status) != "number") {
			return false
		}
		val status: Int = xhr.status.unsafeCast<Number>().toInt()
		val contentType: String? = xhr.getResponseHeader("Content-Type").unsafeCast<String?>()
		return caught(status, contentType)
	}

	/**
	 * For requests made without jQuery: true, after showing the message, when the reply is a sign-in page.
	 * The caller should then drop the reply.
	 */
	fun caught(status: Int, contentType: String?): Boolean {
		if (!isSignInReply(status, contentType)) {
			return false
		}
		expire()
		return true
	}

	/**
	 * Asks the server whether the sign-in is still good, eg after a websocket connection was lost.
	 * At most one question every [PROBE_INTERVAL_MS], and a failed request (no network, server down) says nothing.
	 */
	fun check() {

		val now = Date.now()
		if (expired || probing || now - lastProbeAt < PROBE_INTERVAL_MS) {
			return
		}
		probing = true
		lastProbeAt = now

		try {
			window.fetch(PROBE_URL, jsObject<RequestInit> {
				cache = RequestCache.NO_STORE
				credentials = RequestCredentials.SAME_ORIGIN
			}).then({ response ->
				probing = false
				caught(response.status.toInt(), response.headers.get("Content-Type"))
				Unit
			}, {
				probing = false
			})
		} catch (t: Throwable) {
			probing = false
		}
	}

	private fun expire() {

		if (expired) {
			return
		}
		expired = true
		console.warn("The sign-in has expired: a request to the server got the sign-in page instead of its reply")

		showBanner()
	}

	private fun showBanner() {

		if (banner != null) {
			return
		}

		val elem = document.createElement("div") as HTMLElement
		elem.className = "sign-in-expired"
		elem.setAttribute("role", "alert")

		val text = document.createElement("span") as HTMLElement
		text.textContent = MESSAGE
		elem.appendChild(text)

		val button = document.createElement("button") as HTMLButtonElement
		button.type = "button"
		button.className = "btn btn-primary btn-sm"
		button.textContent = "Reload"
		button.onclick = {
			window.location.reload()
		}
		elem.appendChild(button)

		document.body?.appendChild(elem)
		banner = elem
	}
}
