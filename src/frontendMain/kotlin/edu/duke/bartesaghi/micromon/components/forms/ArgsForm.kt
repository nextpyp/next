package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.Paths
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.batch
import edu.duke.bartesaghi.micromon.components.ToggleSwitch
import edu.duke.bartesaghi.micromon.components.ArgsFormTabValidation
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
import io.kvision.form.*
import io.kvision.html.*
import io.kvision.panel.tabPanel
import js.getHTMLElement
import kotlinx.browser.window
import org.w3c.dom.HTMLElement


private const val class2dOptimizerFullId = "relion_classify_optimize_optimizer"
private const val class2dNrSplitFullId = "relion_classify_optimize_nr_split"
private val class2dMergeResourceSources = setOf(class2dOptimizerFullId, class2dNrSplitFullId)

class ArgsForm(
	val args: Args,
	val outNodes: List<Node> = emptyList(),
	val enabled: Boolean = true,
	val blockId: String? = null,
	val extraTabs: List<ExtraTab> = emptyList(),
	/** Extra UI prepended/appended inside a parameter group tab (by [GroupTabExtra.groupId]). */
	val groupTabExtras: List<GroupTabExtra> = emptyList(),
	val excludeArgFullIds: Set<String> = emptySet(),
	val resourcesSectionMode: ResourcesSectionMode = ResourcesSectionMode.Block,
	/** This block's directory. Continue from here browses `relion/` here, and is disabled when null. */
	val currentJobDir: String? = null,
) : StringFormControl, Div(classes = setOf("args-form")) {

	var onValuesChange: (() -> Unit)? = null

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

		private val tabs = HashMap<String?, ArgsInputs>()
		private var tabsPanel: TabPanel? = null
		private var tabCount = 0
		private var resourcesTabIndexes: List<Int> = emptyList()
		private val parameterTabInfos = ArrayList<ArgsFormParameterTabInfo>()

		fun activeTabIndex(): Int? =
			tabsPanel?.activeIndex?.takeIf { it >= 0 }

		fun showTabIndex(index: Int) {
			val panel = tabsPanel ?: return
			if (index < 0 || index >= tabCount) {
				return
			}
			panel.activeIndex = index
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
			refreshConditionallyEmptyTabs()
		}

		/**
		 * Hide parameter-group tabs whose every row is inactive due to conditions
		 * (e.g. Frame alignment when movie.no_frames is true). Filter toggles alone
		 * do not hide tabs.
		 */
		private fun refreshConditionallyEmptyTabs() {
			val panel = tabsPanel ?: return
			val root = panel.getHTMLElement() ?: return
			var activeHidden = false
			val active = panel.activeIndex

			for (info in parameterTabInfos) {
				val tab = tabs[info.groupId] ?: continue
				val item = root.querySelector("ul.nav-tabs > li:nth-child(${info.tabIndex + 1})") as? HTMLElement
					?: continue
				val show = tab.hasConditionEligibleRows()
				item.style.display = if (show) "" else "none"
				if (!show && info.tabIndex == active) {
					activeHidden = true
				}
			}

			if (activeHidden) {
				val firstVisible = parameterTabInfos.firstOrNull { info ->
					val item = root.querySelector("ul.nav-tabs > li:nth-child(${info.tabIndex + 1})") as? HTMLElement
						?: return@firstOrNull false
					item.style.display != "none"
				}
				if (firstVisible != null) {
					panel.activeIndex = firstVisible.tabIndex
				} else {
					// Fall back to any non-parameter tab (extras) still visible.
					for (i in 0 until tabCount) {
						val item = root.querySelector("ul.nav-tabs > li:nth-child(${i + 1})") as? HTMLElement
							?: continue
						if (item.style.display != "none") {
							panel.activeIndex = i
							break
						}
					}
				}
			}
		}

		fun areRequiredArgsSpecified(): Boolean =
			controls.none { it.control.arg.isActiveRequired() && it.control.isDefault() }

		fun missingRequiredArgNames(): List<String> =
			controls
				.filter { it.control.arg.isActiveRequired() && it.control.isDefault() }
				.map { it.control.arg.name }

		private fun Arg.isActiveRequired(): Boolean {
			if (!required) {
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
			val parentControl = controls[condition.targetFullId(groupId)]
				?: return condition.groupId != null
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
				excludeArgFullIds = form.excludeArgFullIds,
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
				me.div(classes = setOf("args-form-options")) {
					me.addOption(this, "Advanced options", me.advancedToggle)
					me.addOption(this, "Non-default only", me.specifiedToggle)
				}
			}

			val useTabPanel = me.form.args.groups.isNotEmpty() || me.form.extraTabs.isNotEmpty()

			if (useTabPanel) {
				val resourcesTabIndexes = mutableListOf<Int>()
				var nextTabIndex = 0

				fun trackTab(
					name: String,
					groupId: String?,
					groupArgs: List<Arg>?,
					extraTab: ExtraTab? = null,
				) {
					if (isResourcesTab(name, groupId, groupArgs)) {
						resourcesTabIndexes.add(nextTabIndex)
					}
					extraTab?.tabIndex = nextTabIndex
					if (!groupArgs.isNullOrEmpty()) {
						parameterTabInfos.add(ArgsFormParameterTabInfo(nextTabIndex, groupId, groupArgs))
					}
					nextTabIndex++
				}

				val tabsPanel = me.tabPanel(classes = setOf("tabs", "tabs-nested")) {
					for (tab in me.form.extraTabs.filter { it.position == ExtraTab.Position.Before }) {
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
						}
					} else if (me.form.args.args.isNotEmpty()) {
						val sectionize = isResourcesTab("Parameters", null, me.form.args.args)
						val tab = me.makeArgsInputs(me.form.args.args, sectionizeResources = sectionize)
						me.tabs[null] = tab
						trackTab("Parameters", null, me.form.args.args)
						addArgsFormTab("Parameters", tab)
					}

					for (tab in me.form.extraTabs.filter { it.position == ExtraTab.Position.After }) {
						trackTab(tab.name, null, null, tab)
						addArgsFormTab(tab.name, tab.elem)
					}
				}
				me.tabsPanel = tabsPanel
				me.tabCount = nextTabIndex
				me.resourcesTabIndexes = resourcesTabIndexes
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
		val initer: Container.() -> Unit,
	) {
		val elem = Div(classes = classes).apply(initer)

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
) {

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
			if (control.arg.required) {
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
	val excludeArgFullIds: Set<String> = emptySet(),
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
						ArgInputFile(
							arg,
							when {
								stackInput -> "*.mrcs|*.star"
								mapInput -> "*.mrc"
								arg.fullId == "image_handler_input" -> "*.mrc|*.mrcs|*.star"
								else -> "*.mrc"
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

			val info = ControlInfo(control, icon, row)
			controls[arg] = info
			if (implicit) {
				continue
			}
			tabControlInfos.add(info)
			sectionHeaders.lastOrNull()?.members?.add(info)
			treeContainerStack.parentForDepth(depth).add(row)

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

		batch {
			for (info in tabControlInfos) {
				val visible = isRowLogicallyVisible(
					info.control.arg,
					info,
					showAdvanced,
					showOnlySpecified,
				)
				info.setRowVisible(visible, animate)
			}

			for (sectionHeader in sectionHeaders) {
				val anyVisible = sectionHeader.members.any { info ->
					isRowLogicallyVisible(
						info.control.arg,
						info,
						showAdvanced,
						showOnlySpecified,
					)
				}
				if (anyVisible) {
					sectionHeader.header.removeCssClass("args-form-section-header-hidden")
				} else {
					sectionHeader.header.addCssClass("args-form-section-header-hidden")
				}
			}
		}

		updateFilteredEmptyMessage(showAdvanced, showOnlySpecified)
	}

	private fun isRowLogicallyVisible(
		arg: Arg,
		info: ControlInfo,
		showAdvanced: Boolean,
		showOnlySpecified: Boolean,
	): Boolean {
		if (!isEligibleByCondition(arg)) {
			return false
		}
		if (isHiddenByFilters(arg, info, showAdvanced, showOnlySpecified)) {
			return false
		}
		return true
	}

	private fun hasVisibleRowsInTab(showAdvanced: Boolean, showOnlySpecified: Boolean): Boolean =
		tabControlInfos.any { info ->
			isRowLogicallyVisible(
				info.control.arg,
				info,
				showAdvanced,
				showOnlySpecified,
			)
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
		if (showOnlySpecified && info.icon.state != ArgIcon.State.Specified) {
			return true
		}
		return false
	}

	private fun updateFilteredEmptyMessage(showAdvanced: Boolean, showOnlySpecified: Boolean) {
		if (hasVisibleRowsInTab(showAdvanced, showOnlySpecified)) {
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
		val parentControl = controls[targetFullId(ownerGroupId)]
			?: return groupId != null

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
