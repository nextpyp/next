package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.ServerVal
import edu.duke.bartesaghi.micromon.services.Services
import io.kvision.core.onEvent


class ArgInputClusterTemplate(override val arg: Arg) : ArgInputControl, BodySelect(
	name = arg.fullId,
	options = emptyList()
) {

	companion object {

		val clusterTemplates = ServerVal {
			Services.forms.clusterTemplates()
		}
	}

	private val savedValue = ArrayList<String?>()
	private var isInit = false

	init {

		addCssClass("cluster-templates")

		// Options load asynchronously; apply any saved value once they arrive.
		AppScope.launch {
			val templates = try {
				clusterTemplates.get()
			} catch (t: Throwable) {
				console.error("Failed to load cluster templates", t)
				emptyList()
			}

			input.options = templates.map { template ->
				template.path to "${template.title} - ${template.description}"
			}

			isInit = true
			if (savedValue.isNotEmpty()) {

				val v = savedValue[0]
				savedValue.clear()

				if (templates.none { it.path == v }) {
					// if there's a bad template stuck in the args, reset it to default
					value = null
				} else {
					value = v
				}

				// and send a change event so the ArgsValues gets updated
				onChange?.invoke()
			}
		}
	}

	override var argValue: ArgValue?
		get() =
			value?.let { ArgValue.VStr(it) }
		set(v) {
			val str = (v as? ArgValue.VStr)?.value
			// if we haven't loaded the options yet, save the value for later
			if (!isInit) {
				savedValue.clear()
				savedValue.add(str)
			} else {
				value = str
			}
		}

	override fun isDefault(): Boolean =
		value == null

	override var sourceControl: ArgInputControl? = null
	override var destControl : ArgInputControl? = null

	override var onChange: (() -> Unit)? = null

	override var enabled: Boolean
		get() = !disabled
		set(value) { disabled = !value }

	init {
		onEvent {
			change = {
				onChange?.invoke()
			}
		}
	}
}
