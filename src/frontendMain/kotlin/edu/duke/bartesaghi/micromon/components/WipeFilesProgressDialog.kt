package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.reportError
import edu.duke.bartesaghi.micromon.services.Services
import io.kvision.toast.Toast
import io.kvision.toast.ToastOptions
import io.kvision.toast.ToastPosition
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.delay
import org.w3c.dom.HTMLElement


/**
 * Non-blocking wipe progress shown inside a sticky toastr toast (bottom-left).
 *
 * Uses HTML toast content (`escapeHtml = false`) so the status text and progress
 * bar update in place while deletion runs.
 *
 * [projectLabel] / [blockLabel] are short ids like `P12` and `B3` (not full names).
 */
class WipeFilesProgressDialog(
	private val projectLabel: String,
	private val totalBlocks: Int
) {

	private val toastId = "wipe-progress-${nextId()}"
	private var bodyElem: HTMLElement? = null
	private var statusElem: HTMLElement? = null
	private var countElem: HTMLElement? = null
	private var toastElem: HTMLElement? = null
	private var titleElem: HTMLElement? = null
	private var closed = false

	init {
		val countHtml =
			if (totalBlocks <= 1) "" else """<div class="wipe-toast-count"></div>"""

		val html =
			"""
			<div id="$toastId" class="wipe-toast-body">
				<div class="wipe-toast-status"></div>
				<div class="wipe-toast-track"><div class="wipe-toast-fill indeterminate"></div></div>
				$countHtml
			</div>
			""".trimIndent()

		Toast.info(
			message = html,
			title = "Deleting files and data — $projectLabel",
			options = ToastOptions(
				positionClass = ToastPosition.BOTTOMLEFT,
				escapeHtml = false,
				timeOut = 0,
				extendedTimeOut = 0,
				closeButton = false,
				progressBar = false,
				onShown = {
					bindElements()
					if (!closed) {
						showCurrent(0, null)
					}
				},
			)
		)

		// onShown can race; bind as soon as the toast is in the DOM.
		window.setTimeout({
			if (!closed) {
				bindElements()
				showCurrent(0, null)
			}
		}, 0)
	}

	/** Call before starting wipe of the block at [index] (0-based). */
	fun showCurrent(index: Int, blockLabel: String?) {
		bindElements()
		val label = describe(blockLabel)
		titleElem?.textContent = "Deleting files and data — $label"
		statusElem?.textContent = "Clearing files and data for $label…"
		if (totalBlocks > 1) {
			val done = index.coerceIn(0, totalBlocks)
			countElem?.textContent = "$done of $totalBlocks complete"
		}
	}

	/** Call after each block wipe finishes. [completed] is how many finished successfully. */
	fun showCompleted(completed: Int) {
		if (totalBlocks <= 1) {
			return
		}
		bindElements()
		val done = completed.coerceIn(0, totalBlocks)
		countElem?.textContent = "$done of $totalBlocks complete"
	}

	/** Background NFS cleanup still running after the job folder was sidestepped. */
	fun showCleanup(blockLabel: String?) {
		bindElements()
		val label = describe(blockLabel)
		titleElem?.textContent = "Deleting files and data — $label"
		statusElem?.textContent =
			"Removing files for $label from disk… this can take a while."
	}

	private fun describe(blockLabel: String?): String {
		val block = blockLabel ?: "B??"
		return "$projectLabel · $block"
	}

	fun close() {
		closed = true
		bindElements()
		val toast = toastElem
		if (toast != null) {
			clearToast(toast)
		} else {
			(document.getElementById(toastId) as? HTMLElement)
				?.let { findToastRoot(it) }
				?.let { clearToast(it) }
		}
	}

	private fun bindElements() {
		if (bodyElem != null && statusElem != null) {
			return
		}
		val body = document.getElementById(toastId) as? HTMLElement ?: return
		bodyElem = body
		statusElem = body.querySelector(".wipe-toast-status") as? HTMLElement
		countElem = body.querySelector(".wipe-toast-count") as? HTMLElement
		toastElem = findToastRoot(body)
		titleElem = toastElem?.querySelector(".toast-title") as? HTMLElement
		// Keep sticky toasts from dismissing if the user clicks them.
		toastElem?.let { root ->
			root.onclick = { event ->
				event.stopPropagation()
				event.preventDefault()
			}
		}
	}

	private fun findToastRoot(from: HTMLElement): HTMLElement? {
		var node: HTMLElement? = from
		while (node != null) {
			if (node.classList.contains("toast")) {
				return node
			}
			node = node.parentElement as? HTMLElement
		}
		return null
	}

	private fun clearToast(toast: HTMLElement) {
		try {
			val toastr = js("require('toastr/build/toastr.min.js')")
			val jq = js("require('jquery')")
			toastr.clear(jq(toast))
		} catch (_: Throwable) {
			toast.parentNode?.removeChild(toast)
		}
	}

	companion object {
		private var idSeq = 0
		private fun nextId(): Int {
			idSeq += 1
			return idSeq
		}
	}
}


/**
 * Poll until the sideline `.wipe-*` folder is gone (or a few poll errors accumulate).
 * Keeps the wipe progress toast meaningful for large NFS deletes.
 */
suspend fun waitForWipeTrashGone(jobId: String, trashName: String) {
	var failures = 0
	while (true) {
		try {
			if (!Services.projects.wipeTrashExists(jobId, trashName)) {
				return
			}
			failures = 0
		} catch (t: Throwable) {
			failures += 1
			if (failures >= 5) {
				t.reportError()
				return
			}
		}
		delay(2_000)
	}
}
