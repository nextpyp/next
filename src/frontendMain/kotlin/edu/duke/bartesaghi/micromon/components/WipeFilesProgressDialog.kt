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

	/** Last status the caller asked for; re-applied when the toast DOM becomes ready. */
	private var display: Display = Display.Starting
	private var completedCount: Int = 0

	private sealed class Display {
		object Starting : Display()
		data class Current(val index: Int, val blockLabel: String) : Display()
		data class Cleanup(val blockLabel: String) : Display()
	}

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
			title = "Deleting files and data",
			options = ToastOptions(
				positionClass = ToastPosition.BOTTOMLEFT,
				escapeHtml = false,
				timeOut = 0,
				extendedTimeOut = 0,
				closeButton = false,
				progressBar = false,
				onShown = {
					if (!closed) {
						render()
					}
				},
			)
		)

		// onShown can race; bind/render as soon as the toast is in the DOM.
		window.setTimeout({
			if (!closed) {
				render()
			}
		}, 0)
	}

	/** Call before starting wipe of the block at [index] (0-based). */
	fun showCurrent(index: Int, blockLabel: String?) {
		display = Display.Current(index, blockLabel ?: "B??")
		render()
	}

	/** Call after each block wipe finishes. [completed] is how many finished successfully. */
	fun showCompleted(completed: Int) {
		if (totalBlocks <= 1) {
			return
		}
		completedCount = completed.coerceIn(0, totalBlocks)
		bindElements()
		countElem?.textContent = "$completedCount of $totalBlocks complete"
	}

	/** Background NFS cleanup still running after the job folder was sidestepped. */
	fun showCleanup(blockLabel: String?) {
		display = Display.Cleanup(blockLabel ?: "B??")
		render()
	}

	private fun render() {
		bindElements()
		when (val d = display) {
			is Display.Starting -> {
				titleElem?.textContent = "Deleting files and data"
				statusElem?.textContent = "Preparing to delete files and data…"
				if (totalBlocks > 1) {
					countElem?.textContent = "0 of $totalBlocks complete"
				}
			}
			is Display.Current -> {
				val label = describe(d.blockLabel)
				titleElem?.textContent = "Deleting files and data"
				statusElem?.textContent = "Clearing files and data for $label…"
				if (totalBlocks > 1) {
					// Prefer an explicit completed count when set; otherwise show the
					// in-progress index (blocks started, not yet finished).
					val done = if (completedCount > 0) completedCount else d.index.coerceIn(0, totalBlocks)
					countElem?.textContent = "$done of $totalBlocks complete"
				}
			}
			is Display.Cleanup -> {
				val label = describe(d.blockLabel)
				titleElem?.textContent = "Deleting files and data"
				statusElem?.textContent =
					"Removing files for $label from disk… this can take a while."
				if (totalBlocks > 1) {
					countElem?.textContent = "$completedCount of $totalBlocks complete"
				}
			}
		}
	}

	private fun describe(blockLabel: String): String =
		"$projectLabel · $blockLabel"

	fun close() {
		closed = true
		bindElements()
		val toast = toastElem
		if (toast != null) {
			clearStickyToast(toast)
		} else {
			(document.getElementById(toastId) as? HTMLElement)
				?.let { findStickyToastRoot(it) }
				?.let { clearStickyToast(it) }
		}
	}

	private fun bindElements() {
		if (bodyElem == null || statusElem == null) {
			val body = document.getElementById(toastId) as? HTMLElement ?: return
			bodyElem = body
			statusElem = body.querySelector(".wipe-toast-status") as? HTMLElement
			countElem = body.querySelector(".wipe-toast-count") as? HTMLElement
		}
		if (toastElem == null) {
			val body = bodyElem ?: return
			toastElem = findStickyToastRoot(body)
			// Keep sticky toasts from dismissing if the user clicks them.
			toastElem?.let { root ->
				root.onclick = { event ->
					event.stopPropagation()
					event.preventDefault()
				}
			}
		}
		if (titleElem == null) {
			titleElem = toastElem?.querySelector(".toast-title") as? HTMLElement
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
 * Non-blocking copy progress shown inside a sticky toastr toast (bottom-left).
 *
 * Matches [WipeFilesProgressDialog] visuals (indeterminate bar) for the
 * long-running "Copy files and data" path when adding a block.
 *
 * [projectLabel] / [blockLabel] are short ids like `P12` and `B3` (not full names).
 */
class CopyFilesProgressToast(
	projectLabel: String,
	blockLabel: String?,
) {

	private val toastId = "copy-progress-${nextId()}"
	private var toastElem: HTMLElement? = null
	private var closed = false

	init {
		val label = describe(projectLabel, blockLabel)
		val html =
			"""
			<div id="$toastId" class="wipe-toast-body">
				<div class="wipe-toast-status">Copying files and data for $label… this can take a while.</div>
				<div class="wipe-toast-track"><div class="wipe-toast-fill indeterminate"></div></div>
			</div>
			""".trimIndent()

		Toast.info(
			message = html,
			title = "Copying files and data — $label",
			options = ToastOptions(
				positionClass = ToastPosition.BOTTOMLEFT,
				escapeHtml = false,
				timeOut = 0,
				extendedTimeOut = 0,
				closeButton = false,
				progressBar = false,
				onShown = {
					if (!closed) {
						bindToast()
					}
				},
			)
		)

		window.setTimeout({
			if (!closed) {
				bindToast()
			}
		}, 0)
	}

	fun close() {
		closed = true
		bindToast()
		val toast = toastElem
		if (toast != null) {
			clearStickyToast(toast)
		} else {
			(document.getElementById(toastId) as? HTMLElement)
				?.let { findStickyToastRoot(it) }
				?.let { clearStickyToast(it) }
		}
	}

	private fun bindToast() {
		if (toastElem != null) {
			return
		}
		val body = document.getElementById(toastId) as? HTMLElement ?: return
		toastElem = findStickyToastRoot(body)
		toastElem?.let { root ->
			root.onclick = { event ->
				event.stopPropagation()
				event.preventDefault()
			}
		}
	}

	companion object {
		private var idSeq = 0
		private fun nextId(): Int {
			idSeq += 1
			return idSeq
		}

		private fun describe(projectLabel: String, blockLabel: String?): String {
			val block = blockLabel ?: "B??"
			return "$projectLabel · $block"
		}
	}
}


/**
 * Sticky toast while a session "Delete files and data" RPC runs.
 * Recursive NFS deletes can take a while; this matches [WipeFilesProgressDialog]
 * visuals (indeterminate bar) so the UI is not silent during the wait.
 *
 * [sessionLabel] is a short id like `S12`.
 */
class SessionWipeFilesProgressToast(
	sessionLabel: String,
) {

	private val toastId = "session-wipe-progress-${nextId()}"
	private var toastElem: HTMLElement? = null
	private var closed = false

	init {
		val html =
			"""
			<div id="$toastId" class="wipe-toast-body">
				<div class="wipe-toast-status">Clearing files and data for $sessionLabel… this can take a while.</div>
				<div class="wipe-toast-track"><div class="wipe-toast-fill indeterminate"></div></div>
			</div>
			""".trimIndent()

		Toast.info(
			message = html,
			title = "Deleting files and data — $sessionLabel",
			options = ToastOptions(
				positionClass = ToastPosition.BOTTOMLEFT,
				escapeHtml = false,
				timeOut = 0,
				extendedTimeOut = 0,
				closeButton = false,
				progressBar = false,
				onShown = {
					if (!closed) {
						bindToast()
					}
				},
			)
		)

		window.setTimeout({
			if (!closed) {
				bindToast()
			}
		}, 0)
	}

	fun close() {
		closed = true
		bindToast()
		val toast = toastElem
		if (toast != null) {
			clearStickyToast(toast)
		} else {
			(document.getElementById(toastId) as? HTMLElement)
				?.let { findStickyToastRoot(it) }
				?.let { clearStickyToast(it) }
		}
	}

	private fun bindToast() {
		if (toastElem != null) {
			return
		}
		val body = document.getElementById(toastId) as? HTMLElement ?: return
		toastElem = findStickyToastRoot(body)
		toastElem?.let { root ->
			root.onclick = { event ->
				event.stopPropagation()
				event.preventDefault()
			}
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
 * Sticky toast while a project delete RPC runs. File trees are sidelined and
 * cleaned up in the background, but metadata cleanup can still take a moment.
 *
 * [projectLabel] is a short id like `P12`.
 */
class ProjectDeleteProgressToast(
	projectLabel: String,
) {

	private val toastId = "project-delete-progress-${nextId()}"
	private var toastElem: HTMLElement? = null
	private var closed = false

	init {
		val html =
			"""
			<div id="$toastId" class="wipe-toast-body">
				<div class="wipe-toast-status">Removing $projectLabel… file cleanup continues in the background.</div>
				<div class="wipe-toast-track"><div class="wipe-toast-fill indeterminate"></div></div>
			</div>
			""".trimIndent()

		Toast.info(
			message = html,
			title = "Deleting project — $projectLabel",
			options = ToastOptions(
				positionClass = ToastPosition.BOTTOMLEFT,
				escapeHtml = false,
				timeOut = 0,
				extendedTimeOut = 0,
				closeButton = false,
				progressBar = false,
				onShown = {
					if (!closed) {
						bindToast()
					}
				},
			)
		)

		window.setTimeout({
			if (!closed) {
				bindToast()
			}
		}, 0)
	}

	fun close() {
		closed = true
		bindToast()
		val toast = toastElem
		if (toast != null) {
			clearStickyToast(toast)
		} else {
			(document.getElementById(toastId) as? HTMLElement)
				?.let { findStickyToastRoot(it) }
				?.let { clearStickyToast(it) }
		}
	}

	private fun bindToast() {
		if (toastElem != null) {
			return
		}
		val body = document.getElementById(toastId) as? HTMLElement ?: return
		toastElem = findStickyToastRoot(body)
		toastElem?.let { root ->
			root.onclick = { event ->
				event.stopPropagation()
				event.preventDefault()
			}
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


private fun findStickyToastRoot(from: HTMLElement): HTMLElement? {
	var node: HTMLElement? = from
	while (node != null) {
		if (node.classList.contains("toast")) {
			return node
		}
		node = node.parentElement as? HTMLElement
	}
	return null
}

private fun clearStickyToast(toast: HTMLElement) {
	try {
		val toastr = js("require('toastr/build/toastr.min.js')")
		val jq = js("require('jquery')")
		toastr.clear(jq(toast))
	} catch (_: Throwable) {
		toast.parentNode?.removeChild(toast)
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
