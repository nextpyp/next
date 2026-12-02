package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.Paths
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.batch
import edu.duke.bartesaghi.micromon.components.ToggleSwitch
import edu.duke.bartesaghi.micromon.components.ArgsFormTabValidation
import edu.duke.bartesaghi.micromon.components.TAB_ALIGN_RIGHT_CLASS
import edu.duke.bartesaghi.micromon.components.TAB_MISSING_REQUIRED_CLASS
import edu.duke.bartesaghi.micromon.components.ResourcesArgSection
import edu.duke.bartesaghi.micromon.components.ResourcesSectionMode
import edu.duke.bartesaghi.micromon.components.addArgsFormTab
import edu.duke.bartesaghi.micromon.components.isResourcesTab
import edu.duke.bartesaghi.micromon.components.resourcesDisplayName
import edu.duke.bartesaghi.micromon.components.scheduleArgsFormTabValidation
import edu.duke.bartesaghi.micromon.components.scheduleResourcesTabSeparation
import edu.duke.bartesaghi.micromon.components.sortedForResourcesTab
import io.kvision.panel.TabPanel
import edu.duke.bartesaghi.micromon.diagram.nodes.*
import edu.duke.bartesaghi.micromon.iconStyled
import edu.duke.bartesaghi.micromon.onClick
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.pyp.dedupeFlatTomlKeys
import edu.duke.bartesaghi.micromon.pyp.toArgValues
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.form.*
import io.kvision.form.text.TextInput
import io.kvision.html.*
import io.kvision.panel.tabPanel
import js.getHTMLElement
import kotlinx.browser.window
import org.w3c.dom.HTMLElement


private const val class2dOptimizerFullId = "relion_classify_optimize_optimizer"
private const val class2dNrSplitFullId = "relion_classify_optimize_nr_split"
private val class2dMergeResourceSources = setOf(class2dOptimizerFullId, class2dNrSplitFullId)

/**
 * Fields that say where a block's data is, with whether each holds a folder (else a file or pattern).
 * An empty file picker of the same form starts there (F8): the gain or mdoc picker next to the data
 * path, the star-file pickers under the Relion project path.
 */
private val pickerAnchorFullIds = listOf(
	"data_path" to false,
	"import_relion_path" to true
)

