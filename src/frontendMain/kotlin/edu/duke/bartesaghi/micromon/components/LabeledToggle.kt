package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.iconStyled
import edu.duke.bartesaghi.micromon.onClick
import io.kvision.core.Container
import io.kvision.core.Display
import io.kvision.core.Widget
import io.kvision.core.onEvent
import io.kvision.form.*
import io.kvision.html.Div
import io.kvision.html.span
import io.kvision.utils.obj
import org.w3c.dom.CustomEventInit


/** A labeled on/off toggle switch, drop-in replacement for [io.kvision.form.check.CheckBox]. */
open class LabeledToggle(
	value: Boolean = false,
	label: String = "",
	title: String = "",
	classes: Set<String> = setOf("labeled-toggle"),
	private val starLabel: Boolean = false,
) : Div(classes = classes), BoolFormControl {

	companion object {
		private var counter = 0
	}

	private val idc = "labeled_toggle_${counter++}"

	val switch = ToggleSwitch(value, title).apply {
		id = this@LabeledToggle.idc
	}

	private val labelElem = span(label, classes = setOf("labeled-toggle-label"))

	private val observers = ArrayList<(Boolean) -> Unit>()

	override var value: Boolean
		get() = switch.value
		set(v) {
			switch.value = v
			syncStarLabel()
			notifyObservers()
		}

	var label: String
		get() = labelElem.content?.toString() ?: ""
		set(v) {
			labelElem.content = v
			labelElem.visible = v.isNotEmpty()
			flabel.content = v
		}

	override var name: String? = null

	override val flabel: FieldLabel = FieldLabel(idc, label, true)

	override val invalidFeedback: InvalidFeedback = InvalidFeedback().apply { visible = false }

	private inner class Input : Div(classes = setOf("labeled-toggle-control")), FormInput {

		override var disabled: Boolean
			get() = !this@LabeledToggle.switch.enabled
			set(v) {
				this@LabeledToggle.switch.enabled = !v
				this@LabeledToggle.syncDisabledClass()
			}

		override var name: String?
			get() = this@LabeledToggle.name
			set(v) {
				this@LabeledToggle.name = v
			}

		override var size: InputSize? = null
		override var validationStatus: ValidationStatus? = null
		override fun blur() {}
		override fun focus() {
			this@LabeledToggle.switch.focus()
		}
	}

	override val input: FormInput = Input().also { it.add(switch) }

	override var disabled: Boolean
		get() = input.disabled
		set(v) {
			input.disabled = v
		}

	var enabled: Boolean
		get() = !disabled
		set(v) {
			disabled = !v
		}

	var onChange: (Boolean) -> Unit = {}
		set(handler) {
			field = handler
			wireSwitchOnChange()
		}

	init {
		// Keep switch + label in one non-collapsing horizontal unit for layout siblings.
		display = Display.INLINEFLEX
		if (starLabel) {
			this.title = title
			labelElem.visible = true
			syncStarLabel()
			add(labelElem)
			onClick {
				if (this@LabeledToggle.switch.enabled) {
					this@LabeledToggle.value = !this@LabeledToggle.value
					this@LabeledToggle.switch.onChange(this@LabeledToggle.value)
				}
			}
		} else {
			labelElem.visible = label.isNotEmpty()
			add(input)
			add(labelElem)
			labelElem.onClick {
				if (this@LabeledToggle.switch.enabled) {
					this@LabeledToggle.value = !this@LabeledToggle.value
					this@LabeledToggle.switch.onChange(this@LabeledToggle.value)
				}
			}
		}

		wireSwitchOnChange()
		syncDisabledClass()
		forwardChangeEventsFrom(switch)
	}

	private fun wireSwitchOnChange() {
		switch.onChange = { newValue ->
			syncStarLabel()
			notifyObservers()
			dispatchChangeEvent()
			onChange(newValue)
		}
	}

	private fun syncStarLabel() {
		if (!starLabel) {
			return
		}
		labelElem.removeAll()
		labelElem.content = null
		labelElem.iconStyled(if (value) "fas fa-star" else "far fa-star")
		if (value) {
			labelElem.addCssClass("starred")
		} else {
			labelElem.removeCssClass("starred")
		}
	}

	private fun syncDisabledClass() {
		if (switch.enabled) {
			removeCssClass("disabled")
		} else {
			addCssClass("disabled")
		}
	}

	private fun notifyObservers() {
		for (observer in observers) {
			observer(value)
		}
	}

	private fun dispatchChangeEvent() {
		dispatchEvent("change", obj<CustomEventInit> { detail = value })
	}

	private fun forwardChangeEventsFrom(src: Widget) {
		src.onEvent {
			change = { event ->
				getSnOn()?.change?.invoke(event)
			}
		}
	}

	override fun blur() = input.blur()
	override fun focus() = input.focus()
	override fun getValue(): Boolean = value
	override fun getValueAsString(): String = value.toString()
	override fun setValue(v: Any?) {
		value = v as? Boolean ?: false
	}

	override fun subscribe(observer: (Boolean) -> Unit): () -> Unit {
		observers.add(observer)
		return { observers.remove(observer) }
	}
}


fun Container.labeledToggle(
	value: Boolean = false,
	label: String = "",
	title: String = "",
	classes: Set<String> = setOf("labeled-toggle"),
	block: LabeledToggle.() -> Unit = {},
): LabeledToggle {
	val toggle = LabeledToggle(value, label, title, classes)
	toggle.block()
	add(toggle)
	return toggle
}
