package edu.duke.bartesaghi.micromon.components

import kotlinx.browser.document
import org.w3c.dom.HTMLElement


/**
 * Non-blocking progress feedback while deleting block files and data.
 *
 * Renders a fixed card inside the app root (#mmapp) so it stays above the
 * full-screen fixed viewport. Critical layout styles are set inline so the
 * card remains visible even if micromon.css is stale or still loading.
 */
class WipeFilesProgressDialog(
	private val totalBlocks: Int
) {

	private val panel = el("div", "wipe-progress-toast")
	private val statusElem = el("div", "wipe-progress-status")
	private val fillElem = el("div", "wipe-progress-fill")
	private val countElem = el("div", "wipe-progress-count")

	init {
		panel.setAttribute("role", "status")
		panel.setAttribute("aria-live", "polite")
		applyPanelChrome(panel)

		val title = el("div", "wipe-progress-title")
		title.textContent = "Deleting files and data"
		title.style.apply {
			fontSize = "0.9rem"
			fontWeight = "600"
			color = "#24303f"
			lineHeight = "1.25"
		}
		panel.appendChild(title)

		statusElem.style.apply {
			color = "#405067"
			fontSize = "0.85rem"
			lineHeight = "1.35"
		}
		panel.appendChild(statusElem)

		val track = el("div", "wipe-progress-track")
		track.style.apply {
			height = "8px"
			borderRadius = "999px"
			background = "#e8edf5"
			asDynamic().overflow = "hidden"
		}
		fillElem.style.apply {
			height = "100%"
			width = if (totalBlocks <= 1) "35%" else "0%"
			borderRadius = "inherit"
			background = "var(--primary, #2563d4)"
		}
		if (totalBlocks <= 1) {
			fillElem.classList.add("indeterminate")
		}
		track.appendChild(fillElem)
		panel.appendChild(track)

		countElem.style.apply {
			fontSize = "0.8rem"
			fontWeight = "600"
			color = "#8a94a6"
		}
		if (totalBlocks <= 1) {
			countElem.hidden = true
		}
		panel.appendChild(countElem)

		showCurrent(0, null)

		// Mount inside the fixed app root so the card shares that stacking context
		// and is not stranded under #mmapp when appended to <body>.
		val host = document.getElementById("mmapp") ?: document.body
		host?.appendChild(panel)
	}

	/** Call before starting wipe of the block at [index] (0-based). */
	fun showCurrent(index: Int, blockName: String?) {
		val name = blockName ?: "block"
		if (totalBlocks <= 1) {
			statusElem.textContent =
				"Deleting files and data for $name. This can take a while on large blocks."
			return
		}
		val done = index.coerceIn(0, totalBlocks)
		statusElem.textContent = "Deleting files and data for $name…"
		countElem.textContent = "$done of $totalBlocks complete"
		val inFlight = ((done.toDouble() + 0.35) / totalBlocks.toDouble() * 100.0).coerceAtMost(99.0)
		fillElem.style.width = "${inFlight}%"
	}

	/** Call after each block wipe finishes. [completed] is how many finished successfully. */
	fun showCompleted(completed: Int) {
		if (totalBlocks <= 1) {
			return
		}
		val done = completed.coerceIn(0, totalBlocks)
		countElem.textContent = "$done of $totalBlocks complete"
		fillElem.style.width = "${done.toDouble() / totalBlocks.toDouble() * 100.0}%"
	}

	fun close() {
		panel.parentNode?.removeChild(panel)
	}

	private fun applyPanelChrome(target: HTMLElement) {
		target.style.apply {
			position = "fixed"
			left = "16px"
			bottom = "16px"
			zIndex = "20000"
			display = "flex"
			flexDirection = "column"
			asDynamic().gap = "8px"
			width = "min(360px, calc(100vw - 32px))"
			padding = "14px 16px"
			boxSizing = "border-box"
			background = "#ffffff"
			border = "1px solid #dfe3ec"
			borderRadius = "10px"
			boxShadow = "0 8px 24px rgba(36, 48, 63, 0.16)"
			asDynamic().pointerEvents = "none"
		}
	}

	private fun el(tag: String, className: String): HTMLElement =
		document.createElement(tag).unsafeCast<HTMLElement>().also {
			it.className = className
		}
}