class ArgsForm(
	val args: Args,
	val outNodes: List<Node> = emptyList(),
	val enabled: Boolean = true,
	val blockId: String? = null,
	val extraTabs: List<ExtraTab> = emptyList(),
	/** Extra UI prepended/appended inside a parameter group tab (by [GroupTabExtra.groupId]). */
	val groupTabExtras: List<GroupTabExtra> = emptyList(),
	/** When not empty, tabs are organized into these groups, selected from a bar above the tab strip. */
	val tabGroups: List<ArgsFormTabGroup> = emptyList(),
	val excludeArgFullIds: Set<String> = emptySet(),
	/**
	 * Excluded args that are edited elsewhere in the same form (e.g. a session's Grouping tab
	 * owns `movie.no_frames`) but whose stored values still drive conditions of visible rows.
	 * Without this, a row conditioned on an excluded arg is always hidden.
	 * Tabs refresh after [updateExternalArgValues].
	 */
	val externalConditionArgFullIds: Set<String> = emptySet(),
	val resourcesSectionMode: ResourcesSectionMode = ResourcesSectionMode.Block,
	/** This block's directory. Continue from here browses `relion/` here, and is disabled when null. */
	val currentJobDir: String? = null,
) : StringFormControl, Div(classes = setOf("args-form")) {

	var onValuesChange: (() -> Unit)? = null

	/**
	 * Reasons outside the parameters that keep Run off, such as an import whose sources
	 * group into no tilt-series. Autosave ignores them; Run and Save and Run don't.
	 */
	var extraProblems: () -> List<String> = { emptyList() }

	fun areRequiredArgsSpecified(): Boolean =
		(input as Input).areRequiredArgsSpecified()

	fun missingRequiredArgNames(): List<String> =
		(input as Input).missingRequiredArgNames()

	fun areAtSchemaDefaults(): Boolean =
		(input as Input).areAtDefaults()

	companion object {
		private var counter = 0
	}

	private val idc = "args_form_${counter++}"
	override val flabel: FieldLabel = FieldLabel(idc, "", false)

	inner class Input : FormInput, Div(classes = setOf("args-form-body")) {

		val form: ArgsForm = this@ArgsForm

		override var disabled
			get() = false
			set(_) {}

		override var name: String? = null
		override var size: InputSize? = null
		override var validationStatus: ValidationStatus? = null

		private val values = ArgValues(form.args)
		var asToml: ArgValuesToml?
			get() = values.toToml()
			set(value) {

				val newValues = (value ?: "").dedupeFlatTomlKeys().toArgValues(form.args)

				values.clear()
				values.setAll(newValues)

				batch {
					for (arg in form.args.args) {
						val control = controls[arg]
							?: continue
						control.control.argValue = arg.type.valueOf(newValues[arg])
						control.updateIcon()
					}
				}

				refreshAllTabs()
				refreshParameterTabValidationStyles()
			}

		private val controls = Controls()
		private val advancedToggle = ToggleSwitch(
			value = Storage.showAdvancedArgs ?: false,
			title = "Show advanced parameter options",
			classes = setOf("args-form-option-toggle"),
		)

		private val specifiedToggle = ToggleSwitch(
			value = Storage.showOnlySpecifiedArgs ?: false,
			title = "Show only parameters with non-default values",
			classes = setOf("args-form-option-toggle"),
		)

		private val searchInput = TextInput(classes = setOf("args-form-search-input")).apply {
			placeholder = "Search parameters"
			title = "Show only parameters whose name or description contain these words. Words like ctf_min_res also match parameter ids."
			setAttribute("aria-label", "Search parameters")
			setAttribute("autocomplete", "off")
		}
		private val searchClearButton = Span(classes = setOf("args-form-search-clear")) {
			iconStyled("fas fa-times")
			title = "Clear search"
			setAttribute("role", "button")
		}
		private val searchNoHitsText = Span()
		private val searchNoHitsMessage = Div(classes = setOf("args-form-search-empty", "empty")) {
			iconStyled("fas fa-search", classes = setOf("icon"))
			add(this@Input.searchNoHitsText)
		}
		/** Inserts placed inside parameter tabs ([GroupTabExtra]); hidden while searching. */
		private val groupTabExtraElems = ArrayList<io.kvision.core.Widget>()

		private val tabs = HashMap<String?, ArgsInputs>()
		private var tabsPanel: TabPanel? = null
		private var tabCount = 0
		private var resourcesTabIndexes: List<Int> = emptyList()
		private val parameterTabInfos = ArrayList<ArgsFormParameterTabInfo>()

		/** Resolved tab groups (from [ArgsForm.tabGroups], plus "Other" when needed); empty when not grouping. */
		private var tabGroupList: List<ArgsFormTabGroup> = emptyList()
		/** Index into [tabGroupList] for each tab, by tab index. */
		private var tabGroupOfTab: List<Int> = emptyList()
		private val tabGroupButtons = HashMap<Int, Div>()
		private var activeTabGroup = 0

		fun activeTabIndex(): Int? =
			tabsPanel?.activeIndex?.takeIf { it >= 0 }

		fun showTabIndex(index: Int) {
			val panel = tabsPanel ?: return
			if (index < 0 || index >= tabCount) {
				return
			}
			tabGroupOfTab.getOrNull(index)?.let { activeTabGroup = it }
			panel.activeIndex = index
			scheduleTabGroups()
		}

		private fun usesTabGroups(): Boolean =
			tabGroupList.isNotEmpty()

		/** Words of the parameter search, lower case; empty when not searching. */
		private fun searchTerms(): List<ArgSearchTerm> =
			parseArgSearchTerms(searchInput.value)

		private fun isSearching(): Boolean =
			searchTerms().isNotEmpty()

		/**
		 * True when this tab is left out of the tab strip: a parameter tab whose every row is
		 * inactive due to conditions, or, while searching, any tab without a matching parameter
		 * (tabs that are not parameter groups have nothing to match).
		 */
		private fun isTabHidden(tabIndex: Int): Boolean {
			val info = parameterTabInfos.firstOrNull { it.tabIndex == tabIndex }
				?: return isSearching()
			val tab = tabs[info.groupId]
				?: return isSearching()
			if (!tab.hasConditionEligibleRows()) {
				return true
			}
			return isSearching() && !tab.hasVisibleRows()
		}

		private fun tabsInGroup(groupIndex: Int): List<Int> =
			tabGroupOfTab.indices.filter { tabGroupOfTab[it] == groupIndex }

		private fun visibleTabsInGroup(groupIndex: Int): List<Int> =
			tabsInGroup(groupIndex).filter { !isTabHidden(it) }

		private fun selectTabGroup(groupIndex: Int) {
			val panel = tabsPanel ?: return
			activeTabGroup = groupIndex
			val active = panel.activeIndex
			if (tabGroupOfTab.getOrNull(active) != groupIndex || isTabHidden(active)) {
				visibleTabsInGroup(groupIndex).firstOrNull()?.let { panel.activeIndex = it }
			}
			scheduleTabGroups()
		}

		/**
		 * Show only the active group's tabs in the tab strip, and refresh the group bar.
		 *
		 * Uses KVision widget classes (on the [io.kvision.panel.Tab] `<li>`s), not DOM classList,
		 * so it works before the form is mounted and survives KVision re-rendering the strip.
		 * Classes only change when their state does, to avoid needless re-renders.
		 */
		private fun scheduleTabGroups() {
			if (!usesTabGroups()) {
				return
			}
			val panel = tabsPanel ?: return

			// if every tab in the active group got hidden by conditions, move to a group that still has tabs
			if (visibleTabsInGroup(activeTabGroup).isEmpty()) {
				val fallback = tabGroupList.indices.firstOrNull { visibleTabsInGroup(it).isNotEmpty() }
				if (fallback != null && fallback != activeTabGroup) {
					activeTabGroup = fallback
					visibleTabsInGroup(fallback).firstOrNull()?.let { panel.activeIndex = it }
				}
			}

			for ((i, tab) in panel.getTabs().withIndex()) {
				tab.setCssClass(TAB_GROUP_HIDDEN_CLASS, tabGroupOfTab.getOrNull(i) != activeTabGroup)
			}

			// a strip with a single tab just repeats the group name, so hide it
			panel.setCssClass(TAB_GROUP_SINGLE_CLASS, visibleTabsInGroup(activeTabGroup).size <= 1)

			for ((groupIndex, button) in tabGroupButtons) {
				val show = visibleTabsInGroup(groupIndex).isNotEmpty()
				if (button.visible != show) {
					button.visible = show
				}
				button.setCssClass("active", groupIndex == activeTabGroup)
			}
		}

		/** Turn a group's button red while any of its tabs has missing required values. */
		private fun applyTabGroupValidation(validations: List<ArgsFormTabValidation>) {
			if (!usesTabGroups()) {
				return
			}
			for ((groupIndex, button) in tabGroupButtons) {
				val missing = validations.any {
					it.hasMissingRequired && tabGroupOfTab.getOrNull(it.tabIndex) == groupIndex
				}
				button.setCssClass(TAB_MISSING_REQUIRED_CLASS, missing)
			}
		}

		fun refreshResourcesTabSeparation() {
			val panel = tabsPanel ?: return
			panel.scheduleResourcesTabSeparation(resourcesTabIndexes)
			refreshParameterTabValidationStyles()
		}

		fun refreshParameterTabValidationStyles() {
			val panel = tabsPanel ?: return
			val validations = ArrayList<ArgsFormTabValidation>()

			for (tab in form.extraTabs) {
				if (tab.tabIndex < 0) {
					continue
				}
				val check = tab.hasMissingRequired
					?: continue
				validations.add(
					ArgsFormTabValidation(
						tabIndex = tab.tabIndex,
						hasMissingRequired = check(),
					)
				)
			}

			for (info in parameterTabInfos) {
				validations.add(
					ArgsFormTabValidation(
						tabIndex = info.tabIndex,
						hasMissingRequired = hasMissingRequiredArgs(info.groupArgs),
					)
				)
			}

			applyTabGroupValidation(validations)

			if (validations.isEmpty()) {
				return
			}

			panel.scheduleArgsFormTabValidation(validations)
		}

		private fun hasMissingRequiredArgs(groupArgs: List<Arg>): Boolean =
			groupArgs.any { arg ->
				val info = controls[arg]
					?: return@any false
				arg.isActiveRequired() && info.control.isDefault()
			}

		override fun blur() {}
		override fun focus() {}

		private fun showAdvanced(): Boolean =
			advancedToggle.value

		private fun showOnlySpecified(): Boolean =
			specifiedToggle.value

		private fun addOption(parent: Container, label: String, toggle: ToggleSwitch) {
			parent.div(classes = setOf("args-form-option")) {
				add(toggle)
				span(label, classes = setOf("args-form-option-label")).onClick {
					if (toggle.enabled) {
						toggle.value = !toggle.value
						toggle.onChange(toggle.value)
					}
				}
			}
		}

		private fun refreshAllTabs(animate: Boolean = false) {
			for (tab in tabs.values) {
				tab.updateVisibility(animate)
			}
			refreshSearchState()
			refreshConditionallyEmptyTabs()
		}

		/** Show the no-hits message, and hide what can't match, while searching. */
		private fun refreshSearchState() {
			val searching = isSearching()
			searchClearButton.visible = !searchInput.value.isNullOrEmpty()
			for (elem in groupTabExtraElems) {
				if (elem.visible == searching) {
					elem.visible = !searching
				}
			}
			val noHits = searching && tabs.values.none { it.hasVisibleRows() }
			// a class rather than visible=false, so the tab strip stays in the DOM for the tab styles
			setCssClass("args-form-search-no-hits", noHits)
			searchNoHitsMessage.visible = noHits
			if (noHits) {
				searchNoHitsText.content = buildString {
					append("No parameters match \u201c")
					append(searchInput.value?.trim() ?: "")
					append("\u201d.")
					if (showOnlySpecified()) {
						append(" Turn off Non-default only to search all parameters.")
					}
				}
			}
		}

		private fun clearSearch() {
			if (searchInput.value.isNullOrEmpty()) {
				return
			}
			searchInput.value = null
			refreshAllTabs()
		}

		/**
		 * Hide tabs that have nothing to show: parameter-group tabs whose every row is
		 * inactive due to conditions (e.g. Frame alignment when movie.no_frames is true),
		 * and, while searching, tabs without a match. Filter toggles alone do not hide tabs.
		 */
		private fun refreshConditionallyEmptyTabs() {
			val panel = tabsPanel ?: return
			val root = panel.getHTMLElement() ?: run {
				// not mounted yet: the group filter doesn't need the DOM
				scheduleTabGroups()
				return
			}
			var activeHidden = false
			val active = panel.activeIndex

			for (tabIndex in 0 until tabCount) {
				val item = root.querySelector("ul.nav-tabs > li:nth-child(${tabIndex + 1})") as? HTMLElement
					?: continue
				val show = !isTabHidden(tabIndex)
				val display = if (show) "" else "none"
				if (item.style.display != display) {
					item.style.display = display
				}
				if (!show && tabIndex == active) {
					activeHidden = true
				}
			}

			if (activeHidden) {
				fun isShown(info: ArgsFormParameterTabInfo): Boolean {
					val item = root.querySelector("ul.nav-tabs > li:nth-child(${info.tabIndex + 1})") as? HTMLElement
						?: return false
					return item.style.display != "none"
				}
				// prefer staying within the selected tab group
				val firstVisible = parameterTabInfos.firstOrNull {
						usesTabGroups() && tabGroupOfTab.getOrNull(it.tabIndex) == activeTabGroup && isShown(it)
					}
					?: parameterTabInfos.firstOrNull { isShown(it) }
				if (firstVisible != null) {
					tabGroupOfTab.getOrNull(firstVisible.tabIndex)?.let { activeTabGroup = it }
					panel.activeIndex = firstVisible.tabIndex
				} else {
					// Fall back to any non-parameter tab (extras) still visible.
					for (i in 0 until tabCount) {
						val item = root.querySelector("ul.nav-tabs > li:nth-child(${i + 1})") as? HTMLElement
							?: continue
						if (item.style.display != "none") {
							tabGroupOfTab.getOrNull(i)?.let { activeTabGroup = it }
							panel.activeIndex = i
							break
						}
					}
				}
			}

			scheduleTabGroups()
		}

		fun areRequiredArgsSpecified(): Boolean =
			controls.none { it.control.arg.isActiveRequired() && it.control.isDefault() }

		fun missingRequiredArgNames(): List<String> =
			controls
				.filter { it.control.arg.isActiveRequired() && it.control.isDefault() }
				.map { it.control.arg.name }

		private fun Arg.isActiveRequired(): Boolean {
			if (!isRequiredIn(form.blockId)) {
				return false
			}
			if (fullId in form.excludeArgFullIds) {
				return false
			}
			form.blockId?.let { blockId ->
				if (!hidden.isVisibleInBlock(blockId)) {
					return false
				}
			}
			return isConditionSatisfied()
		}

		private fun Arg.isConditionSatisfied(): Boolean {
			val condition = condition
				?: return true
			val targetFullId = condition.targetFullId(groupId)
			if (condition.isSkippedIn(form.blockId, values.args.arg(targetFullId))) {
				return true
			}
			val parentControl = controls[targetFullId]
			if (parentControl == null) {
				if (targetFullId !in form.externalConditionArgFullIds) {
					return condition.groupId != null
				}
				val parentArg = values.args.arg(targetFullId)
					?: return condition.groupId != null
				return externalConditionValue(values, parentArg) in condition.values
					&& (parentArg.condition == null || parentArg.isConditionSatisfied())
			}
			val parentValue = parentControl.control.getValueAsString()
				?: ""
			if (parentValue !in condition.values) {
				return false
			}
			val parentArg = parentControl.control.arg
			return parentArg.condition == null || parentArg.isConditionSatisfied()
		}

		fun areAtDefaults(): Boolean =
			controls.all { it.control.isDefault() }

		fun resetToDefaults() {
			values.clear()
			batch {
				for (info in controls) {
					info.control.argValue = null
					info.updateIcon()
				}
			}
			refreshAllTabs(animate = true)
			refreshParameterTabValidationStyles()
		}

		fun updateExternalArgValues(update: (ArgValues) -> Unit) {
			update(values)
			if (form.externalConditionArgFullIds.isNotEmpty()) {
				// e.g. turning off "No movie frames" on Grouping shows the Frame alignment tab again
				refreshAllTabs(animate = true)
				refreshParameterTabValidationStyles()
			}
		}

		fun refreshControlValues() {
			asToml = asToml
		}

		/**
		 * Arguments that some other tab's rows are conditioned on, by full id. Conditions chain
		 * through their parents, so everything up the chain counts: unchecking a grandparent can
		 * hide a row in another tab just as much as changing the argument it names directly.
		 */
		private val crossTabConditionSources: Set<String> =
			buildSet {
				val argsByFullId = form.args.args.associateBy { it.fullId }
				for (arg in form.args.args) {
					val condition = arg.condition
						?.takeIf { it.groupId != null }
						?: continue
					var targetFullId: String? = condition.targetFullId(arg.groupId)
					// add() returns false once we reach an id already seen, which also breaks cycles
					while (targetFullId != null && add(targetFullId)) {
						val target = argsByFullId[targetFullId]
						targetFullId = target?.condition?.targetFullId(target.groupId)
					}
				}
			}

		private fun wrapGroupTabExtra(groupId: String?, tab: ArgsInputs): io.kvision.core.Widget {
			val extras = form.groupTabExtras.filter { it.groupId == groupId }
			if (extras.isEmpty()) {
				return tab
			}
			groupTabExtraElems.addAll(extras.map { it.elem })
			return Div(classes = setOf("args-form-group-tab")).apply {
				for (extra in extras.filter { it.position == GroupTabExtra.Position.Before }) {
					add(extra.elem)
				}
				add(tab)
				for (extra in extras.filter { it.position == GroupTabExtra.Position.After }) {
					add(extra.elem)
				}
			}
		}

		private fun makeArgsInputs(groupArgs: List<Arg>, sectionizeResources: Boolean = false): ArgsInputs {
			val resolvedArgs = if (sectionizeResources) {
				groupArgs.sortedForResourcesTab(form.resourcesSectionMode)
			} else {
				groupArgs
			}
			val blockId = form.blockId
			val implicitArgFullIds = if (blockId != null) {
				resolvedArgs
					.filter { !it.hidden.isVisibleInBlock(blockId) }
					.map { it.fullId }
					.toSet()
			} else {
				emptySet()
			}
			return ArgsInputs(
				args = resolvedArgs,
				values = values,
				controls = controls,
				outNodes = form.outNodes,
				enabled = form.enabled,
				showAdvanced = ::showAdvanced,
				showOnlySpecified = ::showOnlySpecified,
				searchTerms = ::searchTerms,
				excludeArgFullIds = form.excludeArgFullIds,
				externalConditionArgFullIds = form.externalConditionArgFullIds,
				implicitArgFullIds = implicitArgFullIds,
				sectionizeResources = sectionizeResources,
				resourcesSectionMode = form.resourcesSectionMode,
				currentJobDir = form.currentJobDir,
				blockId = blockId,
				onValuesChange = {
					refreshParameterTabValidationStyles()
					this@ArgsForm.onValuesChange?.invoke()
				},
				onArgChanged = { arg ->
					if (arg.fullId in crossTabConditionSources || arg.fullId in class2dMergeResourceSources) {
						refreshAllTabs(animate = true)
					}
				},
			)
		}

		init {
			val me = this@Input

			me.div(classes = setOf("args-form-toolbar")) {
				div(classes = setOf("args-form-search")) {
					iconStyled("fas fa-search", classes = setOf("args-form-search-icon"))
					add(me.searchInput)
					add(me.searchClearButton)
				}
				div(classes = setOf("args-form-options")) {
					me.addOption(this, "Advanced options", me.advancedToggle)
					me.addOption(this, "Non-default only", me.specifiedToggle)
				}
			}

			me.add(me.searchNoHitsMessage)
			me.searchNoHitsMessage.visible = false
			me.searchClearButton.visible = false

			val useTabPanel = me.form.args.groups.isNotEmpty() || me.form.extraTabs.isNotEmpty()

			if (useTabPanel) {
				val resourcesTabIndexes = mutableListOf<Int>()
				var nextTabIndex = 0

				// group bar goes above the tab strip; buttons are added once we know which groups have tabs
				val tabGroupBar = if (me.form.tabGroups.isNotEmpty()) {
					me.div(classes = setOf("args-form-tab-groups"))
				} else {
					null
				}
				// index into form.tabGroups for each tab, or form.tabGroups.size for "Other"
				val rawTabGroups = ArrayList<Int>()

				fun trackTab(
					name: String,
					groupId: String?,
					groupArgs: List<Arg>?,
					extraTab: ExtraTab? = null,
				) {
					if (tabGroupBar != null) {
						val index = me.form.tabGroups.indexOfFirst { it.contains(groupId, extraTab?.name) }
						rawTabGroups.add(if (index >= 0) index else me.form.tabGroups.size)
					}
					if (isResourcesTab(name, groupId, groupArgs)) {
						resourcesTabIndexes.add(nextTabIndex)
					}
					extraTab?.tabIndex = nextTabIndex
					if (!groupArgs.isNullOrEmpty()) {
						parameterTabInfos.add(ArgsFormParameterTabInfo(nextTabIndex, groupId, groupArgs))
					}
					nextTabIndex++
				}

				// parameter tabs that will be shown, so extra tabs anchored to a missing one fall back to their position
				val shownGroupIds = me.form.args.groups
					.filter { group ->
						val groupArgs = me.form.args.args(group)
						groupArgs.isNotEmpty() && !groupArgs.all { it.fullId in me.form.excludeArgFullIds }
					}
					.map { it.groupId }
					.toSet()

				val tabsPanel = me.tabPanel(classes = setOf("tabs", "tabs-nested")) {
					for (tab in me.form.extraTabs.filter { it.position == ExtraTab.Position.Before && !it.placedAfterGroup(shownGroupIds) }) {
						trackTab(tab.name, null, null, tab)
						addArgsFormTab(tab.name, tab.elem)
					}

					if (me.form.args.groups.isNotEmpty()) {
						for (group in me.form.args.groups) {
							val groupArgs = me.form.args.args(group)
							if (groupArgs.isEmpty()) {
								continue
							}
							if (groupArgs.all { it.fullId in me.form.excludeArgFullIds }) {
								continue
							}
							val sectionize = isResourcesTab(group.name, group.groupId, groupArgs)
							val tab = me.makeArgsInputs(groupArgs, sectionizeResources = sectionize)
							me.tabs[group.groupId] = tab
							trackTab(group.name, group.groupId, groupArgs)
							val tabContent = me.wrapGroupTabExtra(group.groupId, tab)
							addArgsFormTab(group.name, tabContent, group.groupId, groupArgs)
							for (extra in me.form.extraTabs.filter { it.afterGroupId == group.groupId }) {
								trackTab(extra.name, null, null, extra)
								addArgsFormTab(extra.name, extra.elem)
							}
						}
					} else if (me.form.args.args.isNotEmpty()) {
						val sectionize = isResourcesTab("Parameters", null, me.form.args.args)
						val tab = me.makeArgsInputs(me.form.args.args, sectionizeResources = sectionize)
						me.tabs[null] = tab
						trackTab("Parameters", null, me.form.args.args)
						addArgsFormTab("Parameters", tab)
					}

					for (tab in me.form.extraTabs.filter { it.position == ExtraTab.Position.After && !it.placedAfterGroup(shownGroupIds) }) {
						trackTab(tab.name, null, null, tab)
						addArgsFormTab(tab.name, tab.elem)
					}
				}
				me.tabsPanel = tabsPanel
				me.tabCount = nextTabIndex
				me.resourcesTabIndexes = resourcesTabIndexes

				if (tabGroupBar != null) {
					val allGroups = me.form.tabGroups + ArgsFormTabGroup(ArgsFormTabGroup.OTHER_NAME)
					val usedRaw = rawTabGroups.distinct().sorted()
					me.tabGroupList = usedRaw.map { allGroups[it] }
					me.tabGroupOfTab = rawTabGroups.map { usedRaw.indexOf(it) }
					me.activeTabGroup = me.tabGroupOfTab.getOrNull(tabsPanel.activeIndex) ?: 0
					// segmented controls, like the View pane tabs; right-aligned groups (Resources) get their own
					val leftSegments = tabGroupBar.div(classes = setOf("args-form-tab-group-segments"))
					val rightSegments = if (me.tabGroupList.any { it.alignRight }) {
						tabGroupBar.div(classes = setOf("args-form-tab-group-segments", TAB_ALIGN_RIGHT_CLASS))
					} else {
						null
					}
					for ((groupIndex, group) in me.tabGroupList.withIndex()) {
						val segments = if (group.alignRight && rightSegments != null) rightSegments else leftSegments
						val button = segments.div(classes = setOf("args-form-tab-group")) {
							setAttribute("role", "tab")
							if (group.icon != null) {
								iconStyled(group.icon)
							}
							span(group.name)
						}
						button.onClick {
							me.selectTabGroup(groupIndex)
						}
						me.tabGroupButtons[groupIndex] = button
					}
					me.scheduleTabGroups()
				}

				tabsPanel.scheduleResourcesTabSeparation(resourcesTabIndexes)
				// Cross-tab conditions (for example Merge resources on nr_split) are
				// evaluated as each tab is built, before later tabs' controls exist.
				refreshAllTabs()
				refreshParameterTabValidationStyles()
			} else {
				val sectionize = isResourcesTab("Parameters", null, me.form.args.args)
				val tab = me.makeArgsInputs(me.form.args.args, sectionizeResources = sectionize)
				me.tabs[null] = tab
				me.add(tab)
			}

			me.advancedToggle.onChange = { value ->
				Storage.showAdvancedArgs = value
				me.refreshAllTabs(animate = true)
			}
			me.specifiedToggle.onChange = { value ->
				Storage.showOnlySpecifiedArgs = value
				me.refreshAllTabs(animate = true)
			}
			me.searchInput.onEvent {
				input = { me.refreshAllTabs() }
				keydown = { event ->
					if (event.key == "Escape" && !me.searchInput.value.isNullOrEmpty()) {
						event.preventDefault()
						event.stopPropagation()
						me.clearSearch()
					}
				}
			}
			me.searchClearButton.onClick {
				me.clearSearch()
				me.searchInput.focus()
			}
		}
	}

	override val input = Input()

	override val invalidFeedback: InvalidFeedback get() = InvalidFeedback()

	override var value: ArgValuesToml?
		get() = input.asToml
		set(value) { input.asToml = value }

	override fun blur() = input.blur()
	override fun focus() = input.focus()

	override fun subscribe(observer: (String?) -> Unit): () -> Unit {
		throw Error("not implemented")
	}

	/** Reset every parameter to its schema default value. */
	fun resetToDefaults() {
		input.resetToDefaults()
		onValuesChange?.invoke()
	}

	/**
	 * Update stored values for args managed outside the visible form (e.g. args
	 * excluded from the form but edited via an external input like [DataPathsInput]).
	 * Fires [onValuesChange] so change indicators, autosave, and Run/Save buttons
	 * treat the edit like any other parameter change.
	 */
	fun updateExternalArgValues(update: (ArgValues) -> Unit) {
		input.updateExternalArgValues(update)
		onValuesChange?.invoke()
	}

	fun refreshControlValues() {
		input.refreshControlValues()
	}

	fun refreshResourcesTabSeparation() {
		input.refreshResourcesTabSeparation()
	}

	/** Index of the selected parameter group tab, or null when this form has no tabs. */
	fun activeTabIndex(): Int? =
		(input as Input).activeTabIndex()

	/** Select a parameter group tab by index. Out-of-range indices are ignored. */
	fun showTabIndex(index: Int) {
		(input as Input).showTabIndex(index)
	}

	fun refreshParameterTabValidationStyles() {
		input.refreshParameterTabValidationStyles()
	}

	init {
		add(input)
	}


	class ExtraTab(
		val name: String,
		val position: Position,
		classes: Set<String> = emptySet(),
		/** When set and that parameter tab is shown, place this tab right after it instead of at [position]. */
		val afterGroupId: String? = null,
		val initer: Container.() -> Unit,
	) {
		val elem = Div(classes = classes).apply(initer)

		internal fun placedAfterGroup(shownGroupIds: Set<String>): Boolean =
			afterGroupId != null && afterGroupId in shownGroupIds

		var tabIndex: Int = -1

		/** When set, the tab link turns red while this returns true. */
		var hasMissingRequired: (() -> Boolean)? = null

		enum class Position {
			Before,
			After
		}
	}

	/** Content inserted into an existing parameter-group tab (not a separate ExtraTab). */
	class GroupTabExtra(
		val groupId: String,
		val position: Position = Position.Before,
		classes: Set<String> = emptySet(),
		val initer: Container.() -> Unit,
	) {
		val elem = Div(classes = classes).apply(initer)

		enum class Position {
			Before,
			After
		}
	}
}


