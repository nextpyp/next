package edu.duke.bartesaghi.micromon.components.forms


/** On a tab strip item that belongs to a tab group other than the selected one. */
const val TAB_GROUP_HIDDEN_CLASS = "tab-group-hidden"

/** On the tab panel when the selected tab group has only one tab, which hides the strip. */
const val TAB_GROUP_SINGLE_CLASS = "tab-group-single"

/**
 * A named set of tabs in an [ArgsForm]. When an args form has tab groups, a group bar is
 * shown above the tab strip and the strip only shows the tabs of the selected group.
 *
 * Members are parameter groups (by pyp group id) and [ArgsForm.ExtraTab]s (by name).
 * Members missing from the form are skipped, and groups with no tabs are not shown.
 */
data class ArgsFormTabGroup(
	val name: String,
	val icon: String? = null,
	val groupIds: Set<String> = emptySet(),
	val extraTabNames: Set<String> = emptySet(),
	/** Push this group's button to the far right of the group bar, like the Resources tab. */
	val alignRight: Boolean = false,
) {

	fun contains(groupId: String?, extraTabName: String?): Boolean =
		(groupId != null && groupId in groupIds)
			|| (extraTabName != null && extraTabName in extraTabNames)

	companion object {

		/** Name of the group that collects tabs not assigned to any other group. */
		const val OTHER_NAME = "Other"

		/** Settings tab groups for single-particle and tomography sessions. */
		val sessions: List<ArgsFormTabGroup> = listOf(
			ArgsFormTabGroup(
				name = "Setup",
				icon = "fas fa-sliders-h",
				groupIds = setOf("data", "gain", "scope", "stream"),
				extraTabNames = setOf("Session", "Grouping", SessionGainCheck.TAB_NAME),
			),
			ArgsFormTabGroup(
				name = "Pre-processing",
				icon = "fas fa-film",
				groupIds = setOf("movie", "ctf", "tomo_ali", "tomo_rec"),
			),
			ArgsFormTabGroup(
				name = "Denoising & segmentation",
				icon = "fas fa-magic",
				groupIds = setOf("tomo_denoise", "tomo_mem"),
			),
			ArgsFormTabGroup(
				name = "Particle picking",
				icon = "fas fa-crosshairs",
				groupIds = setOf("tomo_vir", "tomo_spk", "detect_nn3d", "detect", "detect_nn2d"),
			),
			ArgsFormTabGroup(
				name = "2D classification",
				icon = "fas fa-th-large",
				groupIds = setOf("class2d"),
			),
			ArgsFormTabGroup(
				name = "Resources",
				icon = "fas fa-cogs",
				groupIds = setOf("slurm"),
				alignRight = true,
			),
		)
	}
}


/** Add or remove a CSS class, re-rendering only when the class actually changes. */
internal fun io.kvision.core.Widget.setCssClass(cssClass: String, on: Boolean) {
	if (hasCssClass(cssClass) == on) {
		return
	}
	if (on) {
		addCssClass(cssClass)
	} else {
		removeCssClass(cssClass)
	}
}
