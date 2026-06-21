package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.components.forms.enabled
import edu.duke.bartesaghi.micromon.onClick
import io.kvision.html.Button
import io.kvision.html.Span
import io.kvision.html.span
import kotlin.math.abs
import kotlinx.browser.document


object LogFontSize {

	const val defaultPx = 11

	val steps = listOf(9, 10, 11, 12, 13, 14, 16, 18, 20, 24)

	private var currentPx = normalize(Storage.logFontSizePx)
	private val listeners = mutableListOf<(Int) -> Unit>()

	init {
		applyGlobal(currentPx)
	}

	fun current(): Int = currentPx

	fun normalize(px: Int?): Int =
		steps.minByOrNull { abs(it - (px ?: defaultPx)) } ?: defaultPx

	fun stepUp(px: Int): Int =
		steps.firstOrNull { it > px } ?: px

	fun stepDown(px: Int): Int =
		steps.lastOrNull { it < px } ?: px

	fun set(px: Int) {
		val normalized = normalize(px)
		if (normalized == currentPx) {
			return
		}
		currentPx = normalized
		Storage.logFontSizePx = normalized
		applyGlobal(normalized)
		for (listener in listeners.toList()) {
			listener(normalized)
		}
	}

	/** Notify [listener] immediately with the current size; returns an unsubscribe function. */
	fun subscribe(listener: (Int) -> Unit): () -> Unit {
		listeners.add(listener)
		listener(currentPx)
		return { listeners.remove(listener) }
	}

	/** Apply the log font size globally so every log panel stays in sync, including hidden tabs. */
	fun applyGlobal(px: Int) {
		document.documentElement.asDynamic().style.setProperty("--log-body-font-size", "${px}px")
	}
}


/** Stepper to adjust monospace log text size; kept in sync across all open log panels. */
class LogFontSizeControl(initialPx: Int = LogFontSize.current()) :
	Span(classes = setOf("log-font-size-control")) {

	var value: Int = initialPx
		private set

	private val decreaseButton = Button(
		"",
		classes = setOf("log-font-size-btn", "btn-primary-chip"),
	).apply {
		title = "Decrease font size"
		span(classes = setOf("log-font-size-glyph", "log-font-size-glyph-sm")) {
			content = "A"
		}
	}
	private val increaseButton = Button(
		"",
		classes = setOf("log-font-size-btn", "btn-primary-chip"),
	).apply {
		title = "Increase font size"
		span(classes = setOf("log-font-size-glyph", "log-font-size-glyph-lg")) {
			content = "A"
		}
	}

	init {
		LogFontSize.subscribe { px ->
			setValue(px, notify = false)
		}

		add(decreaseButton)
		add(increaseButton)
		decreaseButton.onClick {
			LogFontSize.set(LogFontSize.stepDown(value))
		}
		increaseButton.onClick {
			LogFontSize.set(LogFontSize.stepUp(value))
		}
		setValue(initialPx, notify = false)
	}

	fun setValue(px: Int, notify: Boolean = true) {
		value = LogFontSize.normalize(px)
		decreaseButton.enabled = value > LogFontSize.steps.first()
		increaseButton.enabled = value < LogFontSize.steps.last()
		if (notify) {
			LogFontSize.set(value)
		}
	}
}
