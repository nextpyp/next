package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.onClick
import edu.duke.bartesaghi.micromon.pyp.eerFramesSuggestions
import io.kvision.html.Div
import io.kvision.html.button
import io.kvision.html.div
import io.kvision.html.span


/**
 * Gain check note for EER movies: how many EER frames the previewed movie has, and values for
 * "EER frames to average" that divide that count evenly. Clicking a value applies it to the form.
 */
class EerFramesHint(
	private val movie: String?,
	private val frames: Int,
	current: Int?,
	private val enabled: Boolean,
	private val onApply: (Int) -> Unit,
) : Div(classes = setOf("eer-frames-hint")) {

	private var current: Int? = current

	init {
		renderHint()
	}

	/** Update the highlighted value after the form changed. */
	fun setCurrent(value: Int?) {
		if (value == current) {
			return
		}
		current = value
		renderHint()
	}

	private fun renderHint() {
		removeAll()
		// locals: inside the KVision builders, `this` is the child element, which hides our properties
		val movie = movie
		val frames = frames
		val onApply = onApply
		val enabled = enabled

		div(classes = setOf("eer-frames-hint-summary")) {
			val name = movie?.let { " ($it)" } ?: ""
			span("The previewed EER movie$name has $frames frames.")
		}

		val current = current
		if (current != null && current > 0) {
			val groups = frames / current
			val left = frames % current
			if (left == 0) {
				div("EER frames to average is $current: $groups averaged frames.", classes = setOf("eer-frames-hint-current"))
			} else {
				div(
					"EER frames to average is $current, which does not divide $frames evenly: " +
						"$groups full groups with $left frame(s) left over.",
					classes = setOf("eer-frames-hint-current", "eer-frames-hint-warning")
				)
			}
		}

		val suggestions = eerFramesSuggestions(frames)
		if (suggestions.isEmpty()) {
			return
		}
		div(classes = setOf("eer-frames-hint-suggestions")) {
			span("Factors of $frames:", classes = setOf("eer-frames-hint-label"))
			for ((value, resulting) in suggestions) {
				val classes = buildSet {
					add("eer-frames-hint-option")
					if (value == current) add("eer-frames-hint-selected")
				}
				button("$value → $resulting frames", classes = classes).apply {
					title = "Average $value EER frames at a time, giving $resulting frames"
					disabled = !enabled || value == current
					onClick { onApply(value) }
				}
			}
		}
	}
}