/** Re-apply Resources tab right alignment on every ArgsForm under [container]. */
fun Container.refreshArgsFormResourcesTabAlignment() {
	fun apply() {
		forEachArgsForm { it.refreshResourcesTabSeparation() }
	}
	apply()
	window.requestAnimationFrame {
		apply()
		window.requestAnimationFrame { apply() }
	}
}

/** Parameter group tab selected in the first args form under this container, if any. */
internal fun Container.argsFormActiveTabIndex(): Int? {
	var index: Int? = null
	forEachArgsForm { form ->
		if (index == null) {
			index = form.activeTabIndex()
		}
	}
	return index
}

/** Re-select a parameter group tab after the args form was rebuilt. */
internal fun Container.restoreArgsFormActiveTab(index: Int) {
	forEachArgsForm { it.showTabIndex(index) }
}

/** Re-apply Resources tab right alignment after the form is mounted (inline parameters load asynchronously). */
internal fun Container.forEachArgsForm(block: (ArgsForm) -> Unit) {
	for (child in getChildren()) {
		if (child is ArgsForm) {
			block(child)
		}
		if (child is Container) {
			child.forEachArgsForm(block)
		}
	}
}


private data class ArgsFormParameterTabInfo(
	val tabIndex: Int,
	val groupId: String?,
	val groupArgs: List<Arg>,
)

