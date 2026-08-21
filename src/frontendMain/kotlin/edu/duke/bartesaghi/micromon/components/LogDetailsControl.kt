package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.onClick
import io.kvision.html.Button
import io.kvision.html.Span
import js.getHTMLElement


/**
 * The per-line detail toggles, collapsed behind one expandable control.
 *
 * Timestamps and debug info were two switches on a controls row that is already crowded, and they
 * answer the same question - how much of each line to show - so they belong together. Built as the
 * same layers-style check menu as the overlay pickers elsewhere in the app.
 *
 * Nothing on the button reports what is on, deliberately: unlike a filter, these options are legible
 * in the log itself, since a line either carries a timestamp or it does not.
 */
class LogDetailsControl(
	private val options: List<Option>,
) : Span(classes = setOf("log-details-control")) {

	/** One toggle in the menu. [value] is the control's copy of the caller's state. */
	class Option(
		val label: String,
		var value: Boolean,
		val onChange: (Boolean) -> Unit,
	)

	private val button = Button(
		"",
		icon = "fas fa-layer-group",
		classes = setOf("log-details-btn", "btn-primary-chip"),
	).apply {
		title = "Choose what to show on each line"
	}

	init {
		add(button)
		button.onClick { event ->
			// the menu dismisses itself on any click outside it, so this one must not reach the document
			event.stopPropagation()
			val anchor = button.getHTMLElement()
				?: return@onClick
			RowActionsMenu.toggleCheckMenu(anchor) { menuItems() }
		}
	}

	/**
	 * Rebuilt after every click rather than built once, which is what a check menu needs: it stays
	 * open across several toggles, so each item's tick has to be read fresh.
	 */
	private fun menuItems(): List<RowActionsMenu.Item> =
		options.map { option ->
			RowActionsMenu.Item(
				label = option.label,
				checked = option.value,
				onClick = {
					option.value = !option.value
					option.onChange(option.value)
				},
			)
		}
}
