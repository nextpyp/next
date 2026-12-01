package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.canWrite
import edu.duke.bartesaghi.micromon.confirmAction
import edu.duke.bartesaghi.micromon.IconStyled
import edu.duke.bartesaghi.micromon.components.BlockRunState
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.diagram.nodes.runProjectJob
import edu.duke.bartesaghi.micromon.services.JobArgs
import edu.duke.bartesaghi.micromon.services.ProjectData
import edu.duke.bartesaghi.micromon.services.jobArgs
import js.getHTMLElementOrThrow
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.core.onEvent
import io.kvision.dropdown.DropDown
import io.kvision.form.FormControl
import io.kvision.form.FormInput
import io.kvision.form.FormPanel
import io.kvision.form.select.SelectInput
import io.kvision.form.text.Text
import io.kvision.form.text.TextInput
import io.kvision.html.Button
import io.kvision.html.ButtonStyle
import io.kvision.html.Icon
import io.kvision.html.Link
import io.kvision.html.Span
import io.kvision.html.div
import io.kvision.html.span
import io.kvision.modal.Modal
import io.kvision.toast.Toast
import js.awaitHTMLElement
import js.getHTMLElement
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import org.w3c.dom.*
import org.w3c.dom.events.MouseEvent
import kotlin.js.Promise


/** for the love of all that is holy, give me button control using positive terms instead of negative terms!! */
var Button.enabled: Boolean
	get() = !disabled
	set(value) { disabled = !value }

fun Button.enableClickIf(condition: Boolean, handler: Button.(MouseEvent) -> Unit): Button {
	enabled = condition
	if (condition) {
		onClick(handler)
	}
	return this
}


var DropDown.enabled: Boolean
	get() = !disabled
	set(value) { disabled = !value }


var Link.enabled: Boolean
	get() = !hasCssClass("disabled")
	set(value) {
		if (value) {
			removeCssClass("disabled")
		} else {
			addCssClass("disabled")
		}
	}

fun Link.enableClickIf(condition: Boolean, handler: Link.(MouseEvent) -> Unit) {
	enabled = condition
	if (condition) {
		onClick(handler)
	}
}


enum class FormIcon(val icon: String, val className: String, val title: String) {

	Changed("fas fa-asterisk", "icon-changed", "This value is different from the previous one");

	companion object {
		fun from(icon: Icon): FormIcon? =
			values()
				.find { it.icon == icon.icon }
	}
}

/**
 * Shows icons in the form label
 */
var FormControl.icons: List<FormIcon>
	get() = flabel.getChildren()
		.filterIsInstance<Icon>()
		.mapNotNull { FormIcon.from(it) }
	set(icons) {
		flabel.removeAll()
		for (icon in icons) {
			flabel.add(IconStyled(icon.icon, classes = setOf(icon.className)).apply {
				title = icon.title
			})
		}
	}


var FormControl.isChanged: Boolean
	get() = FormIcon.Changed in icons
	set(value) {
		if (value) {
			if (FormIcon.Changed !in icons) {
				icons += listOf(FormIcon.Changed)
			}
		} else {
			if (FormIcon.Changed in icons) {
				icons -= FormIcon.Changed
			}
		}
	}


private val formFinishedBaselines = HashMap<FormPanel<*>, Any>()
private val formSaveBaselines = HashMap<FormPanel<*>, String>()
private val formFieldChangeListeners = HashMap<FormPanel<*>, MutableList<() -> Unit>>()

private fun FormPanel<*>.notifyFormFieldChange() {
	refreshFormActions(this)
	formFieldChangeListeners[this]?.forEach { it() }
}

private fun FormPanel<*>.onFieldChange(listener: () -> Unit) {
	formFieldChangeListeners.getOrPut(this) { mutableListOf() }.add(listener)
}

private fun FormPanel<*>.refreshChangedIndicatorsAgainstFinished() {
	val baseline = formFinishedBaselines[this] ?: return
	for (control in form.fields.values) {
		control.isChanged = control.getValue() != baseline.asDynamic()[control.key]
	}
}

fun <T:Any> T.trackChanges(form: FormPanel<T>, mapper: ArgsMapper<T>) {

	val args = mapper.toForm(this)
	formFinishedBaselines[form] = args

	for ((key, control) in form.form.fields) {

		// save the key in the control name so we can find it later without the form
		control.name = key

		// initially populate the changed icons
		control.updateChanged(args)

		// hook events to keep the icons up to date
		(control.input as Widget).onEvent {
			change = {
				control.updateChanged(args)
				form.notifyFormFieldChange()
			}
		}
		(control as? ArgsForm)?.onValuesChange = {
			control.updateChanged(args)
			form.notifyFormFieldChange()
		}
	}
}

/** Which stored args to compare against and restore on Reset. */
enum class ArgsChangeBaseline {
	/** Args from the last job run (processing blocks). */
	Finished,
	/** Last saved settings (`newest` args; sessions and similar). */
	Saved,
}

/** Re-baseline change indicators to the form's current values. */
fun <T:Any> FormPanel<T>.trackChangesAgainstCurrent(mapper: ArgsMapper<T> = ArgsMapper.nop()) {
	mapper.fromForm(getData()).trackChanges(this, mapper)
}

val FormControl.key: String
	get() = name ?: throw IllegalStateException("form control \"${flabel.content}\" has not been initialized to track changes")

fun <T:Any> FormControl.updateChanged(args: T) {
	// `T` are data classes where the property names are the form keys,
	// so the arg values can be accessed in the plain js object by the form key
	isChanged = getValue() != args.asDynamic()[key]
}


/**
 * Calls the button's onclick event handlers
 */
fun Button.click() {
	val elem = getHTMLElementOrThrow() as HTMLButtonElement
	elem.click()
}


/**
 * Captures the browser's form submit event and re-routes it to the given button
 */
fun <T:Any> FormPanel<T>.setSubmitButton(button: Button) {
	onEvent {
		submit = {

			// don't run the browser's submit handler
			it.preventDefault()

			button.click()
		}
	}
}


/**
 * sets the form data, but also updates the form change indicators,
 * since setting form values programatically (rather than by user actions) doesn't trigger change events
 */
fun <T:Any> FormPanel<T>.setDataUpdateChanged(args: T) {
	setData(args)
	refreshChangedIndicatorsAgainstFinished()
	refreshFormActions(this)
}


/**
 * Sometimes the arguments need to be mapped to something else
 * to workaround limitations in the UI.
 */
class ArgsMapper<T:Any>(
	val toForm: (T) -> T,
	val fromForm: (T) -> T
) {
	companion object {

		/** returns a mapper that makes no changes */
		fun <T:Any> nop(): ArgsMapper<T> =
			ArgsMapper(
				toForm = { it },
				fromForm = { it }
			)
	}
}


typealias FormOnDone<T> = suspend (T, runAfterSave: Boolean) -> Unit

typealias ExtraCanSubmit = () -> Boolean

typealias ValidityWatcher = ((() -> Unit) -> Unit)

