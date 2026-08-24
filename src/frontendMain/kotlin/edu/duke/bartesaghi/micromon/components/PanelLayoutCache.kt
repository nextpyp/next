package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.pyp.ImageDims
import io.kvision.core.Widget
import io.kvision.html.Div
import js.getHTMLElement
import kotlinx.browser.window


/**
 * Remembers image-panel aspect ratios after the first decode in a session.
 *
 * Pre-processing Live tabs rebuild their panels on every micrograph / tilt-series
 * navigation. Sizes are stable within a dataset, so reusing the last measured
 * aspect avoids layout jump while the next image loads.
 */
object PanelLayoutCache {

	data class Aspect(val width: Int, val height: Int) {
		val css: String get() = "$width/$height"
	}

	const val TOMOGRAM_SLICES = "tomogram-slices"
	const val SIDE_VIEW = "side-view"
	const val ALIGNED_TILT = "aligned-tilt"
	const val RAW_TILT = "raw-tilt"
	const val CTF_2D_SPRITE = "ctf-2d-sprite"
	const val MICROGRAPH = "micrograph"
	const val TILT_SERIES_THUMB = "tilt-series-thumb"
	const val CTF_2D_PLOT = "ctf-2d-plot"

	val SQUARE = Aspect(1, 1)

	private val aspects = mutableMapOf<String, Aspect>()

	fun get(key: String): Aspect? =
		aspects[key]

	fun put(key: String, width: Int, height: Int): Aspect {
		val aspect = Aspect(width, height)
		if (width > 0 && height > 0) {
			aspects[key] = aspect
		}
		return get(key) ?: aspect
	}

	/**
	 * Cached aspect for [key], else [dims], else a square fallback for panels
	 * whose decoded tiles are typically square (tomogram slices, 2D CTF).
	 */
	fun resolve(key: String?, dims: ImageDims?): Aspect? {
		if (key != null) {
			get(key)?.let { return it }
		}
		dims.toAspect()?.let { return it }
		return when (key) {
			TOMOGRAM_SLICES, CTF_2D_SPRITE, CTF_2D_PLOT,
			ALIGNED_TILT, RAW_TILT -> SQUARE
			else -> null
		}
	}

	private val minHeights = mutableMapOf<String, Int>()

	fun getMinHeight(key: String): Int? =
		minHeights[key]

	fun putMinHeight(key: String, heightPx: Int) {
		if (heightPx > 0) {
			minHeights[key] = heightPx
		}
	}
}

fun ImageDims?.toAspect(): PanelLayoutCache.Aspect? {
	if (this == null) return null
	val w = width.v
	val h = height.v
	if (w <= 0 || h <= 0) return null
	return PanelLayoutCache.Aspect(w, h)
}

fun Widget.applyReservedAspect(aspect: PanelLayoutCache.Aspect?) {
	if (aspect == null) return
	setStyle("aspect-ratio", aspect.css)
	setStyle("width", "100%")
	// min-height from a previous (possibly square) reservation would keep the
	// box taller/shorter than this aspect and letterbox the montage tile.
	clearReservedSpriteMinHeight()
}

/**
 * Reserve a sprite viewport from cached tile aspect so PlayableSpritePanel /
 * SpritePanel don't collapse before the montage decodes.
 */
fun Widget.applyReservedSpriteBox(key: String?, dims: ImageDims?) {
	applyReservedAspect(PanelLayoutCache.resolve(key, dims) ?: PanelLayoutCache.SQUARE)
}

fun Widget.rememberSpriteBoxHeight(key: String?) {
	if (key == null) return
	val h = getHTMLElement()?.clientHeight ?: 0
	if (h > 0) {
		PanelLayoutCache.putMinHeight(key, h)
	}
}

fun Widget.clearReservedSpriteMinHeight() {
	setStyle("min-height", "")
	getHTMLElement()?.style?.minHeight = ""
}

/** Pin this host's current height so swapping children doesn't collapse the page. */
fun Widget.holdNavContentHeight() {
	val h = getHTMLElement()?.offsetHeight ?: 0
	if (h > 0) {
		setStyle("min-height", "${h}px")
	}
}

/** Drop the navigation-height pin after the replacement content has been laid out. */
fun Widget.releaseNavContentHeightSoon() {
	window.requestAnimationFrame {
		window.requestAnimationFrame {
			setStyle("min-height", "")
			getHTMLElement()?.style?.minHeight = ""
		}
	}
}

/**
 * Clear children while keeping the previous height until the new content (already
 * reserved to the same aspect) is in the DOM.
 */
fun Div.clearNavContent() {
	holdNavContentHeight()
	removeAll()
	releaseNavContentHeightSoon()
}

/** Keep a plot body from collapsing to a header/spinner before Plotly paints. */
fun Div.pinPlotMinHeight(heightPx: Int) {
	if (heightPx > 0) {
		setStyle("min-height", "${heightPx}px")
	}
}
