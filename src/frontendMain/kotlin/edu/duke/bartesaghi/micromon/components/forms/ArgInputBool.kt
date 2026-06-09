package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.components.ToggleSwitch
import edu.duke.bartesaghi.micromon.pyp.Arg
import edu.duke.bartesaghi.micromon.pyp.ArgValue
import io.kvision.form.*
import io.kvision.html.Div


class ArgInputBool(override val arg: Arg) : ArgInputControl, Div() {

	companion object {
		private var counter = 0
	}

	private val idc = "arg_input_bool_${counter++}"
	override val flabel: FieldLabel = FieldLabel(idc, "")
	override val invalidFeedback: InvalidFeedback = InvalidFeedback().apply { visible = false }

	private val toggle = ToggleSwitch(
		value = false,
		title = arg.description,
		classes = setOf("arg-bool-toggle"),
	).apply {
		id = this@ArgInputBool.idc
	}

	private inner class Input : Div(), FormInput {

		private val control = this@ArgInputBool

		override var disabled: Boolean
			get() = !control.toggle.enabled
			set(value) { control.toggle.enabled = !value }
		override var name: String? = control.arg.fullId
		override var size: InputSize? = null
		override var validationStatus: ValidationStatus? = null
		override fun blur() {}
		override fun focus() { control.toggle.focus() }
	}

	override val input: FormInput = run {
		val i = Input()
		i.add(toggle)
		i
	}

	init {
		addInternal(input)
		toggle.onChange = {
			onChange?.invoke()
		}
	}

	override val labelTarget: String? get() = toggle.id

	val default get() = when (arg.default) {
		is ArgValue.VRef -> (sourceControlOrThrow as ArgInputBool).value
		is ArgValue.VBool -> arg.default.value
		else -> null
	}

	var value: Boolean
		get() = toggle.value
		set(v) { toggle.value = v }

	override var argValue: ArgValue?
		get() = ArgValue.VBool(value)
		set(v) {
			value = (v as? ArgValue.VBool)?.value ?: default ?: false
		}

	override fun isDefault(): Boolean =
		value == default

	override var sourceControl: ArgInputControl? = null
	override var destControl: ArgInputControl? = null

	override var onChange: (() -> Unit)? = null

	override var enabled: Boolean
		get() = !disabled
		set(value) { disabled = !value }

	override var disabled: Boolean
		get() = input.disabled
		set(value) { input.disabled = value }

	override var name: String? = arg.fullId

	override fun blur() = input.blur()
	override fun focus() = input.focus()
	override fun getValue(): Boolean = value
	override fun getValueAsString(): String = value.toString()
	override fun setValue(v: Any?) {
		value = v as? Boolean ?: default ?: false
	}
}
