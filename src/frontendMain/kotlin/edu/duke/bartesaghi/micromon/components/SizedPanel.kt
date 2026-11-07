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

	/** When set, header chevrons move this panel among its rearrangeable siblings. */
	var onMove: ((delta: Int) -> Unit)? = null

	private val titleElem = Div(title, classes = setOf("title"))

	/** Header slot between the title and zoom/measure controls (e.g. download badges). */
	val headerExtras = Div(classes = setOf("header-extras"))

	val rightDiv = Div(classes = setOf("right"))

	/** Fixed-size home for the ruler; stays empty (and collapsed) on panels without a measure tool. */
	val measureSlot = Div(classes = setOf("measure-slot"))

	private val controlBtnClasses = setOf("btn-primary-chip", "panel-control-btn")

	private val moveLeftButton = Button("", icon = "fas fa-chevron-left", classes = controlBtnClasses)
		.onClick {
			onMove?.invoke(-1)
		}

	private val moveRightButton = Button("", icon = "fas fa-chevron-right", classes = controlBtnClasses)
		.onClick {
			onMove?.invoke(1)
		}

	private val moveStepper = Div(classes = setOf("move-stepper"))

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
		get() = panelWidthPx() - 2*PLOT_HORIZONTAL_PADDING

	/** Outer panel width; override to give a specific chart extra room. */
	protected open fun panelWidthPx(): Int =
		size.approxWidth

	protected fun updateSize() {

		// update the panel size
		width = panelWidthPx().px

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

	fun setMoveEnabled(canLeft: Boolean, canRight: Boolean) {
		moveStepper.visible = onMove != null && (canLeft || canRight)
		moveLeftButton.disabled = !canLeft
		moveRightButton.disabled = !canRight
	}

	fun addHeaderDownload(badge: FileDownloadBadge) {
		headerExtras.add(badge)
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

		moveLeftButton.title = "Move left"
		moveRightButton.title = "Move right"
		moveStepper.add(moveLeftButton)
		moveStepper.add(moveRightButton)
		moveStepper.visible = false

		// build the DOM
		div(classes = setOf("buttons")) {
			add(this@SizedPanel.titleElem)
			add(this@SizedPanel.headerExtras)
			add(this@SizedPanel.rightDiv)
			this@SizedPanel.rightDiv.add(this@SizedPanel.measureSlot)
			this@SizedPanel.rightDiv.add(this@SizedPanel.moveStepper)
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
