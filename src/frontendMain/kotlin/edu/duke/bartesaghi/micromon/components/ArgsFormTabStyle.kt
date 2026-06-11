package edu.duke.bartesaghi.micromon.components

import io.kvision.core.Widget
import io.kvision.panel.TabPanel
import js.getHTMLElement
import kotlinx.browser.window
import org.w3c.dom.HTMLElement


const val TAB_MISSING_REQUIRED_CLASS = "tab-missing-required"

data class ArgsFormTabValidation(
	val tabIndex: Int,
	val hasMissingRequired: Boolean,
)

/** Highlight parameter-group tabs that still have unspecified required arguments. */
fun TabPanel.scheduleArgsFormTabValidation(tabValidations: List<ArgsFormTabValidation>) {
	fun tryApply(attempt: Int = 0) {
		val applied = applyArgsFormTabValidation(tabValidations)
		if (!applied && attempt < 48) {
			window.requestAnimationFrame {
				tryApply(attempt + 1)
			}
		}
	}
	tryApply()
}

private fun TabPanel.applyArgsFormTabValidation(tabValidations: List<ArgsFormTabValidation>): Boolean {
	val root = getHTMLElement() ?: return false
	var applied = false

	for (validation in tabValidations) {
		val item = root.querySelector("ul.nav-tabs > li:nth-child(${validation.tabIndex + 1})") as? HTMLElement
			?: continue
		val link = item.querySelector("a.nav-link") as? HTMLElement

		if (validation.hasMissingRequired) {
			item.classList?.add(TAB_MISSING_REQUIRED_CLASS)
			link?.classList?.add(TAB_MISSING_REQUIRED_CLASS)
		} else {
			item.classList?.remove(TAB_MISSING_REQUIRED_CLASS)
			link?.classList?.remove(TAB_MISSING_REQUIRED_CLASS)
		}
		applied = true
	}

	return applied
}
