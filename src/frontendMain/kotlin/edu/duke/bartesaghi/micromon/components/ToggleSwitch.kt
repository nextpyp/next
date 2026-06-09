package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.onClick
import io.kvision.core.onEvent
import io.kvision.html.Span
import io.kvision.html.span
import io.kvision.utils.obj
import org.w3c.dom.CustomEventInit


/** A sliding on/off toggle switch, styled like a modern UI toggle. */
class ToggleSwitch(
	value: Boolean,
	title: String = "",
	classes: Set<String> = emptySet(),
) : Span(classes = setOf("toggle-switch") + classes) {

	var onChange: (Boolean) -> Unit = {}

	var value: Boolean = value
		set(value) {
			field = value
			syncActiveClass()
		}

	var enabled: Boolean = true
		set(value) {
			field = value
			if (value) {
				removeCssClass("disabled")
			} else {
				addCssClass("disabled")
			}
			tabindex = if (value) 0 else null
		}

	init {
		this.title = title
		// the sliding knob
		span(classes = setOf("toggle-switch-knob"))
		tabindex = 0
		setAttribute("role", "switch")
		syncActiveClass()
		onClick {
			toggle()
		}
		onEvent {
			keydown = { event ->
				if (event.key == " " || event.key == "Enter") {
					event.preventDefault()
					toggle()
				}
			}
		}
	}

	private fun toggle() {
		if (!enabled) {
			return
		}
		value = !value
		onChange(value)
		dispatchEvent("change", obj<CustomEventInit> { detail = value })
	}

	private fun syncActiveClass() {
		if (value) {
			addCssClass("active")
		} else {
			removeCssClass("active")
		}
		setAttribute("aria-checked", value.toString())
	}
}
