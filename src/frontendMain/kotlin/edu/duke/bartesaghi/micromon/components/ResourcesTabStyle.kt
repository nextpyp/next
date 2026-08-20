package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.pyp.Arg
import edu.duke.bartesaghi.micromon.pyp.ArgInput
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

/**
 * Named sections in the Resources tab.
 * Args whose names do not start with one of these prefixes go in [GENERAL].
 *
 * [argNamePrefix] is the prefix in the PYP/Micromon arg name (e.g. `"Launch, Threads"`).
 * [displayLabel] is the divider title shown in the UI (blocks vs sessions).
 */
enum class ResourcesArgSection(val argNamePrefix: String) {
	GENERAL(""),
	LAUNCH("Launch"),
	SPLIT("Split"),
	MERGE("Merge"),
	PRE_PROCESSING("Pre-processing"),
	CLASS_2D("2D classification");

	fun isVisible(mode: ResourcesSectionMode): Boolean =
		when (mode) {
			ResourcesSectionMode.RelionBlock,
			ResourcesSectionMode.WarpMBlock -> this != MERGE && this != PRE_PROCESSING && this != CLASS_2D
			else -> true
		}

	fun displayLabel(mode: ResourcesSectionMode): String =
		when (mode) {
			ResourcesSectionMode.RelionBlock -> when (this) {
				GENERAL -> "General"
				LAUNCH -> "Launch"
				SPLIT -> "Relion"
				PRE_PROCESSING -> "Pre-processing"
				CLASS_2D -> "2D classification"
				MERGE -> "Merge"
			}
			ResourcesSectionMode.WarpMBlock -> when (this) {
				GENERAL -> "General"
				LAUNCH -> "Launch"
				SPLIT -> "Warp/M"
				PRE_PROCESSING -> "Pre-processing"
				CLASS_2D -> "2D classification"
				MERGE -> "Merge"
			}
			ResourcesSectionMode.Block -> when (this) {
				GENERAL -> "General"
				LAUNCH -> "Launch"
				SPLIT -> "Split"
				MERGE -> "Merge"
				PRE_PROCESSING -> "Pre-processing"
				CLASS_2D -> "2D classification"
			}
			ResourcesSectionMode.Session -> when (this) {
				GENERAL -> "General"
				LAUNCH -> "File transfer"
				SPLIT -> "Processing"
				MERGE -> "Merge"
				PRE_PROCESSING -> "Data pre-processing"
				CLASS_2D -> "2D classification"
			}
		}

	companion object {
		private val namedByPrefix: Map<String, ResourcesArgSection> =
			values()
				.filter { it != GENERAL }
				.associateBy { it.argNamePrefix.lowercase() }

		fun fromArgName(name: String): ResourcesArgSection {
			val comma = name.indexOf(", ")
			if (comma <= 0) {
				return GENERAL
			}
			return namedByPrefix[name.substring(0, comma).lowercase()] ?: GENERAL
		}

		fun ordered(mode: ResourcesSectionMode): List<ResourcesArgSection> =
			when (mode) {
				ResourcesSectionMode.Block -> listOf(
					GENERAL,
					LAUNCH,
					SPLIT,
					MERGE,
					PRE_PROCESSING,
					CLASS_2D,
				)
				ResourcesSectionMode.RelionBlock,
				ResourcesSectionMode.WarpMBlock -> listOf(
					GENERAL,
					LAUNCH,
					SPLIT,
				)
				// Sessions: Processing (Split) last, after 2D classification.
				ResourcesSectionMode.Session -> listOf(
					GENERAL,
					LAUNCH,
					MERGE,
					PRE_PROCESSING,
					CLASS_2D,
					SPLIT,
				)
			}
	}
}

/** How Resources-tab section dividers are labeled and ordered. */
enum class ResourcesSectionMode {
	/** Project blocks: Launch → Split → Merge → Pre-processing → 2D classification. */
	Block,
	/** Relion blocks: Launch → Relion (no Merge, Pre-processing, or 2D classification). */
	RelionBlock,
	/** Warp/M blocks: Launch → Warp/M (no Merge, Pre-processing, or 2D classification). */
	WarpMBlock,
	/** Sessions: File transfer → Merge → Data pre-processing → 2D classification → Processing. */
	Session,
}

private val RELION_BLOCK_CONFIG_IDS = setOf(
	"spr_class_refine",
	"spr_class_select",
	"spr_initial_refine_relion",
	"spr_relion_refine",
	"spr_helix_inimodel2d",
	"tomo_initial_refine_relion",
	"tomo_relion_refine",
)

private val WARP_M_BLOCK_CONFIG_IDS = setOf(
	"tomo_warp_preprocess",
	"tomo_mcore_refine",
)

/** PYP config id passed as ArgsForm `blockId` for Relion or Warp/M processing blocks. */
fun resourcesSectionModeForBlockConfigId(blockConfigId: String?): ResourcesSectionMode =
	when (blockConfigId) {
		in RELION_BLOCK_CONFIG_IDS -> ResourcesSectionMode.RelionBlock
		in WARP_M_BLOCK_CONFIG_IDS -> ResourcesSectionMode.WarpMBlock
		else -> ResourcesSectionMode.Block
	}

/** Display label under a Resources section divider (drops the redundant "Launch, " prefix). */
fun Arg.resourcesDisplayName(section: ResourcesArgSection = ResourcesArgSection.fromArgName(name)): String {
	if (section == ResourcesArgSection.GENERAL || section.argNamePrefix.isEmpty()) {
		return name
	}
	val prefix = "${section.argNamePrefix}, "
	return if (name.startsWith(prefix, ignoreCase = true)) {
		name.substring(prefix.length)
	} else {
		name
	}
}

/** Stable Resources-tab order for [mode]; omits args in hidden sections. */
fun List<Arg>.sortedForResourcesTab(mode: ResourcesSectionMode = ResourcesSectionMode.Block): List<Arg> {
	val orderIndex = ResourcesArgSection.ordered(mode).withIndex()
		.associate { (index, section) -> section to index }
	val visible = withIndex()
		.filter {
			ResourcesArgSection.fromArgName(it.value.name).isVisible(mode)
		}
	val sectionsWithNonTemplateArgs = visible
		.map { it.value }
		.filter { it.input !is ArgInput.ClusterTemplate }
		.map { ResourcesArgSection.fromArgName(it.name) }
		.toSet()
	return visible
		.filter {
			val section = ResourcesArgSection.fromArgName(it.value.name)
			it.value.input !is ArgInput.ClusterTemplate
				|| section == ResourcesArgSection.GENERAL
				|| section in sectionsWithNonTemplateArgs
		}
		.sortedWith(
			compareBy<IndexedValue<Arg>> {
				orderIndex[ResourcesArgSection.fromArgName(it.value.name)]
					?: Int.MAX_VALUE
			}.thenBy {
				val section = ResourcesArgSection.fromArgName(it.value.name)
				if (it.value.input is ArgInput.ClusterTemplate && section != ResourcesArgSection.GENERAL) 1 else 0
			}.thenBy { it.index }
		)
		.map { it.value }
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
