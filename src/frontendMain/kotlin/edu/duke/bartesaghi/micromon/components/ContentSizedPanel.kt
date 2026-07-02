package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.components.forms.enabled
import io.kvision.html.Button
import io.kvision.html.Div
import io.kvision.html.div
import kotlinx.browser.window


/**
 * Like an ArbitrarySizedPanel, but only the content changes sizes.
 * The size of the panel itelf is arbitrary.
 */
open class ContentSizedPanel(
	title: String,
	val sizes: List<Int>,
	initialIndex: Int?,
	classes: Set<String> = emptySet()
) : Div(classes = setOf("sized-panel") + classes) {

	init {
		// just in case, make sure the sizes are sorted
		if (sizes.sorted() != sizes) {
			throw Error("${this::class.simpleName} sizes must be in increasing order")
		}
	}

	var onResize: (index: Int) -> Unit = {}

	var index: Int = initialIndex ?: 0
		set(value) {
			field = value
			updateSize()
			window.requestAnimationFrame {
				fireResize()
			}
		}

	val rightDiv = Div(classes = setOf("right"))

	private val controlBtnClasses = setOf("btn-primary-chip", "panel-control-btn")

	val plusButton = Button("", icon = "fas fa-plus", classes = controlBtnClasses)
		.onClick {
			if (index < sizes.size - 1) {
				index += 1
			}
		}

	val minusButton = Button("", icon = "fas fa-minus", classes = controlBtnClasses)
		.onClick {
			if (index > 0) {
				index -= 1
			}
		}

	private fun updateSize() {

		// update the buttons
		plusButton.enabled =
			index < sizes.size - 1
		minusButton.enabled =
			index > 0
	}

	fun fireResize() {
		onResize(index)
	}

	init {

		// build the DOM
		div(classes = setOf("buttons")) {
			div(title, classes = setOf("title"))
			add(this@ContentSizedPanel.rightDiv)
			this@ContentSizedPanel.rightDiv.div(classes = setOf("resize-stepper")) {
				add(this@ContentSizedPanel.minusButton)
				add(this@ContentSizedPanel.plusButton)
			}
		}

		updateSize()
	}
}
