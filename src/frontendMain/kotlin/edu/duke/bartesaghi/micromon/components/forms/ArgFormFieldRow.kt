package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.AppScope
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.core.onEvent
import io.kvision.form.fieldLabel
import io.kvision.html.*
import js.awaitHTMLElement
import js.getHTMLElement
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.MouseEvent


private val argParamValueTooltipSelectors = listOf(
	"input.form-control",
	"select.form-control",
	".bootstrap-select .dropdown-toggle",
	".filesystem-picker > .path",
)

private fun HTMLElement.setTitleIfTruncated(text: String) {
	title = if (scrollWidth > clientWidth) text else ""
}

private fun Element.findArgParamValueElement(): HTMLElement? {
	for (selector in argParamValueTooltipSelectors) {
		(if (matches(selector)) this else closest(selector))
			?.unsafeCast<HTMLElement>()
			?.let { return it }
	}
	return null
}

private fun Element.argParamValueTooltipText(): String? = when (this) {
	is HTMLInputElement -> value
	is HTMLSelectElement -> options.item(selectedIndex)?.textContent
	else -> textContent
}?.trim()?.takeIf { it.isNotEmpty() && it != "(none)" }


/** Parameter name label with a tooltip when the fixed-width label is truncated. */
fun Container.argParamLabel(forId: String, name: String) {
	fieldLabel(forId, name) {
		onEvent {
			mouseenter = {
				getHTMLElement()?.setTitleIfTruncated(name)
			}
		}
	}
}


/** Tooltips on parameter value fields when their text is truncated in the fixed-width control. */
fun Container.wireArgParamValueTooltips() {
	AppScope.launch {
		val root = awaitHTMLElement()
		root.addEventListener("mouseover", { event ->
			val target = (event as? MouseEvent)?.target as? Element ?: return@addEventListener
			val elem = target.findArgParamValueElement() ?: return@addEventListener
			val text = elem.argParamValueTooltipText() ?: run {
				elem.title = ""
				return@addEventListener
			}
			elem.setTitleIfTruncated(text)
		})
	}
}


/** A parameter row with R/D/S icon and name label, matching ArgsForm layout. */
class ArgFormFieldRow(
	name: String,
	control: Widget,
	private val required: Boolean = true,
	private val isSpecified: () -> Boolean,
	description: String? = null,
	wideControl: Boolean = false,
) : Div(classes = setOf("args-form-row") + if (wideControl) setOf("args-form-row-wide") else emptySet()) {

	val icon = ArgIcon(ArgIcon.State.Required)

	init {
		div(classes = setOf("param-label")) {
			div(classes = setOf("label-inner")) {
				add(this@ArgFormFieldRow.icon)
				argParamLabel(control.id ?: "(no label target)", name)
			}
		}
		div(classes = setOf("param-control")) {
			wireArgParamValueTooltips()
			add(control)
		}
		if (!description.isNullOrBlank()) {
			div(classes = setOf("param-description")) {
				span(description, classes = setOf("description"))
			}
		}
		refreshIcon()
	}

	fun refreshIcon() {
		refreshArgIcon(icon, isSpecified(), required)
	}
}

/** Keep the row icon in sync when any of [widgets] changes. */
fun wireArgFormFieldRowRefresh(row: ArgFormFieldRow, vararg widgets: Widget) {
	val refresh = { row.refreshIcon() }
	for (widget in widgets) {
		widget.onEvent {
			change = { refresh() }
			input = { refresh() }
		}
	}
	row.refreshIcon()
}
