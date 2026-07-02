package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.niceAndRound
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.toFixed
import io.kvision.core.style
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.utils.px
import js.ResizeObserver
import js.getHTMLElement
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.MouseEvent


class ScaleBar(val dims: ImageDims) : Div(classes = setOf("scale-bar", "right")) {

	val bar = div(classes = setOf("bar"))
	val label = div(classes = setOf("label"))

	private var resizeObserver: ResizeObserver? = null
	private var watchedParentWidth: Double? = null

	// which corner the bar currently sits in
	private var onRight = true

	// the parent element we've attached the cursor-dodge handler to (see ensureCursorWatch)
	private var cursorWatchElem: HTMLElement? = null
	// edge-trigger state: whether the cursor was over the bar on the previous mousemove
	private var cursorWasOverBar = false

	// convert 1/5 of the image size to a nice round number in Angstroms
	val initialLen: ValueA = 0.2
		.normalizedToUnbinnedX(dims)
		.toA(dims)
		.let { ValueA(it.v.niceAndRound().toDouble()) }

	// the currently showing length, in Angstroms
	var len: ValueA = initialLen
		set(value) {
			field = value
			update()
		}

	init {

		add(label)
		add(bar)

		update()
	}

	fun update() {
		label.content = "${len.v.toFixed(0)} A"
		relayout()
	}

	/**
	 * Sizes the bar line to the correct image fraction.
	 *
	 * The outer element width (and thus the dark backing) is intentionally left to CSS
	 * (`width: fit-content; max-width: calc(100% - 20px)`), which shrink-wraps the bar and label.
	 */
	fun relayout() {
		window.requestAnimationFrame {
			layoutOnce()
		}
	}

	private fun layoutOnce() {
		val parentElem = parent?.getHTMLElement()
			?: return
		ensureWatchingParent(parentElem)
		ensureCursorWatch(parentElem)

		val parentW = parentElem.clientWidth
		if (parentW <= 0) {
			return
		}

		val barFraction = len
			.toUnbinned(dims)
			.toNormalizedX(dims)
		val barPx = (parentW * barFraction).toInt().coerceAtLeast(1)

		bar.style {
			width = barPx.px
		}
	}

	private fun setSide(newOnRight: Boolean) {
		if (newOnRight == onRight) {
			return
		}
		onRight = newOnRight
		if (onRight) {
			removeCssClass("left")
			addCssClass("right")
		} else {
			removeCssClass("right")
			addCssClass("left")
		}
	}

	private fun ensureWatchingParent(parentElem: HTMLElement) {
		if (resizeObserver != null) {
			return
		}

		resizeObserver = ResizeObserver { entries ->
			val w = entries.firstOrNull()?.contentRect?.width
				?: return@ResizeObserver
			if (watchedParentWidth != w) {
				watchedParentWidth = w
				layoutOnce()
			}
		}.also { it.observe(parentElem) }
		watchedParentWidth = parentElem.clientWidth.toDouble()
	}

	/**
	 * Moves the bar to the opposite corner when the cursor reaches it, so it gets out of the way.
	 *
	 * We watch the parent's `mousemove` (a large, always-present target) and hit-test the cursor
	 * against the bar's own bounding box, rather than relying on the bar element receiving its own
	 * `mouseenter`. The bar is small/thin and lives under overlays that KVision/snabbdom recreate,
	 * so its own hover events were unreliable. The hit test is edge-triggered (only fires as the
	 * cursor first enters the box) so it doesn't oscillate while the cursor lingers over a wide bar.
	 */
	private fun ensureCursorWatch(parentElem: HTMLElement) {
		if (cursorWatchElem === parentElem) {
			return
		}
		cursorWatchElem = parentElem

		parentElem.addEventListener("mousemove", { event ->
			val e = event as MouseEvent
			val selfRect = getHTMLElement()?.getBoundingClientRect()
			if (selfRect == null) {
				cursorWasOverBar = false
				return@addEventListener
			}

			val margin = 6.0
			val overBar = e.clientX >= selfRect.left - margin
				&& e.clientX <= selfRect.right + margin
				&& e.clientY >= selfRect.top - margin
				&& e.clientY <= selfRect.bottom + margin

			if (overBar && !cursorWasOverBar) {
				setSide(!onRight)
			}
			cursorWasOverBar = overBar
		})
	}
}
