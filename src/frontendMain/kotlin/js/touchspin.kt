package js

import io.kvision.core.Component
import org.w3c.dom.HTMLElement


/**
 * Bootstrap TouchSpin wraps numeric inputs with absolutely positioned ▲/▼ buttons.
 * KVision's widget teardown does not call TouchSpin's destroy handler, so removing
 * a container (eg, when the logs panel replaces the parameters overlay) can leave
 * those buttons behind in the DOM.
 */
fun destroyTouchSpinsIn(root: HTMLElement) {
	val rootJq = jq(root)

	val inputs = rootJq.find(".bootstrap-touchspin input")
	for (i in 0 until inputs.length as Int) {
		jq(inputs[i]).trigger("touchspin.destroy")
	}

	// Wrappers whose inputs were already removed by KVision/Snabbdom.
	val injected = rootJq.find(".bootstrap-touchspin-injected")
	for (i in 0 until injected.length as Int) {
		val wrapper = jq(injected[i])
		if (wrapper.find("input").length as Int == 0) {
			wrapper.remove()
		}
	}

	// Vertical button stacks detached from their spinner container.
	val orphanedButtons = rootJq.find(".input-group-btn-vertical")
	for (i in 0 until orphanedButtons.length as Int) {
		val buttons = jq(orphanedButtons[i])
		if (buttons.closest(".bootstrap-touchspin").length as Int == 0) {
			buttons.remove()
		}
	}
}

fun Component.destroyTouchSpins() {
	getHTMLElement()?.let { destroyTouchSpinsIn(it) }
}

@Suppress("UnsafeCastFromDynamic")
private fun jq(selector: Any): dynamic =
	js("$")(selector)