fun <T:Any> FormPanel<T>.canSubmit(extraValid: ExtraCanSubmit = { true }): Boolean =
	submitProblems(extraValid).isEmpty()

/**
 * Why the form can't be submitted yet, in words for the user, or empty when it can.
 * Missing required fields are named; [extraValid] has no words of its own, so it points
 * at the highlighted tab.
 */
fun <T:Any> FormPanel<T>.submitProblems(extraValid: ExtraCanSubmit = { true }): List<String> {
	val problems = ArrayList<String>()
	val argsForms = form.fields.values.filterIsInstance<ArgsForm>()
	val missing = argsForms
		.flatMap { it.missingRequiredArgNames() }
		.distinct()
	if (missing.isNotEmpty()) {
		problems.add("Missing: ${missing.joinToString(", ")}")
	}
	problems.addAll(argsForms.flatMap { it.extraProblems() })
	if (!extraValid()) {
		problems.add("Check the inputs on the highlighted tab")
	}
	return problems
}

/** The first [submitProblems] entry, with a count of the others, for a button title or label. */
fun List<String>.firstProblemText(): String? =
	when (size) {
		0 -> null
		1 -> first()
		else -> "${first()} (+${size - 1} more)"
	}

/**
 * Shows why Run is off in the Parameters tab's footer, left of its buttons, where there is
 * room for it; null clears it. The block-page bar has none: with the Jobs panel open, text
 * next to Run pushed the actions over the Parameters / View / Notes tabs (issue 096).
 * The Run button's title carries the same text, which is all the View tab shows.
 */
private fun setRunReason(reason: String?) {
	val label = BlockArgsForm.inlineRunReason
		?: return
	if (label.content != reason) {
		label.content = reason
		label.title = reason
	}
}

/**
 * Required fields a block's saved values leave empty, by job id, with the values they were
 * checked against, for the Run button while the Parameters form isn't loaded.
 */
private val savedMissingRequired = HashMap<String, Pair<String?, List<String>>>()
private val savedMissingRequiredChecking = HashSet<String>()

/**
 * The names [Node.missingRequiredArgs] finds in the block's saved values, or null while
 * they are being checked (the button refreshes when the check ends).
 */
private fun savedMissingRequiredNames(node: Node): List<String>? {
	val values = node.newestArgValues()
	val cached = savedMissingRequired[node.jobId]
	if (cached != null && cached.first == values) {
		return cached.second
	}
	if (savedMissingRequiredChecking.add(node.jobId)) {
		AppScope.launch {
			val names = try {
				node.missingRequiredArgs().map { it.name }.distinct()
			} catch (t: Throwable) {
				// a schema that won't load isn't the block's fault: leave Run as it was
				console.warn("failed to check required arguments for block ${node.jobId}", t)
				emptyList()
			}
			savedMissingRequired[node.jobId] = values to names
			savedMissingRequiredChecking.remove(node.jobId)
			syncBlockPageRunButton()
		}
	}
	return null
}

fun refreshArgIcon(icon: ArgIcon, isSpecified: Boolean, required: Boolean = true) {
	icon.state = when {
		isSpecified -> ArgIcon.State.Specified
		required -> ArgIcon.State.Required
		else -> ArgIcon.State.Default
	}
}

/** Highlight an ArgsForm extra tab when [hasMissingRequired] is true. */
fun wireExtraTabValidation(
	argsForm: ArgsForm,
	extraTab: ArgsForm.ExtraTab,
	hasMissingRequired: () -> Boolean,
	vararg refreshOnChange: Widget,
) {
	extraTab.hasMissingRequired = hasMissingRequired
	val refresh = { argsForm.refreshParameterTabValidationStyles() }
	for (widget in refreshOnChange) {
		widget.onEvent {
			change = { refresh() }
			input = { refresh() }
		}
	}
	refresh()
}

/** Highlight the Sources tab and refresh when raw-data path inputs change. */
fun wireSourcesTabValidation(
	argsForm: ArgsForm,
	sourcesTab: ArgsForm.ExtraTab,
	dataPathsInput: DataPathsInput,
	onChange: (() -> Unit)? = null,
) {
	sourcesTab.hasMissingRequired = { !dataPathsInput.isValid }
	val prev = dataPathsInput.onChange
	dataPathsInput.onChange = {
		prev?.invoke()
		onChange?.invoke()
		argsForm.refreshParameterTabValidationStyles()
	}
	argsForm.refreshParameterTabValidationStyles()
}

/** Validates the form for save/submit and alerts the user about missing required fields. */
fun <T : Any> FormPanel<T>.prepareForSave(extraValid: ExtraCanSubmit = { true }): Boolean {
	val valid = validate() && extraValid()
	val canSubmit = canSubmit(extraValid)
	if (valid && canSubmit) {
		return true
	}

	val missing = mutableListOf<String>()
	for (control in form.fields.values) {
		when (control) {
			is ArgsForm -> missing.addAll(control.missingRequiredArgNames())
			else -> {
				if (control.invalidFeedback.visible) {
					val label = control.flabel.content?.takeIf { it.isNotBlank() } ?: control.key
					missing.add(label)
				}
			}
		}
	}

	val otherProblems = form.fields.values.filterIsInstance<ArgsForm>().flatMap { it.extraProblems() }
	if (missing.isNotEmpty()) {
		Toast.error("Missing required parameters:\n${missing.distinct().joinToString("\n")}")
	} else if (otherProblems.isNotEmpty()) {
		Toast.error(otherProblems.joinToString("\n"))
	} else {
		Toast.error("Please fill in all required fields before saving")
	}
	return false
}

fun FormPanel<*>.hasChanges(): Boolean =
	form.fields.values.any { it.isChanged }

private fun <T : Any> FormPanel<T>.hasChangesFromFinishedBaseline(): Boolean {
	if (this !in formFinishedBaselines) {
		return hasChanges()
	}
	// Use change indicators rather than getData() equality; ArgsForm/mapper forms can
	// compare unequal even when values match (e.g. Calculate reconstruction filter mapping).
	return form.fields.values.any { it.isChanged }
}

private val formActionRefreshers = HashMap<FormPanel<*>, MutableList<() -> Unit>>()

private fun registerFormActionRefresher(form: FormPanel<*>, refresh: () -> Unit) {
	formActionRefreshers.getOrPut(form) { mutableListOf() }.add(refresh)
}

private fun refreshFormActions(form: FormPanel<*>) {
	formActionRefreshers[form]?.forEach { it() }
	BlockArgsForm.refreshBlockRunnableBarButtons?.invoke()
}

/** Refresh inline Parameters footer buttons, Run, and block-bar runnable controls. */
fun refreshInlineBlockFormActions() {
	val form = BlockArgsForm.currentInlineForm
	if (form != null) {
		refreshFormActions(form)
	} else {
		syncBlockPageRunButton()
		BlockArgsForm.refreshBlockRunnableBarButtons?.invoke()
	}
}