private data class ResourcesSectionHeader(
	val section: ResourcesArgSection,
	val header: Div,
	val members: MutableList<ControlInfo> = ArrayList(),
)

data class ControlInfo(
	val control: ArgInputControl,
	val icon: ArgIcon,
	val row: Div,
	val blockId: String? = null,
) {

	/** False while the row's condition hides it, so its R badge follows the condition. */
	var isConditionMet: () -> Boolean = { true }

	fun isRowShown(): Boolean =
		!row.hasCssClass("args-form-row-hidden")

	fun setRowVisible(visible: Boolean, animate: Boolean = false) {
		if (isRowShown() == visible) {
			return
		}

		if (!animate) {
			row.addCssClass("args-form-row-no-transition")
			if (visible) {
				row.removeCssClass("args-form-row-hidden")
			} else {
				row.addCssClass("args-form-row-hidden")
			}
			window.requestAnimationFrame {
				row.removeCssClass("args-form-row-no-transition")
			}
			return
		}

		row.removeCssClass("args-form-row-no-transition")
		if (visible) {
			row.addCssClass("args-form-row-hidden")
			window.requestAnimationFrame {
				row.removeCssClass("args-form-row-hidden")
			}
		} else {
			row.addCssClass("args-form-row-hidden")
		}
	}

	fun updateIcon() {
		icon.state = if (control.isDefault()) {
			if (control.arg.isRequiredIn(blockId) && isConditionMet()) {
				ArgIcon.State.Required
			} else {
				ArgIcon.State.Default
			}
		} else {
			ArgIcon.State.Specified
		}
	}
}


