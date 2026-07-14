package edu.duke.bartesaghi.micromon.components

import io.kvision.core.onEvent
import io.kvision.html.Div
import org.w3c.dom.events.Event


/**
 * A checkbox that de-selects things, rather than selects them
 */
class ReverseCheck(
	state: State = State.Ignored
) : Div(classes = setOf("reverse-check", "far")) {

	enum class State(val icon: String, val label: String) {
		Ignored("fa-circle", "Included"),
		Rejected("fa-times-circle", "Excluded")
	}

	private var stateField: State = state

	var state: State
		get() = stateField
		set(value) {
			stateField = value
			update()

			// send the change event
			getSnOn()?.run {
				change?.invoke(Event("change"))
			}
		}

	init {
		update()

		// wire up events
		onEvent {
			click = {
				onClick()
			}
		}
	}

	/** Update visuals without firing change (e.g. sync from Gallery toggle). */
	fun setStateSilent(value: State) {
		if (stateField == value) return
		stateField = value
		update()
	}

	private fun update() {

		// remove the old styles
		State.values().forEach { removeCssClass(it.icon) }

		// add the new styles
		addCssClass(stateField.icon)
		title = stateField.label
	}

	private fun onClick() {

		// cycle through the options
		val i = (stateField.ordinal + 1) % State.values().size
		state = State.values()[i]
	}
}