/** After the block is up to date, treat current parameter values as matching the last run. */
fun syncInlineFinishedBaselineFromCurrentForm() {
	val form = BlockArgsForm.currentInlineForm ?: return
	@Suppress("UNCHECKED_CAST")
	val data = (form as FormPanel<Any>).getData()
	formFinishedBaselines[form] = data
	for (control in form.form.fields.values) {
		control.isChanged = false
	}
}

internal fun clearInlineFormActionState(form: FormPanel<*>?) {
	if (form == null) {
		return
	}
	formActionRefreshers.remove(form)
	formFieldChangeListeners.remove(form)
	inlineAutoSaveStates.remove(form)?.cancel()
	inlineFormSaveContexts.remove(form)
	inlineFormSyncJobs.remove(form)?.cancel()
}

/** Inline form for [node], if the block page is showing that block's parameters. */
internal fun inlineFormFor(node: Node): FormPanel<*>? =
	BlockArgsForm.currentInlineForm.takeIf { BlockArgsForm.currentNode?.jobId == node.jobId }

/** True when Run should be enabled for this block (server state + optional inline form). */
internal fun isInlineRunnable(
	node: Node?,
	form: FormPanel<*>? = node?.let(::inlineFormFor),
): Boolean {
	if (node == null) {
		return false
	}
	if (BlockRunState.isRunningOrWaiting(node)) {
		return false
	}
	if (node.baseJob.common.stale) {
		return true
	}
	// Wipe / unrun / pending next args on the server — runnable even when the inline form
	// still matches the last-run baseline (parameters unchanged, output data was cleared).
	if (node.baseJob.isChanged()) {
		return true
	}
	if (form != null && form in formFinishedBaselines) {
		return form.hasChangesFromFinishedBaseline()
	}
	return false
}

private const val BLOCK_PAGE_RUN_BTN_STOP_CLASS = "block-page-run-btn-stop"

/**
 * Keep the block-page Run/Stop chip visible and up to date when Parameters is not owning it.
 * (When an inline form is registered, that form's Run button stays mounted instead.)
 */
internal fun syncBlockPageRunButton() {
	val host = BlockArgsForm.runButtonHost ?: return
	if (BlockArgsForm.currentInlineForm != null) {
		return
	}
	val refresh = BlockArgsForm.refreshRunButtonHost
	if (refresh != null) {
		refresh()
		host.visible = true
		return
	}
	var button = host.getChildren().firstOrNull() as? Button
	if (button == null) {
		button = createStandaloneBlockPageRunButton()
		host.removeAll()
		host.add(button)
	} else {
		updateBlockPageRunButton(button, form = null)
	}
	host.visible = true
}

internal fun updateBlockPageRunButton(
	button: Button,
	form: FormPanel<*>?,
	extraValid: ExtraCanSubmit = { true },
) {
	val node = BlockArgsForm.currentNode
	val stopping = node?.let { BlockArgsForm.isRunStoppingForBlock?.invoke(it.jobId) } == true

	if (node != null && BlockRunState.isRunningOrWaiting(node)) {
		button.text = if (stopping) "Stopping…" else "Stop"
		button.icon = "fas fa-stop"
		button.addCssClass(BLOCK_PAGE_RUN_BTN_STOP_CLASS)
		button.enabled = node.project.canWrite()
		setRunReason(null)
		button.title = if (stopping) {
			"Click to send the stop signal again"
		} else {
			"Stop this block and any blocks waiting on it"
		}
		return
	}

	button.text = "Run"
	button.icon = "fas fa-play"
	button.removeCssClass(BLOCK_PAGE_RUN_BTN_STOP_CLASS)

	if (form != null) {
		val blocked = isInlineRunBlocked(node, form)
		val problem = form.submitProblems(extraValid).firstProblemText()
		button.enabled = problem == null && !blocked
		button.title = when {
			blocked -> "Block is already up to date"
			problem != null -> problem
			else -> "Run this block with the current parameters"
		}
		// a late refresh of a form that is no longer shown (e.g. a file listing that returns
		// after switching blocks) must not write its reason into the new block's footer
		if (form === BlockArgsForm.currentInlineForm) {
			setRunReason(problem.takeIf { !blocked })
		}
	} else {
		val blocked = isInlineRunBlocked(node, form = null)
		val loading = BlockArgsForm.refreshRunButtonHost != null
		val canWrite = node?.project?.canWrite() == true
		// no form here (View tab), so check the saved values the way the graph's badge does
		val missing = if (node != null && !loading && !blocked) savedMissingRequiredNames(node) else emptyList()
		val problem = missing
			?.takeIf { it.isNotEmpty() }
			?.let { "Missing: ${it.joinToString(", ")}" }
		button.enabled = node != null && canWrite && !blocked && !loading && missing != null && problem == null
		button.title = when {
			loading || node == null -> "Loading parameters..."
			blocked -> "Block is already up to date"
			missing == null -> "Checking required parameters..."
			problem != null -> problem
			else -> "Run this block with the current parameters"
		}
		// the footer belongs to a Parameters form that isn't open: the title says it here
		setRunReason(null)
	}
}

internal fun createStandaloneBlockPageRunButton(): Button =
	Button("Run", icon = "fas fa-play", classes = setOf("block-action-btn", "block-page-run-btn")).apply {
		onEvent { mousedown = { it.stopPropagation() } }
		onClick {
			it.stopPropagation()
			val node = BlockArgsForm.currentNode ?: return@onClick
			if (BlockRunState.isRunningOrWaiting(node)) {
				BlockArgsForm.onStopRunningBlock?.invoke(node.jobId)
				refreshInlineBlockFormActions()
				return@onClick
			}
			if (!node.project.canWrite() || isInlineRunBlocked(node, form = null)) {
				return@onClick
			}
			disabled = true
			AppScope.launch {
				try {
					runProjectJob(node.project, node.jobId)
				} finally {
					refreshInlineBlockFormActions()
				}
			}
		}
	}

/** True when Run should stay disabled (block up to date and parameters match the last run). */
internal fun isInlineRunBlocked(
	node: Node? = BlockArgsForm.currentNode,
	form: FormPanel<*>? = node?.let(::inlineFormFor),
): Boolean = !isInlineRunnable(node, form)

private fun saveAndRunBlockedByUpToDate(form: FormPanel<*>): Boolean {
	val node = BlockArgsForm.currentNode ?: return true
	return !isInlineRunnable(node, form)
}

/** Enablement for block-page kebab items that depend on write access and run state. */
data class BlockBarActionState(
	val canRename: Boolean,
	val canMakeRunnable: Boolean,
	val canMarkUpToDate: Boolean,
	val canMutate: Boolean,
)

fun blockBarActionState(project: ProjectData, node: Node): BlockBarActionState {
	val canWrite = project.canWrite()
	val running = BlockRunState.isRunningOrWaiting(node)
	val form = inlineFormFor(node)
	val runnable = isInlineRunnable(node, form)
	return BlockBarActionState(
		canRename = canWrite,
		canMakeRunnable = canWrite && !running && !runnable,
		canMarkUpToDate = canWrite && !running && runnable,
		canMutate = canWrite && !running && !node.isTransferring(),
	)
}