class Controls : Iterable<ControlInfo> {

	private val map = HashMap<String, ControlInfo>()

	operator fun set(arg: Arg, info: ControlInfo) {
		map[arg.fullId] = info
	}

	operator fun get(fullId: String): ControlInfo? =
		map[fullId]

	operator fun get(arg: Arg): ControlInfo? =
		get(arg.fullId)

	fun getOrThrow(fullId: String): ControlInfo =
		get(fullId)
			?: throw NoSuchElementException("no control for $fullId")

	fun getOrThrow(arg: Arg): ControlInfo =
		getOrThrow(arg.fullId)

	override fun iterator(): Iterator<ControlInfo> =
		map.values.iterator()
}


private data class ArgRowLayout(
	val arg: Arg,
	val depth: Int,
	val parentArgId: String?,
	val ancestorArgIds: List<String>,
)

private fun computeArgRowLayouts(
	args: List<Arg>,
	excludeArgFullIds: Set<String>,
	implicitArgFullIds: Set<String> = emptySet(),
): List<ArgRowLayout> {
	val conditionTargetStack = ArrayList<String>()
	val layouts = ArrayList<ArgRowLayout>()

	for (arg in args) {
		if (arg.fullId in excludeArgFullIds || arg.fullId in implicitArgFullIds) {
			continue
		}

		// a cross-tab condition has no parent row here to nest under, so it stays at the root
		val parentRowCondition = arg.condition
			?.takeIf { it.groupId == null }
		var depth = 0
		var ancestorArgIds = emptyList<String>()
		var foundParent = true

		if (parentRowCondition != null) {
			var found = false
			while (conditionTargetStack.isNotEmpty()) {
				if (parentRowCondition.argId == conditionTargetStack.last()) {
					found = true
					depth = conditionTargetStack.size
					ancestorArgIds = conditionTargetStack.toList()
					break
				}
				conditionTargetStack.removeLast()
			}
			foundParent = found
			if (!found) {
				val src = arg.fullId
				val dst = "${arg.groupId}_${parentRowCondition.argId}"
				console.warn("Arg $src had a condition on $dst, but $dst was not found"
					+ " in the contiguous block of conditional arguments before $src")
			}
		} else {
			conditionTargetStack.clear()
		}

		layouts.add(
			ArgRowLayout(
				arg = arg,
				depth = depth,
				parentArgId = parentRowCondition?.argId,
				ancestorArgIds = ancestorArgIds,
			)
		)

		// Root rows (no same-tab parent, cross-tab condition, or parent skipped as
		// implicit/hidden) can still parent subsequent conditional rows — e.g. movie.ali
		// when movie.no_frames is hidden on preprocess.
		if (parentRowCondition == null || depth > 0 || !foundParent) {
			conditionTargetStack.add(arg.argId)
		}
	}

	return layouts
}

private class ArgsTreeContainerStack(
	private val root: Container,
) {
	private val openChildren = ArrayList<Div>()

	fun resetToRoot() {
		openChildren.clear()
	}

	fun parentForDepth(depth: Int): Container {
		while (openChildren.size > depth) {
			openChildren.removeLast()
		}
		while (openChildren.size < depth) {
			val children = Div(classes = setOf("args-tree-children"))
			val attachTo = openChildren.lastOrNull() ?: root
			attachTo.add(children)
			openChildren.add(children)
		}
		return if (depth == 0) {
			root
		} else {
			openChildren.last()
		}
	}
}


