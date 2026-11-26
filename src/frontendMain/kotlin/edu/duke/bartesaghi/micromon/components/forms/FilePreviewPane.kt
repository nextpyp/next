package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.services.FilePreview
import edu.duke.bartesaghi.micromon.services.FilePreviewInfo
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.html.image
import kotlinext.js.jsObject
import kotlinx.browser.window
import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import org.w3c.dom.url.URL
import org.w3c.fetch.RequestInit


/**
 * The picture of the clicked file, beside the file browser's listing.
 *
 * A preview of a large movie can take the server many seconds, and clicking
 * through a folder asks for a lot of them. So a request is only sent once the
 * click has settled, a newer click drops the request before it, and an answer
 * that arrives for a file no longer showing is ignored.
 */
class FilePreviewPane : Div(classes = setOf("file-browser-preview")) {

	companion object {

		/** how long a click has to stand before the server is asked */
		const val SETTLE_MS = 150

		/** the server stops a user's oldest preview to start a new one; wait this long before asking again */
		const val RETRY_MS = 500L

		const val NO_PREVIEW = "No preview available"

		private const val STALE = "file-browser-preview-stale"

		private fun url(path: String): String {
			val encode = js("encodeURIComponent")
			return "/kv/form/filePreview?path=" + (encode(path) as String)
		}
	}

	private val nameElem = Div(classes = setOf("file-browser-preview-name"))
	private val frame = Div(classes = setOf("file-browser-preview-frame"))
	private val caption = Div(classes = setOf("file-browser-preview-caption"))

	/** the file showing, or being loaded */
	var path: String? = null
		private set

	// identifies the current request: anything that comes back for an older one is dropped
	private var current = 0
	private var timer: Int? = null
	private var aborter: dynamic = null
	private var blobUrl: String? = null

	init {
		add(nameElem)
		add(frame)
		add(caption)
		visible = false
	}

	fun preview(path: String) {

		if (path == this.path) {
			return
		}
		cancel()
		this.path = path
		val request = ++current

		val name = path.substringAfterLast('/')
		nameElem.content = name
		nameElem.title = name
		if (blobUrl != null) {
			// Leave the last picture up, dimmed, until this one arrives: clicking
			// through a folder would otherwise collapse and regrow the pane each time.
			frame.addCssClass(STALE)
			caption.content = "Loading preview…"
		} else {
			frame.removeAll()
			frame.loading("Loading preview")
			caption.content = ""
		}
		caption.title = ""
		visible = true

		timer = window.setTimeout({
			timer = null
			AppScope.launch {
				fetch(request, path, retry = true)
			}
		}, SETTLE_MS)
	}

	fun dismiss() {
		cancel()
		path = null
		current += 1
		visible = false
		clearFrame()
	}

	private fun cancel() {
		timer?.let { window.clearTimeout(it) }
		timer = null
		aborter?.abort()
		aborter = null
	}

	private fun clearFrame() {
		frame.removeAll()
		frame.removeCssClass(STALE)
		blobUrl?.let { URL.revokeObjectURL(it) }
		blobUrl = null
	}

	private suspend fun fetch(request: Int, path: String, retry: Boolean) {

		val controller: dynamic = js("new AbortController()")
		aborter = controller

		try {
			val init = jsObject<RequestInit> {}
			init.asDynamic().signal = controller.signal
			val response = window.fetch(url(path), init).await()
			if (request != current) {
				return
			}

			when (response.status.toInt()) {

				200 -> {
					val info = response.headers.get(FilePreview.INFO_HEADER)
						?.let { json ->
							try {
								Json.decodeFromString(FilePreviewInfo.serializer(), json)
							} catch (t: Throwable) {
								null
							}
						}
					val blob = response.blob().await()
					if (request != current) {
						return
					}
					showImage(URL.createObjectURL(blob), info)
				}

				// pushed aside by this user's other previews: it's still wanted, so ask once more
				409 -> {
					if (retry) {
						delay(RETRY_MS)
						if (request == current) {
							fetch(request, path, retry = false)
						}
					} else {
						showMessage(NO_PREVIEW)
					}
				}

				// the server explains why this file has no preview
				422 -> {
					val reason = response.text().await()
					if (request == current) {
						showMessage(reason.takeIf { it.isNotBlank() } ?: NO_PREVIEW)
					}
				}

				else -> showMessage(NO_PREVIEW)
			}

		} catch (t: Throwable) {
			// a dropped request ends up here too, but by then it's no longer the current one
			if (request == current) {
				showMessage(NO_PREVIEW)
			}
		}
	}

	private fun showImage(url: String, info: FilePreviewInfo?) {
		clearFrame()
		blobUrl = url
		frame.image(url, alt = nameElem.content, classes = setOf("file-browser-preview-image"))
		val text = info?.caption() ?: ""
		caption.content = text
		caption.title = text
	}

	private fun showMessage(msg: String) {
		clearFrame()
		frame.div(msg, classes = setOf("file-browser-preview-message"))
		caption.content = ""
		caption.title = ""
	}
}