/** Keep block page status bar actions aligned with block run state. */
fun wireBlockBarRunnableButtons(
	project: ProjectData,
	node: Node,
	makeRunnable: Button,
	markUpToDate: Button,
	onMakeRunnable: () -> Unit,
	onMarkUpToDate: () -> Unit,
	deleteFiles: Button? = null,
	onDeleteFiles: (() -> Unit)? = null,
	deleteBlock: Button? = null,
	onDelete: (() -> Unit)? = null,
) {
	val deleteFilesTitle = "Delete files and data produced by this block, but keep the block configuration"
	val deleteBlockTitle = "Delete this block"
	val runningTitle = "Disabled while this block is running"
	val copyingTitle = "Can't change this block while it is being copied"

	fun update() {
		val canWrite = project.canWrite()
		val running = BlockRunState.isRunningOrWaiting(node)
		val copying = node.isTransferring()
		val form = inlineFormFor(node)
		val runnable = isInlineRunnable(node, form)
		val canMakeRunnable = !running && !runnable
		val canMarkUpToDate = !running && runnable
		makeRunnable.enabled = canWrite && canMakeRunnable
		makeRunnable.title = when {
			running -> runningTitle
			canMakeRunnable -> "Make this block runnable"
			else -> "Disabled while this block can be run"
		}
		markUpToDate.enabled = canWrite && canMarkUpToDate
		markUpToDate.title = when {
			running -> runningTitle
			canMarkUpToDate -> "Mark this block as up to date"
			else -> "Disabled while this block is already up to date"
		}
		deleteFiles?.enabled = canWrite && !running && !copying
		deleteFiles?.title = when {
			copying -> copyingTitle
			running -> runningTitle
			else -> deleteFilesTitle
		}
		deleteBlock?.enabled = canWrite && !running && !copying
		deleteBlock?.title = when {
			copying -> copyingTitle
			running -> runningTitle
			else -> deleteBlockTitle
		}
	}
	makeRunnable.onClick {
		if (makeRunnable.enabled) {
			onMakeRunnable()
		}
	}
	markUpToDate.onClick {
		if (markUpToDate.enabled) {
			onMarkUpToDate()
		}
	}
	deleteFiles?.onClick {
		if (deleteFiles.enabled) {
			onDeleteFiles?.invoke()
		}
	}
	deleteBlock?.onClick {
		if (deleteBlock.enabled) {
			onDelete?.invoke()
		}
	}
	BlockArgsForm.refreshBlockRunnableBarButtons = ::update
	update()
}

fun <T:Any> Modal.addSaveButton(
	form: FormPanel<T>,
	mapper: ArgsMapper<T>,
	onDone: (T) -> Unit
) {
	addButton(saveActionButton(
		form,
		mapper,
		onDone = { data, _ -> onDone(data) },
		runAfterSave = false,
		requireChanges = false,
	) {
		hide()
	})
}

fun <T:Any> Modal.addSaveButton(
	form: FormPanel<T>,
	onDone: (T) -> Unit
) =
	addSaveButton(form, ArgsMapper.nop(), onDone)

fun <T:Any> Modal.addSaveResetButtons(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	mapper: ArgsMapper<T>,
	saveAndRun: Boolean = false,
	extraValid: ExtraCanSubmit = { true },
	validityWatchers: List<ValidityWatcher> = emptyList(),
	onDone: FormOnDone<T>
) {
	addButton(resetButton(form, args, mapper))
	addButton(saveActionButton(form, mapper, onDone, runAfterSave = false, extraValid = extraValid) { hide() })
	if (saveAndRun) {
		addButton(saveActionButton(form, mapper, onDone, runAfterSave = true, extraValid = extraValid, validityWatchers = validityWatchers) { hide() })
	}
}

fun <T:Any> Modal.addSaveResetButtons(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	saveAndRun: Boolean = false,
	extraValid: ExtraCanSubmit = { true },
	validityWatchers: List<ValidityWatcher> = emptyList(),
	onDone: FormOnDone<T>
) =
	addSaveResetButtons(form, args, ArgsMapper.nop(), saveAndRun, extraValid, validityWatchers, onDone)

fun <T:Any> Modal.addSaveResetButtons(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	mapper: ArgsMapper<T>,
	onDone: (T) -> Unit
) =
	addSaveResetButtons(form, args, mapper, saveAndRun = false, onDone = { data, _ -> onDone(data) })

fun <T:Any> Modal.addSaveResetButtons(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	onDone: (T) -> Unit
) =
	addSaveResetButtons(form, args, ArgsMapper.nop(), onDone)

fun <T:Any> BlockArgsFormHost.addSaveButton(
	form: FormPanel<T>,
	mapper: ArgsMapper<T>,
	onDone: (T) -> Unit
) {
	addButton(saveActionButton(form, mapper, onDone = { data, _ -> onDone(data) }, runAfterSave = false) { close() })
}

fun <T:Any> BlockArgsFormHost.addSaveButton(
	form: FormPanel<T>,
	onDone: (T) -> Unit
) =
	addSaveButton(form, ArgsMapper.nop(), onDone)

fun <T:Any> BlockArgsFormHost.addSaveResetButtons(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	mapper: ArgsMapper<T>,
	saveAndRun: Boolean = false,
	extraValid: ExtraCanSubmit = { true },
	validityWatchers: List<ValidityWatcher> = emptyList(),
	onDone: FormOnDone<T>
) {
	if (isInlineParameters) {
		formActionRefreshers.remove(form)
		formFieldChangeListeners.remove(form)
		BlockArgsForm.currentInlineForm = form
		wireInlineParametersAutoSave(form, args, mapper, onDone, extraValid, validityWatchers)
		addButton(inlineResetButton(form))
		addButton(lastRunButton(form, args, mapper))
		registerInlineParametersRun(form, mapper, onDone, extraValid, validityWatchers)
		wireInlineNodeRefresh(form, BlockArgsForm.currentNode)
		refreshFormActions(form)
		return
	}
	addButton(resetButton(form, args, mapper))
	addButton(saveActionButton(form, mapper, onDone, runAfterSave = false, extraValid = extraValid) { close() })
	if (saveAndRun) {
		addButton(saveActionButton(form, mapper, onDone, runAfterSave = true, extraValid = extraValid, validityWatchers = validityWatchers) { close() })
	}
}

fun <T:Any> BlockArgsFormHost.addSaveResetButtons(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	saveAndRun: Boolean = false,
	extraValid: ExtraCanSubmit = { true },
	validityWatchers: List<ValidityWatcher> = emptyList(),
	onDone: FormOnDone<T>
) =
	addSaveResetButtons(form, args, ArgsMapper.nop(), saveAndRun, extraValid, validityWatchers, onDone)

fun <T:Any> BlockArgsFormHost.addSaveResetButtons(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	mapper: ArgsMapper<T>,
	onDone: (T) -> Unit
) =
	addSaveResetButtons(form, args, mapper, saveAndRun = false, onDone = { data, _ -> onDone(data) })