class ArgsInputs(
	val args: List<Arg>,
	val values: ArgValues,
	val controls: Controls,
	val outNodes: List<Node>,
	val enabled: Boolean,
	val showAdvanced: () -> Boolean,
	val showOnlySpecified: () -> Boolean,
	/** Words of the parameter search (see [parseArgSearchTerms]); empty when not searching. */
	val searchTerms: () -> List<ArgSearchTerm> = { emptyList() },
	val excludeArgFullIds: Set<String> = emptySet(),
	/** See [ArgsForm.externalConditionArgFullIds]. */
	val externalConditionArgFullIds: Set<String> = emptySet(),
	/** Present for condition evaluation, but not shown as a form row. */
	val implicitArgFullIds: Set<String> = emptySet(),
	val sectionizeResources: Boolean = false,
	val resourcesSectionMode: ResourcesSectionMode = ResourcesSectionMode.Block,
	val currentJobDir: String? = null,
	val blockId: String? = null,
	val onValuesChange: (() -> Unit)? = null,
	/** Lets the form refresh other tabs whose rows are conditioned on an argument in this one. */
	val onArgChanged: ((Arg) -> Unit)? = null,
) : Div(classes = setOf("args-inputs")) {

	private val paramGrid = Div(classes = setOf("param-grid"))
	private val filteredEmptyText = Span()
	private val filteredEmptyMessage = Div(classes = setOf("args-form-filtered-empty", "empty")) {
		iconStyled("fas fa-filter", classes = setOf("icon"))
		add(this@ArgsInputs.filteredEmptyText)
	}
	private val rowLayouts = computeArgRowLayouts(args, excludeArgFullIds, implicitArgFullIds)
	private val layoutIndexByArg = rowLayouts.withIndex().associate { (index, layout) -> layout.arg to index }
	private val treeContainerStack = ArgsTreeContainerStack(paramGrid)
	private val tabControlInfos = ArrayList<ControlInfo>()
	private val sectionHeaders = ArrayList<ResourcesSectionHeader>()
	/** The live "search size" line of Reference-based refinement and Relion 3D classification, when this tab has one. */
	private var searchCost: SearchCostRow? = null
	/** What the parameter search matches, by arg full id. */
	private val searchTextByFullId = HashMap<String, ArgSearchText>()
	/** Rows this row is nested under in this tab, outermost first, by arg full id. */
	private val ancestorFullIdsByFullId: Map<String, List<String>> =
		rowLayouts.associate { layout ->
			layout.arg.fullId to layout.ancestorArgIds.map { Arg.fullId(layout.arg.groupId, it) }
		}

	init {
		add(filteredEmptyMessage)
		add(paramGrid)
		filteredEmptyMessage.visible = false

		val conditionTargetStack = ArrayList<ControlInfo>()
		var currentSection: ResourcesArgSection? = null

		for (arg in args) {

			if (arg.fullId in excludeArgFullIds) {
				continue
			}

			val implicit = arg.fullId in implicitArgFullIds
			val depth = if (implicit) {
				0
			} else {
				val rowLayout = layoutIndexByArg[arg]
					?.let { rowLayouts[it] }
					?: error("missing row layout for ${arg.fullId}")
				rowLayout.depth
			}

			val section = if (implicit) {
				null
			} else if (sectionizeResources) {
				ResourcesArgSection.fromArgName(arg.name)
			} else {
				null
			}
			if (section != null && !section.isVisible(resourcesSectionMode)) {
				continue
			}
			if (section != null && section != currentSection) {
				currentSection = section
				val header = Div(classes = setOf("args-form-section-header")) {
					span(section.displayLabel(this@ArgsInputs.resourcesSectionMode), classes = setOf("args-form-section-title"))
				}
				val sectionHeader = ResourcesSectionHeader(section, header)
				sectionHeaders.add(sectionHeader)
				// Section headers sit at the root of the param grid, not inside conditional trees.
				paramGrid.add(header)
				treeContainerStack.resetToRoot()
			}

			val icon = ArgIcon(ArgIcon.State.Default)

			val control: ArgInputControl = if (arg.input != null) {
				when (arg.input) {

					is ArgInput.ParFile -> ArgInputFile(arg, "*.bz2", outNodes) {
						when (it) {

							is SingleParticlePreprocessingNode,
							is TomographyPreprocessingNode,
							is TomographyPickingNode,
							is TomographyEasymodeEvalNode,
							is TomographyParticlesEvalNode -> Paths.join(it.jobDir, "frealign")

							is SingleParticleCoarseRefinementNode,
							is SingleParticleInitialRefineRelionNode,
							is SingleParticleRelionClass3dNode,
							is SingleParticleRelionRefinementNode,
							is SingleParticleRelionCtfRefineNode,
							is SingleParticleRelionPolishNode,
							is SingleParticleFineRefinementNode,
							is SingleParticleFlexibleRefinementNode,
							is SingleParticlePostprocessingNode,
							is SingleParticleMaskingNode,
							is TomographyInitialRefinementNode,
							is TomographyRelionRefinementNode,
							is TomographyRelionClass3dNode,
							is TomographyInitialRefineRelionNode,
							is TomographyMcoreRefineNode,
							is SingleParticleMcoreRefineNode,
							is TomographyReferenceFreeRefinementNode,
							is TomographyReferenceBasedRefinementNode,
							is TomographyNewCoarseRefinementNode,
							is TomographyNewCoarseClassificationNode,
							is TomographyCoarseRefinementNode,
							is TomographyFineRefinementNode,
							is TomographyMovieCleaningNode,
							is SingleParticleRelionDataNode,
							is TomographyRelionDataNode,
							is TomographyFlexibleRefinementNode,
							is TomographyAfterFlexibleRefinementNode -> Paths.join(it.jobDir, "frealign/maps")

							else -> it.jobDir
						}
					}

					is ArgInput.StarFile ->
						if (arg.fullId == RELION_CONTINUE_ARG && !currentJobDir.isNullOrBlank()) {
							ArgInputFile(arg, "*optimiser.star", Paths.join(currentJobDir, "relion"))
						} else {
							ArgInputFile(arg, "*.star", outNodes) { Paths.join(it.jobDir, "relion") }
						}
					is ArgInput.ParquetFile -> ArgInputFile(arg, "*.parquet", outNodes) { it.jobDir }
					is ArgInput.CsFile -> ArgInputFile(arg, "*.cs", outNodes) { it.projectDir }
					is ArgInput.PthtarFile -> ArgInputFile(arg, "*.pth.tar", outNodes) { it.projectDir }
					is ArgInput.TxtFile -> ArgInputFile(arg, "*.txt", outNodes) { Paths.join(it.jobDir, "frealign") }
					is ArgInput.InitialModel -> {
						val stackInput = blockId == "spr_tomo_stack_handler" && arg.fullId == "image_handler_input"
						val mapInput = (blockId == "spr_tomo_image_handler" && arg.fullId == "image_handler_input")
							|| (blockId == "spr_helix_toolbox" && arg.fullId == "helix_toolbox_input")
						// maps and tomograms also come as .rec and .map, which are MRC files under another name
						val maps = "*.mrc|*.rec|*.map"
						ArgInputFile(
							arg,
							when {
								stackInput -> "*.mrcs|*.star"
								mapInput -> maps
								arg.fullId == "image_handler_input" -> "$maps|*.mrcs|*.star"
								else -> maps
							},
							outNodes,
							MapSourceFields.of(arg.fullId)
						) {
							val folder = when {
								stackInput || (arg.fullId == "image_handler_input" && !mapInput) -> "relion"
								else -> "frealign/maps"
							}
							Paths.join(it.jobDir, folder)
						}
					}
					is ArgInput.HalfMap -> ArgInputFile(arg, "*_half1.mrc", outNodes) { Paths.join(it.jobDir, "frealign/maps") }
					is ArgInput.TopazTrainedModel -> ArgInputFile(arg, "*.sav", outNodes) { Paths.join(it.jobDir, "train") }
					is ArgInput.IsonetTrainedModel -> ArgInputFile(arg, "*.h5", outNodes) { Paths.join(it.jobDir, "train") }
					is ArgInput.Isonet2TrainedModel -> ArgInputFile(arg, "*.pt", outNodes) { Paths.join(it.jobDir, "train") }
					is ArgInput.EasymodeModel -> ArgInputFile(arg, "*.h5|*.scnm")
					is ArgInput.CryocareTrainedModel -> ArgInputFile(arg, "*.tar.gz", outNodes) { Paths.join(it.jobDir, "train") }
					is ArgInput.MilopypEvalCoordinates -> ArgInputFile(arg, "*.gzip", outNodes) { Paths.join(it.jobDir, "train") }
					is ArgInput.MilopypPatches -> ArgInputFile(arg, "*.npz", outNodes) { Paths.join(it.jobDir, "train") }
					is ArgInput.TrainedModel2D -> ArgInputFile(arg, "*.training", outNodes) { it.projectDir }
					is ArgInput.TrainedModel3D -> ArgInputFile(arg, "*.pth", outNodes) { Paths.join(it.jobDir, "train") }

					is ArgInput.ClusterTemplate -> ArgInputClusterTemplate(arg)
					is ArgInput.SegmentationFolder -> ArgInputSegmentation(arg) {
						outNodes.firstOrNull()?.diagram?.nodes()?.toList() ?: emptyList()
					}
				}
			} else {
				when (arg.type) {
					is ArgType.TBool -> ArgInputBool(arg)
					is ArgType.TInt -> ArgInputInt(arg)
					is ArgType.TFloat -> ArgInputFloat(arg)
					is ArgType.TFloat2 -> ArgInputFloat2(arg)
					is ArgType.TStr -> ArgInputStr(arg)
					is ArgType.TEnum -> ArgInputEnum(arg)
					is ArgType.TPath -> ArgInputPath(arg)
				}
			}

			// an empty picker with no initial folder starts near its data, not at the root list (F8)
			when (control) {
				is ArgInputPath -> {
					control.input.startFolders = { pickerStartFolders(arg) }
					// "auto": the segmentation chosen upstream, where pyp resolves it
					if (control is ArgInputSegmentation) {
						control.input.allowAuto = arg.allowsAutoIn(blockId)
					}
				}
				is ArgInputFile -> {
					control.input.startFolders = { pickerStartFolders(arg) }
					// "auto" takes the parent's output, where pyp resolves it (F9, issue 056)
					control.input.allowAuto = arg.allowsAutoIn(blockId)
				}
				else -> Unit
			}

			control.enabled = enabled && (
				arg.fullId != RELION_CONTINUE_ARG || !currentJobDir.isNullOrBlank()
			)

			val condition = control.arg.condition

			if (condition == null) {
				conditionTargetStack.clear()
			}

			val displayName = if (section != null) {
				arg.resourcesDisplayName(section)
			} else {
				arg.name
			}

			searchTextByFullId[arg.fullId] = argSearchText(arg, displayName)

			val rowClasses = buildSet {
				add("args-form-row")
				if (arg.advanced) add("advanced")
			}

			val row = Div(classes = rowClasses).apply {
				id = "arg-row-${arg.fullId}"
				if (arg.advanced) {
					add(Div(classes = setOf("args-advanced-highlight")))
				}
				div(classes = setOf("param-label")) {
					div(classes = setOf("label-inner")) {
						add(icon)
						argParamLabel(control.labelTarget ?: "(no label target)", displayName)
					}
				}
				div(classes = setOf("param-control")) {
					wireArgParamValueTooltips()
					add(control)
				}
				div(classes = setOf("param-description")) {
					span(arg.description, classes = setOf("description"))
				}
			}

			val info = ControlInfo(control, icon, row, blockId)
			info.isConditionMet = { isEligibleByCondition(arg) }
			controls[arg] = info
			if (implicit) {
				continue
			}
			tabControlInfos.add(info)
			sectionHeaders.lastOrNull()?.members?.add(info)
			treeContainerStack.parentForDepth(depth).add(row)
			searchCostKindAfter(arg)?.let { kind ->
				val hintRow = SearchCostRow(kind)
				searchCost = hintRow
				treeContainerStack.parentForDepth(depth).add(hintRow.row)
			}

			if (condition != null && depth > 0) {
				conditionTargetStack.add(info)
			} else if (condition == null) {
				conditionTargetStack.add(info)
			}

			if (control.enabled) {
				control.onChange = {

					if (control.argValue == null && arg.default != null) {
						control.argValue = null
					}

					info.updateIcon()

					values[arg] = control.argValue
						.takeIf { it != arg.default }

					if (searchCost?.kind?.fullIds?.contains(arg.fullId) == true) {
						updateSearchCost()
					}

					val destControl = control.destControl
					if (destControl != null) {
						if (controls.getOrThrow(destControl.arg).icon.state == ArgIcon.State.Default) {
							destControl.argValue = null
						}
					}

					if (args.any { it.condition?.groupId == null && it.condition?.argId == arg.argId }) {
						updateVisibility(animate = true)
					}

					onArgChanged?.invoke(arg)

					onValuesChange?.invoke()
				}
			}
		}

		for (info in controls) {
			val arg = info.control.arg
			if (arg.default is ArgValue.VRef) {
				val sourceControl = controls.getOrThrow(arg.default.srcFullId).control
				info.control.sourceControl = sourceControl
				sourceControl.destControl = info.control
			}
		}

		for (info in controls) {
			if (info.control.arg in args) {
				info.control.argValue = null
			}
		}

		for (arg in args) {
			controls[arg]?.updateIcon()
		}

		updateVisibility()
	}

	fun updateVisibility(animate: Boolean = false) {

		val showAdvanced = showAdvanced()
		val showOnlySpecified = showOnlySpecified()

		// a condition parent may have changed, and with it whether a row is required,
		// which Non-default only and the search read from the badge
		for (info in tabControlInfos) {
			info.updateIcon()
		}

		val search = rowSearch(showOnlySpecified)

		batch {
			for (info in tabControlInfos) {
				val visible = isRowLogicallyVisible(
					info.control.arg,
					info,
					showAdvanced,
					showOnlySpecified,
					search,
				)
				info.setRowVisible(visible, animate)
				info.row.setCssClass(
					"args-form-row-search-context",
					search != null && info.control.arg.fullId in search.context,
				)
			}

			for (sectionHeader in sectionHeaders) {
				val anyVisible = sectionHeader.members.any { info ->
					isRowLogicallyVisible(
						info.control.arg,
						info,
						showAdvanced,
						showOnlySpecified,
						search,
					)
				}
				if (anyVisible) {
					sectionHeader.header.removeCssClass("args-form-section-header-hidden")
				} else {
					sectionHeader.header.addCssClass("args-form-section-header-hidden")
				}
			}
		}

		searchCost?.let { hint ->
			// shown while any of the rows it sums up is shown
			hint.row.visible = tabControlInfos.any { info ->
				info.control.arg.fullId in hint.kind.fullIds
					&& isRowLogicallyVisible(info.control.arg, info, showAdvanced, showOnlySpecified, search)
			}
		}
		updateSearchCost()

		updateFilteredEmptyMessage(showAdvanced, showOnlySpecified, search)
	}

	private enum class SearchCostKind(val fullIds: Set<String>) {
		Reference(SearchCost.referenceFullIds.toSet()),
		Relion(setOf(SearchCost.relionSamplingFullId, SearchCost.relionLocalSearchesFullId)),
	}

	private class SearchCostRow(val kind: SearchCostKind) {
		val text = Span(classes = setOf("search-cost"))
		val row = Div(classes = setOf("args-form-row", "search-cost-row")).apply {
			div(classes = setOf("param-label"))
			add(text)
		}
	}

	/** The hint goes right after the last search field it sums up, when this tab has them all. */
	private fun searchCostKindAfter(arg: Arg): SearchCostKind? {
		val ids = args.map { it.fullId }.toSet()
		return when {
			arg.fullId == SearchCost.referenceShiftStepFullId
				&& SearchCost.referenceFullIds.all { it in ids } -> SearchCostKind.Reference
			arg.fullId == SearchCost.relionSamplingFullId -> SearchCostKind.Relion
			else -> null
		}
	}

	/**
	 * Where an empty file picker starts, best first (F8). The file browser tries these in order,
	 * then the folder this field was last chosen in, then the root list.
	 * First the data this block reads as chosen in this form (the folder of the data path,
	 * the Relion project folder), then the parent block's folder.
	 */
	private fun pickerStartFolders(arg: Arg): List<String> = buildList {
		for ((fullId, isFolder) in pickerAnchorFullIds) {
			if (fullId == arg.fullId) {
				continue
			}
			val path = (liveValue(fullId) as? ArgValue.VPath)?.value
			FileBrowser.folderOf(path, isFolder)?.let { add(it) }
		}
		outNodes.firstOrNull()?.jobDir?.takeIf { it.isNotBlank() }?.let { jobDir ->
			// maps, particle files and masks of refinement blocks live here; other blocks don't have it
			val files = (arg.type as? ArgType.TPath)?.kind != ArgType.TPath.Kind.Folders
			if (files) {
				add(Paths.join(jobDir, "frealign/maps"))
			}
			add(jobDir)
		}
	}

	private fun liveValue(fullId: String): ArgValue? {
		val control = controls[fullId]?.control
			?: return null
		return control.argValue ?: control.arg.default
	}

	private fun liveDouble(fullId: String): Double =
		when (val v = liveValue(fullId)) {
			is ArgValue.VFloat -> v.value
			is ArgValue.VInt -> v.value.toDouble()
			else -> 0.0
		}

	private fun updateSearchCost() {
		val hint = searchCost
			?: return
		val cost = when (hint.kind) {
			SearchCostKind.Reference -> SearchCost.referenceHint(SearchCost.referencePoses(
				phi = liveDouble(SearchCost.referencePhiFullId),
				psi = liveDouble(SearchCost.referencePsiFullId),
				theta = liveDouble(SearchCost.referenceThetaFullId),
				angleStep = liveDouble(SearchCost.referenceAngleStepFullId),
				shiftRange = liveDouble(SearchCost.referenceShiftsFullId),
				shiftStep = liveDouble(SearchCost.referenceShiftStepFullId),
			))
			SearchCostKind.Relion -> {
				val sampling = (liveValue(SearchCost.relionSamplingFullId) as? ArgValue.VEnum)?.value
					?.let { SearchCost.relionSamplingDegrees(it) }
				val local = (liveValue(SearchCost.relionLocalSearchesFullId) as? ArgValue.VBool)?.value == true
				sampling?.let { SearchCost.relionHint(it, local) }
			}
		}
		hint.text.content = cost?.text
		hint.text.setCssClass("warn", cost?.warn == true)
		if (cost == null) {
			hint.row.visible = false
		}
	}

	/**
	 * Rows the parameter search shows, by arg full id, or null when not searching.
	 *
	 * A row matches when its text contains every search word. Matching ignores the Advanced
	 * options toggle, so a search finds every parameter, but honors Non-default only.
	 * The rows a match is nested under are shown too ([context]), so the match keeps its place
	 * in the tree, including when its parent switch is off and the match itself stays hidden.
	 */
	private fun rowSearch(showOnlySpecified: Boolean): RowSearch? {
		val terms = searchTerms()
		if (terms.isEmpty()) {
			return null
		}
		val hits = HashSet<String>()
		for (info in tabControlInfos) {
			// Non-default only keeps required rows, which still need a value
			if (showOnlySpecified && info.icon.state == ArgIcon.State.Default) {
				continue
			}
			val fullId = info.control.arg.fullId
			val text = searchTextByFullId[fullId]
				?: continue
			if (terms.all { text.matches(it) }) {
				hits.add(fullId)
			}
		}
		val context = HashSet<String>()
		for (fullId in hits) {
			for (ancestor in ancestorFullIdsByFullId[fullId].orEmpty()) {
				if (ancestor !in hits) {
					context.add(ancestor)
				}
			}
		}
		return RowSearch(hits, context)
	}

	private class RowSearch(
		val hits: Set<String>,
		/** Rows shown only because a match is nested under them. */
		val context: Set<String>,
	)

	private fun isRowLogicallyVisible(
		arg: Arg,
		info: ControlInfo,
		showAdvanced: Boolean,
		showOnlySpecified: Boolean,
		search: RowSearch?,
	): Boolean {
		if (!isEligibleByCondition(arg)) {
			return false
		}
		if (search != null) {
			return arg.fullId in search.hits || arg.fullId in search.context
		}
		if (isHiddenByFilters(arg, info, showAdvanced, showOnlySpecified)) {
			return false
		}
		return true
	}

	private fun hasVisibleRowsInTab(showAdvanced: Boolean, showOnlySpecified: Boolean, search: RowSearch?): Boolean =
		tabControlInfos.any { info ->
			isRowLogicallyVisible(
				info.control.arg,
				info,
				showAdvanced,
				showOnlySpecified,
				search,
			)
		}

	/** True when this tab shows at least one row under the current filters and search. */
	fun hasVisibleRows(): Boolean {
		val showOnlySpecified = showOnlySpecified()
		return hasVisibleRowsInTab(showAdvanced(), showOnlySpecified, rowSearch(showOnlySpecified))
	}

	/** True when at least one non-implicit row can show given current condition values. */
	fun hasConditionEligibleRows(): Boolean =
		tabControlInfos.any { info ->
			isEligibleByCondition(info.control.arg)
		}

	private fun isEligibleByCondition(arg: Arg): Boolean {
		if (!class2dMergeResourcesVisible(arg)) {
			return false
		}
		val condition = arg.condition
			?: return true
		return condition.met(arg.groupId)
	}

	/**
	 * On 2D classification, Merge resources apply only for VDAM with more than one
	 * particle split. Blocks that do not offer that split count are unchanged.
	 * Reads the live controls so this does not depend on the arg condition being
	 * present in the schema the server sent.
	 */
	private fun class2dMergeResourcesVisible(arg: Arg): Boolean {
		if (arg.groupId != "slurm" || ResourcesArgSection.fromArgName(arg.name) != ResourcesArgSection.MERGE) {
			return true
		}
		val splitControl = controls[class2dNrSplitFullId]?.control ?: return true
		val optimizerControl = controls[class2dOptimizerFullId]?.control
		val algorithm = (optimizerControl?.argValue as? ArgValue.VEnum)?.value
			?: optimizerControl?.getValueAsString()?.takeIf { it.isNotEmpty() }
		if (algorithm != "vdam") {
			return false
		}
		val splits = (splitControl.argValue as? ArgValue.VInt)?.value?.toInt()
			?: splitControl.getValueAsString()?.substringBefore('.')?.toIntOrNull()
			?: 1
		return splits > 1
	}

	private fun isHiddenByFilters(
		arg: Arg,
		info: ControlInfo,
		showAdvanced: Boolean,
		showOnlySpecified: Boolean,
	): Boolean {
		if (arg.advanced && !showAdvanced) {
			return true
		}
		// Non-default only keeps required rows, which still need a value
		if (showOnlySpecified && info.icon.state == ArgIcon.State.Default) {
			return true
		}
		return false
	}

	private fun updateFilteredEmptyMessage(showAdvanced: Boolean, showOnlySpecified: Boolean, search: RowSearch?) {
		// while searching, tabs without a match leave the strip and the form says when nothing matches
		if (search != null || hasVisibleRowsInTab(showAdvanced, showOnlySpecified, null)) {
			filteredEmptyMessage.visible = false
			return
		}

		val hiddenByFilters = tabControlInfos.any { info ->
			val arg = info.control.arg
			if (!isEligibleByCondition(arg)) {
				return@any false
			}
			isHiddenByFilters(arg, info, showAdvanced, showOnlySpecified)
		}

		if (!hiddenByFilters) {
			filteredEmptyMessage.visible = false
			return
		}

		filteredEmptyText.content = filteredEmptyMessageText(showAdvanced, showOnlySpecified)
		filteredEmptyMessage.visible = true
	}

	private fun filteredEmptyMessageText(showAdvanced: Boolean, showOnlySpecified: Boolean): String =
		when {
			showOnlySpecified && !showAdvanced ->
				"No non-default parameters match the current filters. Turn off Non-default only or enable Advanced options."
			showOnlySpecified ->
				"All parameters are set to their default values. Turn off Non-default only to show them."
			else ->
				"All parameters in this group are advanced. Enable Advanced options to show them."
		}

	private fun ArgCondition.met(ownerGroupId: String): Boolean {

		// A cross-tab condition names an argument the block may not offer at all, which means the
		// condition doesn't apply here. A same-tab condition naming a missing argument is a config
		// error, so keep hiding the row.
		val targetFullId = targetFullId(ownerGroupId)
		// a switch this block hides, such as the session-only "Denoise tomograms": always show the rows
		if (isSkippedIn(blockId, this@ArgsInputs.values.args.arg(targetFullId))) {
			return true
		}
		val parentControl = controls[targetFullId]
		if (parentControl == null) {
			if (targetFullId !in externalConditionArgFullIds) {
				return groupId != null
			}
			// edited on another tab of this form: use the stored value
			// (inside this extension, plain `values` is the condition's accepted values)
			val argValues = this@ArgsInputs.values
			val externalArg = argValues.args.arg(targetFullId)
				?: return groupId != null
			return externalConditionValue(argValues, externalArg) in values
				&& (externalArg.condition?.met(externalArg.groupId) ?: true)
		}

		val parentArg = parentControl.control.arg

		val parentValue = parentControl.control.getValueAsString()
			?: ""

		var met = parentValue in values

		if (parentArg.condition != null) {
			// the parent's own condition resolves against the parent's tab, not ours
			met = met && parentArg.condition.met(parentArg.groupId)
		}

		return met
	}
}


