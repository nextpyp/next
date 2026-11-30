package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.pyp.Arg
import edu.duke.bartesaghi.micromon.pyp.ArgValue
import io.kvision.core.onEvent
import io.kvision.form.text.Text


class ArgInputFloat(override val arg: Arg) : ArgInputControl, Text(
	name = arg.fullId,
) {

	val default: Double? get() = when (arg.default) {
		is ArgValue.VRef -> (sourceControlOrThrow as ArgInputFloat).value?.toDoubleOrNull()
		is ArgValue.VFloat -> arg.default.value
		else -> null
	}

	override var argValue: ArgValue?
		get() =
			value?.let { ArgValue.VFloat(it.toDouble()) }
		set(v) {
			value = ((v as? ArgValue.VFloat)?.value ?: default)?.toString()
		}

	override fun isDefault(): Boolean =
		value?.toDoubleOrNull() == default

	override var sourceControl: ArgInputControl? = null
	override var destControl : ArgInputControl? = null

	override var onChange: (() -> Unit)? = null

	override var enabled: Boolean
		get() = !disabled
		set(value) { disabled = !value }

	init {
		onEvent {
			input = {
				// Keep the form model in sync while a complete number is being typed.
				// In particular, a negative number starts with the temporarily-invalid
				// value "-"; wait until it becomes parseable before notifying the form.
				if (isCompleteFloatInput(value)) {
					onChange?.invoke()
				}
			}
			change = {
				sanitize()
				onChange?.invoke()
			}
		}
	}

	private fun sanitize() {

		val str = value ?: return

		// just try to parse as a float, or delete the value
		val raw = str.toDoubleOrNull()
		if (raw == null) {
			value = null
			return
		}
		value = clampToArgBounds(raw).toString()
	}

	private fun clampToArgBounds(raw: Double): Double {
		var f = raw
		val min = arg.min
		val max = arg.max
		if (min != null) {
			f = maxOf(f, min)
		}
		if (max != null) {
			f = minOf(f, max)
		}
		val step = arg.step
		if (step != null && step > 0) {
			val origin = min ?: 0.0
			f = origin + kotlin.math.round((f - origin) / step) * step
			if (min != null) {
				f = maxOf(f, min)
			}
			if (max != null) {
				f = minOf(f, max)
			}
		}
		return f
	}
}


internal fun isCompleteFloatInput(value: String?): Boolean =
	value?.toDoubleOrNull() != null