fun <T:Any> BlockArgsFormHost.addSaveResetButtons(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	onDone: (T) -> Unit
) =
	addSaveResetButtons(form, args, ArgsMapper.nop(), onDone)

fun <T:Any> Container.addSaveResetButtons(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	mapper: ArgsMapper<T>,
	saveAndRun: Boolean = false,
	extraValid: ExtraCanSubmit = { true },
	validityWatchers: List<ValidityWatcher> = emptyList(),
	onDone: FormOnDone<T>
) {
	div(classes = setOf("buttons")) {
		add(resetButton(form, args, mapper))
		add(saveActionButton(form, mapper, onDone, runAfterSave = false, extraValid = extraValid))
		if (saveAndRun) {
			add(saveActionButton(form, mapper, onDone, runAfterSave = true, extraValid = extraValid, validityWatchers = validityWatchers))
		}
	}
}

fun <T:Any> Container.addSaveResetButtons(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	saveAndRun: Boolean = false,
	extraValid: ExtraCanSubmit = { true },
	validityWatchers: List<ValidityWatcher> = emptyList(),
	onDone: FormOnDone<T>
) =
	addSaveResetButtons(form, args, ArgsMapper.nop(), saveAndRun, extraValid, validityWatchers, onDone)

fun <T:Any> Container.addSaveResetButtons(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	mapper: ArgsMapper<T>,
	onDone: (T) -> Unit
) =
	addSaveResetButtons(form, args, mapper, saveAndRun = false, onDone = { data, _ -> onDone(data) })

fun <T:Any> Container.addSaveResetButtons(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	onDone: (T) -> Unit
) =
	addSaveResetButtons(form, args, ArgsMapper.nop(), onDone)

fun <T:Any> FormPanel<T>.addSaveResetButtons(
	args: JobArgs<T>?,
	mapper: ArgsMapper<T>,
	saveAndRun: Boolean = false,
	extraValid: ExtraCanSubmit = { true },
	validityWatchers: List<ValidityWatcher> = emptyList(),
	onDone: FormOnDone<T>
) =
	addSaveResetButtons(this, args, mapper, saveAndRun, extraValid, validityWatchers, onDone)

fun <T:Any> FormPanel<T>.addSaveResetButtons(
	args: JobArgs<T>?,
	onDone: (T) -> Unit
) =
	addSaveResetButtons(this, args, onDone = { data, _ -> onDone(data) })

fun <T:Any> FormPanel<T>.addSaveResetButtons(
	args: JobArgs<T>?,
	mapper: ArgsMapper<T>,
	onDone: (T) -> Unit
) =
	addSaveResetButtons(this, args, mapper, onDone = { data, _ -> onDone(data) })


/**
 * init the form with the newest args, if needed
 */
fun <T:Any> FormPanel<T>.init(
	args: JobArgs<T>?,
	mapper: ArgsMapper<T> = ArgsMapper.nop(),
	baseline: ArgsChangeBaseline = ArgsChangeBaseline.Finished,
) {

	// init the form with the newest args, if needed
	val newestArgs = args?.newest()?.args
	if (newestArgs != null) {
		form.setData(mapper.toForm(newestArgs))
	}

	val baselineArgs = when (baseline) {
		ArgsChangeBaseline.Finished -> args?.finished
		ArgsChangeBaseline.Saved -> newestArgs
	}
	if (baselineArgs != null) {
		baselineArgs.trackChanges(this, mapper)
	} else {
		formFinishedBaselines.remove(this)
	}
}

/** [init] with change tracking against last saved settings instead of last run. */
fun <T:Any> FormPanel<T>.initSaved(
	args: JobArgs<T>?,
	mapper: ArgsMapper<T> = ArgsMapper.nop(),
) =
	init(args, mapper, ArgsChangeBaseline.Saved)

fun <T:Any> Container.addSaveResetSettingsButtons(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	mapper: ArgsMapper<T> = ArgsMapper.nop(),
	extraValid: ExtraCanSubmit = { true },
	validityWatchers: List<ValidityWatcher> = emptyList(),
	showUnsaved: Boolean = false,
	onDone: FormOnDone<T>,
) {
	// like the table filters: say so while the form holds changes that are not saved yet
	val unsavedBadge = if (showUnsaved) {
		Span(classes = setOf("unsaved-badge", "settings-unsaved-badge")).apply {
			span(classes = setOf("unsaved-dot"))
			span("Unsaved changes")
			title = "These parameters are not saved yet: click Save to keep them"
			visible = false
		}.also { add(it) }
	} else {
		null
	}
	val updateUnsaved = {
		unsavedBadge?.visible = form.hasUnsavedChanges()
	}
	div(classes = setOf("buttons")) {
		add(inlineResetButton(form))
		add(lastRunButton(form, args, mapper))
		add(saveActionButton(
			form, mapper, onDone, runAfterSave = false, extraValid = extraValid, validityWatchers = validityWatchers,
			afterSave = updateUnsaved,
		))
	}
	if (unsavedBadge != null) {
		registerFormActionRefresher(form, updateUnsaved)
		wireFormFieldEvents(form, updateUnsaved, validityWatchers)
	}
	refreshFormActions(form)
}

fun <T:Any> Container.addSaveResetSettingsButtons(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	showUnsaved: Boolean = false,
	onDone: (T) -> Unit,
) =
	addSaveResetSettingsButtons(form, args, ArgsMapper.nop(), showUnsaved = showUnsaved, onDone = { data, _ -> onDone(data) })

/** True when the form's values differ from the ones last saved with its Save button. */
fun FormPanel<*>.hasUnsavedChanges(): Boolean {
	val baseline = formSaveBaselines[this] ?: return this in formUnsavedAfterFailure
	return formControlsFingerprint(this) != baseline
}

private val formUnsavedAfterFailure = HashSet<FormPanel<*>>()

/**
 * The save that the Save button started (asynchronously, in its onDone) failed:
 * show the form's values as unsaved again and let Save retry them.
 */
fun FormPanel<*>.markSaveFailed() {
	formSaveBaselines.remove(this)
	formUnsavedAfterFailure.add(this)
	refreshFormActions(this)
}

/**
 * a button to reset the form to the finished state, if needed
 */
private fun <T:Any> resetButton(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	mapper: ArgsMapper<T>,
	baseline: ArgsChangeBaseline = ArgsChangeBaseline.Finished,
): Button =
	Button("Reset", classes = setOf("reset-button")).apply {
		val (enabledTitle, disabledSuffix) = when (baseline) {
			ArgsChangeBaseline.Finished -> Pair(
				"Set the form to match the values used at the last run of this job, erasing any current changes.",
				" (Disabled since there are no previous values to restore)"
			)
			ArgsChangeBaseline.Saved -> Pair(
				"Discard unsaved changes and restore the last saved settings.",
				" (Disabled since there are no saved settings to restore)"
			)
		}
		title = enabledTitle
		val resetArgs = when (baseline) {
			ArgsChangeBaseline.Finished -> args?.finished
			ArgsChangeBaseline.Saved -> args?.newest()?.args
		}
		if (resetArgs != null) {
			onClick {
				form.setDataUpdateChanged(mapper.toForm(resetArgs))
			}
		} else if (baseline == ArgsChangeBaseline.Saved && form in formFinishedBaselines) {
			onClick {
				@Suppress("UNCHECKED_CAST")
				form.setDataUpdateChanged(formFinishedBaselines[form] as T)
			}
		} else {
			enabled = false
			title += disabledSuffix
		}
	}

