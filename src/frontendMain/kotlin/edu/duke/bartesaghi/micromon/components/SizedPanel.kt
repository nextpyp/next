package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.services.ImageSize
import io.kvision.html.Button
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.utils.px
import js.plotly.Plot
import kotlinx.browser.window


/**
 * A panel with buttons to changes its width to one of the three ImageSizes
 */
open class SizedPanel(
	title: String,
	initialSize: ImageSize?,
	val defaultToLarge: Boolean = true,
	val includeLarge: Boolean = true,
	val includeSmall: Boolean = true,
	val includeXLarge: Boolean = false,
	classes: Set<String> = emptySet()
) : Div(classes = setOf("sized-panel") + classes) {

	var panelTitle: String = title
		set(value) {
			field = value
			titleElem.content = value
		}

	var onResize: (ImageSize) -> Unit = {}

	private val titleElem = Div(title, classes = setOf("title"))

	val rightDiv = Div(classes = setOf("right"))

	private val controlBtnClasses = setOf("btn-primary-chip", "panel-control-btn")

	val plusButton = Button("", icon = "fas fa-plus", classes = controlBtnClasses)
		.onClick {
			when (this@SizedPanel.size) {
				ImageSize.Small -> this@SizedPanel.size = ImageSize.Medium
				ImageSize.Medium -> if (includeLarge) {
					this@SizedPanel.size = ImageSize.Large
				} else {
					Unit
				}
				ImageSize.Large -> if (includeXLarge) {
					this@SizedPanel.size = ImageSize.XLarge
				} else {
					Unit
				}
				ImageSize.XLarge -> Unit
			}
		}

	val minusButton = Button("", icon = "fas fa-minus", classes = controlBtnClasses)
		.onClick {
			when (this@SizedPanel.size) {
				ImageSize.Small -> Unit
				ImageSize.Medium -> if (includeSmall) {
					this@SizedPanel.size = ImageSize.Small
				} else {
					Unit
				}
				ImageSize.Large -> this@SizedPanel.size = ImageSize.Medium
				ImageSize.XLarge -> this@SizedPanel.size = ImageSize.Large
			}
		}

	// pick a default size that fits in the browser window
	val defaultSize = when (window.innerWidth) {
		in 0 until 600 -> ImageSize.Small
		in 600 until 1200 -> ImageSize.Medium
		else -> when {
			includeXLarge && defaultToLarge -> ImageSize.XLarge
			includeLarge && defaultToLarge -> ImageSize.Large
			else -> ImageSize.Medium
		}
	}

	var size: ImageSize = initialSize ?: defaultSize
		set(newSize) {
			field = newSize

			updateSize()

			// redraw plots after the browser applies the new panel width
			window.requestAnimationFrame {
				fireResize()
			}
		}

	/** Width in pixels for plotly layouts inside this panel. */
	val plotWidth: Int
		// subtract the panel's horizontal content padding (16px each side)
		// so plotly's fixed-width SVG doesn't overflow past the panel edge
		get() = size.approxWidth - 2*PLOT_HORIZONTAL_PADDING

	private fun updateSize() {

		// update the panel size
		width = size.approxWidth.px

		// update the buttons
		plusButton.disabled =
			when {
				includeXLarge -> size == ImageSize.XLarge
				includeLarge -> size == ImageSize.Large
				else -> size == ImageSize.Medium
			}
		minusButton.disabled =
			if (includeSmall) {
				size == ImageSize.Small
			} else {
				size == ImageSize.Medium
			}
	}

	fun fireResize() {
		onResize(size)
	}

	/** Default plot height for standard refinement charts. */
	fun defaultPlotHeight(): Int =
		when (size) {
			ImageSize.Small -> 250
			ImageSize.Medium -> 300
			ImageSize.Large -> 350
			ImageSize.XLarge -> 400
		}

	companion object {
		/** Horizontal content padding (px) applied to each side of the panel body in CSS. */
		private const val PLOT_HORIZONTAL_PADDING = 16
	}

	init {

		// build the DOM
		div(classes = setOf("buttons")) {
			add(this@SizedPanel.titleElem)
			add(this@SizedPanel.rightDiv)
			this@SizedPanel.rightDiv.div(classes = setOf("resize-stepper")) {
				add(this@SizedPanel.minusButton)
				add(this@SizedPanel.plusButton)
			}
		}

		updateSize()
	}
}

/** Purge plotly plots before clearing their container. */
fun MutableList<Plot>.purgeAll() {
	forEach { it.purge() }
	clear()
}