/**
 * One word of a parameter search, in lower case and without leading dashes.
 * [idLike] when the word looks like an id or a flag, so it is matched against those too.
 */
data class ArgSearchTerm(val text: String, val idLike: Boolean)

/**
 * The words of a parameter search, split on white space. A word with `_` or `.`, or typed with
 * a leading `-`, looks like an id or flag (`ctf_min_res`, `ctf.min_res`, `-ctf_min_res`).
 * Other words match only what the form shows, since ids are not shown: `mode` should not find
 * "Input type" through its id `detect_milo_mode`.
 */
internal fun parseArgSearchTerms(query: String?): List<ArgSearchTerm> =
	(query ?: "")
		.lowercase()
		.split(Regex("\\s+"))
		.mapNotNull { word ->
			val text = word.trimStart('-')
			if (text.isEmpty()) {
				null
			} else {
				ArgSearchTerm(text, idLike = word.startsWith('-') || '_' in text || '.' in text)
			}
		}

/** What the parameter search matches for one arg, in lower case. */
internal class ArgSearchText(
	/** The names and description the form shows. */
	val shown: String,
	/** Ids and flags, matched only by id-like words. */
	val ids: String,
) {
	fun matches(term: ArgSearchTerm): Boolean =
		term.text in shown || (term.idLike && term.text in ids)
}

internal fun argSearchText(arg: Arg, displayName: String = arg.name): ArgSearchText =
	ArgSearchText(
		shown = listOf(displayName, arg.name, arg.description).joinToString("\n").lowercase(),
		ids = listOfNotNull(
			arg.fullId,
			"${arg.groupId}.${arg.argId}",
			arg.relionFlag,
		).joinToString("\n").lowercase(),
	)


/**
 * Stored (or default) value of an arg with no control in the form, formatted the way the
 * arg's control would report it from getValueAsString, for matching against conditions.
 */
internal fun externalConditionValue(values: ArgValues, arg: Arg): String =
	when (val value = values[arg] ?: arg.default?.value) {
		null -> ""
		is Double -> if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
		else -> value.toString()
	}