private fun FormPanel<*>.areAtInlineResetDefaults(): Boolean {
	val argsForms = form.fields.values.filterIsInstance<ArgsForm>()
	if (argsForms.isEmpty()) {
		return true
	}
	return argsForms.all { it.areAtSchemaDefaults() }
}

private fun <T:Any> inlineResetButton(
	form: FormPanel<T>,
): Button {
	val argsForms = form.form.fields.values.filterIsInstance<ArgsForm>()
	val button = Button("Reset", classes = setOf("reset-button")).apply {
		if (argsForms.isNotEmpty()) {
			onClick {
				// a click meant to leave a field can land here: ask before wiping every edit (issue 170)
				confirmAction(
					caption = "Reset parameters?",
					question = "Reset all parameters of this block to their defaults? Your changes in this form will be lost.",
					confirmLabel = "Reset",
					confirmStyle = ButtonStyle.DANGER,
				) {
					form.suppressingInlineAutoSave {
						for (argsForm in argsForms) {
							argsForm.resetToDefaults()
						}
						form.refreshChangedIndicatorsAgainstFinished()
						refreshFormActions(form)
					}
				}
			}
		} else {
			enabled = false
			title = "Disabled since this form has no parameters to reset"
		}
	}
	if (argsForms.isNotEmpty()) {
		wireInlineResetEnabled(form, button)
	}
	return button
}

private fun wireInlineResetEnabled(
	form: FormPanel<*>,
	button: Button,
): () -> Unit =
	registerFormActionButtonEnabled(
		form,
		button,
		extraValid = { true },
		blocked = { form.areAtInlineResetDefaults() },
		enabledTitle = "Reset all parameters to their default values.",
		blockedTitle = "Parameters are already at their default values",
		requireValidForm = false,
	)

private fun <T:Any> lastRunButton(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	mapper: ArgsMapper<T>,
): Button {
	val finishedArgs = args?.finished
	val button = Button("Retrieve from last run", classes = setOf("last-run-button")).apply {
		if (finishedArgs != null) {
			onClick {
				form.suppressingInlineAutoSave {
					form.setDataUpdateChanged(mapper.toForm(finishedArgs))
				}
				maybeSyncInlineFormWhenMatchesFinished(form, immediate = true)
			}
		} else {
			enabled = false
			title = "Disabled since this block has not been run yet"
		}
	}
	if (finishedArgs != null) {
		wireLastRunEnabled(form, button)
	}
	return button
}

private fun <T:Any> wireLastRunEnabled(
	form: FormPanel<T>,
	button: Button,
): () -> Unit =
	registerFormActionButtonEnabled(
		form,
		button,
		extraValid = { true },
		blocked = { !form.hasChangesFromFinishedBaseline() },
		enabledTitle = "Set the form to match the values used at the last run of this job",
		blockedTitle = "Parameters already match the last run",
		requireValidForm = false,
	)

private fun <T : Any> wireInlineNodeRefresh(form: FormPanel<T>, node: Node?) {
	if (node == null) {
		return
	}
	val previous = node.onEdited
	node.onEdited = {
		previous?.invoke()
		if (BlockArgsForm.currentNode?.jobId == node.jobId) {
			BlockArgsForm.currentNode = node
		}
		refreshFormActions(form)
	}
}

private class InlineAutoSaveState {
	var saveJob: Job? = null
	var suppressCount = 0

	fun cancel() {
		saveJob?.cancel()
		saveJob = null
	}
}

private val inlineAutoSaveStates = HashMap<FormPanel<*>, InlineAutoSaveState>()

private class InlineFormSaveContext<T : Any>(
	val getArgs: () -> JobArgs<T>?,
	val mapper: ArgsMapper<T>,
	val onDone: FormOnDone<T>,
)

private val inlineFormSaveContexts = HashMap<FormPanel<*>, InlineFormSaveContext<*>>()
private val inlineFormSyncJobs = HashMap<FormPanel<*>, Job>()

private fun <T : Any> inlineFormGetArgs(fallbackArgs: JobArgs<T>?): JobArgs<T>? {
	@Suppress("UNCHECKED_CAST")
	return BlockArgsForm.currentNode?.baseJob?.jobArgs() as? JobArgs<T> ?: fallbackArgs
}

/** Clear pending next args on the server when the inline form matches the last run. */
private fun maybeSyncInlineFormWhenMatchesFinished(form: FormPanel<*>, immediate: Boolean = false) {
	if (!immediate) {
		return
	}
	@Suppress("UNCHECKED_CAST")
	val context = inlineFormSaveContexts[form] as? InlineFormSaveContext<Any> ?: return
	val args = context.getArgs() ?: return
	if (args.finished == null) {
		return
	}
	if (form !in formFinishedBaselines) {
		return
	}
	if (form.hasChangesFromFinishedBaseline()) {
		return
	}
	if (!args.hasNext()) {
		return
	}
	@Suppress("UNCHECKED_CAST")
	val data = context.mapper.fromForm((form as FormPanel<Any>).getData())
	if (args.diff(data) != JobArgs.Diff.DeleteNext) {
		return
	}

	inlineFormSyncJobs.remove(form)?.cancel()
	inlineAutoSaveStates[form]?.saveJob?.cancel()
	inlineFormSyncJobs[form] = AppScope.launch {
		try {
			context.onDone(data, false)
		} finally {
			inlineFormSyncJobs.remove(form)
			refreshFormActions(form)
		}
	}
}

fun cancelInlineParametersAutoSave() {
	for (state in inlineAutoSaveStates.values) {
		state.cancel()
	}
	inlineAutoSaveStates.clear()
}

private fun cancelPendingInlineAutoSave(form: FormPanel<*>) {
	inlineAutoSaveStates[form]?.saveJob?.cancel()
	inlineAutoSaveStates[form]?.saveJob = null
}

private fun <T:Any> FormPanel<T>.suppressingInlineAutoSave(block: () -> Unit) {
	val state = inlineAutoSaveStates[this]
	if (state == null) {
		block()
		return
	}
	state.suppressCount++
	try {
		block()
	} finally {
		state.suppressCount--
	}
}

