package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.pyp.Arg
import edu.duke.bartesaghi.micromon.pyp.ArgTarget
import io.kvision.core.Widget
import io.kvision.panel.TabPanel
import js.getHTMLElement
import kotlinx.browser.window
import org.w3c.dom.HTMLElement


const val RESOURCES_TAB_NAME = "Resources"
const val RESOURCES_TAB_ICON = "fas fa-cogs"
const val TAB_ALIGN_RIGHT_CLASS = "tab-align-right"

/** Divider before separated tabs in the session page status bar. */
const val TAB_BAR_SEPARATOR_CLASS = "tab-bar-separator"

private val RESOURCES_TAB_GROUP_IDS = setOf(
	"slurm",
	"resources",
	"micromon",
	"cluster",
)

fun isResourcesTab(
	name: String,
	groupId: String? = null,
	groupArgs: List<Arg>? = null,
): Boolean {
	if (name.equals(RESOURCES_TAB_NAME, ignoreCase = true)) {
		return true
	}
	if (groupId != null && groupId in RESOURCES_TAB_GROUP_IDS) {
		return true
	}
	if (!groupArgs.isNullOrEmpty() && groupArgs.all { it.target == ArgTarget.Micromon }) {
		return true
	}
	return false
}

/** Add a parameter-form tab, with icon for resource / cluster tabs. */
fun TabPanel.addArgsFormTab(
	name: String,
	content: Widget,
	groupId: String? = null,
	groupArgs: List<Arg>? = null,
) {
	if (isResourcesTab(name, groupId, groupArgs)) {
		addTab(name, content, RESOURCES_TAB_ICON)
	} else {
		addTab(name, content)
	}
}

/** Push Resources tabs to the far right of the parameter-form tab bar after KVision renders. */
fun Widget.scheduleResourcesTabSeparation(tabIndexes: List<Int> = emptyList()) {
	fun tryApply(attempt: Int = 0) {
		val applied = applyResourcesTabAlignment(tabIndexes)
		if (!applied && attempt < 48) {
			window.requestAnimationFrame {
				tryApply(attempt + 1)
			}
		}
	}
	tryApply()
}

private fun Widget.applyResourcesTabAlignment(tabIndexes: List<Int>): Boolean {
	if (applyResourcesTabAlignmentByLink()) {
		return true
	}
	if (tabIndexes.isNotEmpty() && applyResourcesTabAlignmentByIndex(tabIndexes)) {
		return true
	}
	return false
}

private fun Widget.applyResourcesTabAlignmentByIndex(tabIndexes: List<Int>): Boolean {
	val root = getHTMLElement() ?: return false
	var applied = false

	val marked = root.querySelectorAll("ul.nav-tabs > li[data-resources-tab]")
	if (marked.length > 0) {
		for (i in 0 until marked.length) {
			val item = marked.item(i) as? HTMLElement ?: continue
			if (alignResourcesTab(item)) {
				applied = true
			}
		}
		return applied
	}

	for (tabIndex in tabIndexes) {
		val item = root.querySelector("ul.nav-tabs > li:nth-child(${tabIndex + 1})") as? HTMLElement
			?: continue
		if (alignResourcesTab(item)) {
			applied = true
		}
	}
	return applied
}

private fun Widget.applyResourcesTabAlignmentByLink(): Boolean {
	val root = getHTMLElement() ?: return false
	var applied = false
	val links = root.querySelectorAll("ul.nav-tabs a.nav-link")
	for (i in 0 until links.length) {
		val link = links.item(i) as? HTMLElement ?: continue
		if (!isResourcesNavLink(link)) {
			continue
		}
		val item = link.parentElement as? HTMLElement ?: continue
		if (alignResourcesTab(item)) {
			applied = true
		}
	}
	return applied
}

private fun alignResourcesTab(item: HTMLElement): Boolean {
	removeSeparatorBefore(item)
	item.setAttribute("data-resources-tab", "true")
	item.classList.add(TAB_ALIGN_RIGHT_CLASS)
	return true
}

private fun removeSeparatorBefore(item: HTMLElement) {
	val prev = item.previousElementSibling as? HTMLElement ?: return
	if (prev.classList.contains(TAB_BAR_SEPARATOR_CLASS)) {
		prev.remove()
	}
}

private fun isResourcesNavLink(link: HTMLElement): Boolean =
	link.textContent.orEmpty().contains(RESOURCES_TAB_NAME, ignoreCase = true) ||
		link.querySelector(".fa-cogs") != null
