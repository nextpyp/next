package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.onClick
import io.kvision.html.Span
import io.kvision.utils.obj
import org.w3c.dom.CustomEventInit


/** Clickable on/off pill used for filters and form option toggles. */
class TogglePill(
	value: Boolean,
	label: String,
	title: String,
	classes: Set<String> = setOf("toggle-pill"),
) : Span(classes = classes) {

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
		}

	init {
		content = label
		this.title = title
		syncActiveClass()
		onClick {
			if (!enabled) {
				return@onClick
			}
			this.value = !this.value
			onChange(this.value)
			dispatchChange()
		}
	}

	private fun syncActiveClass() {
		if (value) {
			addCssClass("active")
		} else {
			removeCssClass("active")
		}
	}

	private fun dispatchChange() {
		dispatchEvent("change", obj<CustomEventInit> { detail = value })
	}
}