private fun <T:Any> wireInlineParametersAutoSave(
	form: FormPanel<T>,
	fallbackArgs: JobArgs<T>?,
	mapper: ArgsMapper<T>,
	onDone: FormOnDone<T>,
	extraValid: ExtraCanSubmit,
	validityWatchers: List<ValidityWatcher>,
) {
	cancelInlineParametersAutoSave()
	if (fallbackArgs == null) {
		return
	}

	val getArgs = { inlineFormGetArgs(fallbackArgs) }
	inlineFormSaveContexts[form] = InlineFormSaveContext(getArgs, mapper, onDone)

	val state = InlineAutoSaveState()
	inlineAutoSaveStates[form] = state

	fun scheduleSave() {
		if (state.suppressCount > 0) {
			return
		}
		state.saveJob?.cancel()
		state.saveJob = AppScope.launch {
			delay(600)
			if (state.suppressCount > 0) {
				return@launch
			}
			if (!form.validate() || !extraValid()) {
				return@launch
			}
			val args = getArgs() ?: return@launch
			val data = mapper.fromForm(form.getData())
			val diff = args.diff(data)
			if (!diff.shouldSave) {
				return@launch
			}
			state.suppressCount++
			try {
				onDone(data, false)
			} finally {
				state.suppressCount--
				refreshFormActions(form)
			}
		}
	}

	form.onFieldChange { scheduleSave() }

	if (form !in formFinishedBaselines) {
		wireFormFieldEvents(form, ::scheduleSave, validityWatchers)
	} else {
		for (register in validityWatchers) {
			register { scheduleSave() }
		}
	}
}

private fun formControlsFingerprint(form: FormPanel<*>): String =
	form.form.fields.entries
		.sortedBy { it.key }
		.joinToString("\u0000") { (key, control) -> "$key=${control.getValue()}" }

private fun <T:Any> registerFormActionButtonEnabled(
	form: FormPanel<T>,
	button: Button,
	extraValid: ExtraCanSubmit,
	blocked: () -> Boolean,
	enabledTitle: String,
	blockedTitle: String,
	requireValidForm: Boolean = true,
	registerRefresher: Boolean = true,
): () -> Unit {
	fun update() {
		val isBlocked = blocked()
		val problem = if (requireValidForm) {
			form.submitProblems(extraValid).firstProblemText()
		} else {
			null
		}
		val valid = if (requireValidForm) {
			problem == null
		} else {
			extraValid()
		}
		button.enabled = valid && !isBlocked
		button.title = when {
			isBlocked -> blockedTitle
			problem != null -> problem
			else -> enabledTitle
		}
	}
	update()
	if (registerRefresher) {
		registerFormActionRefresher(form, ::update)
	}
	return ::update
}

private fun <T : Any> registerInlineRunButtonEnabled(
	form: FormPanel<T>,
	button: Button,
	extraValid: ExtraCanSubmit,
	validityWatchers: List<ValidityWatcher>,
): () -> Unit {
	val update = {
		updateBlockPageRunButton(button, form, extraValid)
	}
	registerFormActionRefresher(form, update)
	for (register in validityWatchers) {
		register(update)
	}
	update()
	return update
}

private fun wireFormFieldEvents(
	form: FormPanel<*>,
	onChange: () -> Unit,
	validityWatchers: List<ValidityWatcher> = emptyList(),
) {
	for (control in form.form.fields.values) {
		(control.input as? Widget)?.onEvent {
			change = { onChange() }
			input = { onChange() }
		}
		(control as? ArgsForm)?.let { argsForm ->
			val prev = argsForm.onValuesChange
			argsForm.onValuesChange = {
				prev?.invoke()
				onChange()
			}
		}
	}
	for (register in validityWatchers) {
		register(onChange)
	}
}

private fun <T:Any> wireFormActionButtonEnabled(
	form: FormPanel<T>,
	button: Button,
	extraValid: ExtraCanSubmit,
	validityWatchers: List<ValidityWatcher>,
	blocked: () -> Boolean,
	enabledTitle: String,
	blockedTitle: String,
	requireValidForm: Boolean = true,
): () -> Unit {
	val update = registerFormActionButtonEnabled(
		form,
		button,
		extraValid,
		blocked,
		enabledTitle,
		blockedTitle,
		requireValidForm,
	)
	wireFormFieldEvents(form, update, validityWatchers)
	return update
}

private fun <T:Any> wireSaveEnabled(
	form: FormPanel<T>,
	button: Button,
	extraValid: ExtraCanSubmit,
	validityWatchers: List<ValidityWatcher>,
): () -> Unit {
	formSaveBaselines[form] = formControlsFingerprint(form)
	return wireFormActionButtonEnabled(
		form,
		button,
		extraValid,
		validityWatchers,
		blocked = { formControlsFingerprint(form) == formSaveBaselines[form] },
		enabledTitle = "Save changes",
		blockedTitle = "No changes to save",
		requireValidForm = false,
	)
}

private fun <T:Any> wireSubmitEnabled(
	form: FormPanel<T>,
	button: Button,
	extraValid: ExtraCanSubmit,
	validityWatchers: List<ValidityWatcher>,
): () -> Unit {
	return wireFormActionButtonEnabled(
		form,
		button,
		extraValid,
		validityWatchers,
		blocked = { false },
		enabledTitle = "Save",
		blockedTitle = "",
	)
}

private fun <T:Any> wireSaveAndRunEnabled(
	form: FormPanel<T>,
	button: Button,
	extraValid: ExtraCanSubmit,
	validityWatchers: List<ValidityWatcher>,
	wireFieldEvents: Boolean = true,
): () -> Unit {
	val update = registerFormActionButtonEnabled(
		form,
		button,
		extraValid,
		blocked = { saveAndRunBlockedByUpToDate(form) },
		enabledTitle = "Save changes and run this block immediately",
		blockedTitle = "Block is already up to date",
	)
	if (wireFieldEvents) {
		wireFormFieldEvents(form, update, validityWatchers)
	}
	return update
}

fun <T:Any> registerInlineParametersRun(
	form: FormPanel<T>,
	mapper: ArgsMapper<T>,
	onDone: FormOnDone<T>,
	extraValid: ExtraCanSubmit = { true },
	validityWatchers: List<ValidityWatcher> = emptyList(),
) {
	val host = BlockArgsForm.runButtonHost ?: return
	BlockArgsForm.refreshRunButtonHost = null
	host.removeAll()
	// the button stays the host's first child, which other code looks up
	host.add(inlineRunActionButton(form, mapper, onDone, extraValid, validityWatchers))
	host.visible = true
	// the button's first refresh ran before it had a parent, so fill in the reason now
	refreshFormActions(form)
}

/**
 * A button to validate the form and pass the results onto a save function
 */
private fun <T:Any> saveActionButton(
	form: FormPanel<T>,
	mapper: ArgsMapper<T>,
	onDone: FormOnDone<T>,
	runAfterSave: Boolean,
	extraValid: ExtraCanSubmit = { true },
	validityWatchers: List<ValidityWatcher> = emptyList(),
	requireChanges: Boolean = true,
	afterSave: () -> Unit = {},
	onSuccess: () -> Unit = {}
): Button {
	lateinit var updateEnabled: () -> Unit
	val button = Button(
		if (runAfterSave) "Save and Run" else "Save"
	).apply {
		if (runAfterSave) {
			addCssClass("btn-primary")
		}
		onClick {
			disabled = true
			AppScope.launch {
				try {
					if (form.prepareForSave(extraValid)) {
						if (runAfterSave) {
							BlockArgsForm.pendingSaveAndRun = true
							BlockArgsForm.collapseJobsTreeOnNextRun = true
							if (BlockArgsForm.pendingCopyOperation || BlockArgsForm.editingCopiedBlockOnBlockPage) {
								BlockArgsForm.navigateToBlockLogsOnSaveAndRun = true
							}
						} else {
							BlockArgsForm.pendingCopyOperation = false
							BlockArgsForm.editingCopiedBlockOnBlockPage = false
						}
						onDone(mapper.fromForm(form.getData()), runAfterSave)
						onSuccess()
						if (requireChanges) {
							formSaveBaselines[form] = formControlsFingerprint(form)
							formUnsavedAfterFailure.remove(form)
						}
					}
				} finally {
					updateEnabled()
					afterSave()
				}
			}
		}
	}
	updateEnabled = when {
		runAfterSave -> wireSaveAndRunEnabled(form, button, extraValid, validityWatchers)
		requireChanges -> wireSaveEnabled(form, button, extraValid, validityWatchers)
		else -> wireSubmitEnabled(form, button, extraValid, validityWatchers)
	}
	return button
}

private fun <T:Any> inlineRunActionButton(
	form: FormPanel<T>,
	mapper: ArgsMapper<T>,
	onDone: FormOnDone<T>,
	extraValid: ExtraCanSubmit = { true },
	validityWatchers: List<ValidityWatcher> = emptyList(),
): Button {
	val button = Button("Run", icon = "fas fa-play", classes = setOf("block-action-btn", "block-page-run-btn")).apply {
		onEvent { mousedown = { it.stopPropagation() } }
		onClick {
			it.stopPropagation()
			val node = BlockArgsForm.currentNode
			if (node != null && BlockRunState.isRunningOrWaiting(node)) {
				BlockArgsForm.onStopRunningBlock?.invoke(node.jobId)
				refreshInlineBlockFormActions()
				return@onClick
			}
			disabled = true
			cancelPendingInlineAutoSave(form)
			AppScope.launch {
				try {
					if (form.prepareForSave(extraValid)) {
						BlockArgsForm.pendingSaveAndRun = true
						BlockArgsForm.collapseJobsTreeOnNextRun = true
						if (BlockArgsForm.pendingCopyOperation || BlockArgsForm.editingCopiedBlockOnBlockPage) {
							BlockArgsForm.navigateToBlockLogsOnSaveAndRun = true
						}
						onDone(mapper.fromForm(form.getData()), true)
					}
				} finally {
					refreshFormActions(form)
				}
			}
		}
	}
	registerInlineRunButtonEnabled(form, button, extraValid, validityWatchers)
	return button
}


/**
 * KVision doesn't make it easy to find the options currently loaded by a SelectRemote,
 * so look at the raw DOM to find the option elements
 */
fun SelectInput.findOptions(): List<HTMLOptionElement> =
	(getHTMLElement() as? HTMLSelectElement?)
		?.options
		?.asList()
		?.map { it as HTMLOptionElement }
		?: emptyList()

/**
 * get the raw DOM element corresponding to the selected value, if any
 */
val SelectInput.valueOption: HTMLOptionElement? get() =
	findOptions()
		.find { it.value == this.value }


fun TextInput.selectAll(): Boolean {

	val elem = getHTMLElement() as? HTMLInputElement
		?: return false

	elem.focus()
	elem.setSelectionRange(0, elem.value.length)
	return true
}

fun TextInput.copyToClipboard(): Boolean {
	if (!selectAll()) {
		return false
	}
	document.execCommand("copy")
	return true
}

/**
 * Copy an arbitrary string to the clipboard without requiring a visible input element.
 * Uses a transient, off-screen textarea so it works in browsers that don't allow
 * non-user-initiated writes to the async Clipboard API.
 */
fun copyStringToClipboard(text: String, within: HTMLElement? = null): Boolean {

	// Inside [within] when given one: a modal takes the focus back from anything outside itself,
	// and the copy is of whatever has the focus.
	val parent = within
		?: document.body
		?: return false

	val textarea = document.createElement("textarea") as HTMLTextAreaElement
	textarea.value = text
	// keep it out of view but still focusable / selectable
	textarea.style.position = "fixed"
	textarea.style.top = "0"
	textarea.style.left = "0"
	textarea.style.width = "1px"
	textarea.style.height = "1px"
	textarea.style.opacity = "0"
	textarea.setAttribute("readonly", "")

	parent.appendChild(textarea)
	return try {
		textarea.focus()
		textarea.select()
		textarea.setSelectionRange(0, text.length)
		document.execCommand("copy")
	} catch (t: Throwable) {
		false
	} finally {
		parent.removeChild(textarea)
	}
}

/**
 * Copy [text] to the clipboard, calling [onDone] with whether it worked.
 *
 * For text of any size, eg a whole log. Uses the async Clipboard API where the browser offers it,
 * which is only on a page served securely, and falls back to [copyStringToClipboard] everywhere else.
 * Must be called from a click handler either way, since both need the user's gesture.
 */
fun copyTextToClipboard(text: String, within: HTMLElement? = null, onDone: (Boolean) -> Unit) {

	val clipboard = window.navigator.asDynamic().clipboard
	if (clipboard != null && clipboard.writeText != null) {
		try {
			val promise: Promise<Unit> = clipboard.writeText(text)
			promise.then(
				{ onDone(true) },
				{ onDone(copyStringToClipboard(text, within)) },
			)
			return
		} catch (t: Throwable) {
			// fall through to the textarea
		}
	}

	onDone(copyStringToClipboard(text, within))
}

fun TextInput.onEnter(block: () -> Unit) {
	onEvent {
		keypress = { event ->
			if (event.key.lowercase() == "enter") {
				block()
				event.preventDefault()
			}
		}
	}
}

fun Text.onEnter(block: () -> Unit) =
	input.onEnter(block)


fun HTMLElement.isFocused(): Boolean =
	document.activeElement === this


/**
 * Sigh ... tragically, KVision's usual AbstractTextInput.focus() function doesn't seem to work in some cases.
 * So this function uses the lower-level DOM APIs directly, and waits as long as needed for the effect to actually happen.
 */
fun FormInput.focusASAP() {
	AppScope.launch {

		// wait for the element to hit the real DOM
		val elem = awaitHTMLElement()

		while (true) {
			elem.focus()
			if (elem.isFocused()) {
				break
			}
			delay(200)
		}
	}
}


fun Modal.focusASAP(input: FormInput) {

	// disable KVision's default tab index for the modal itself,
	// since that will interfere with focusing the actual form control
	tabindex = null

	// then focus the actual element as soon as it's available
	input.focusASAP()
}


fun Modal.focusASAP(control: FormControl) =
	focusASAP(control.input)
