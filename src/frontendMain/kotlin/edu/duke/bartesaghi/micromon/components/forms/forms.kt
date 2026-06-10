package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.IconStyled
import edu.duke.bartesaghi.micromon.components.BlockStatus
import edu.duke.bartesaghi.micromon.services.JobArgs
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
import io.kvision.html.Icon
import io.kvision.html.Link
import io.kvision.html.div
import io.kvision.modal.Modal
import js.awaitHTMLElement
import js.getHTMLElement
import kotlinx.browser.document
import kotlinx.coroutines.delay
import org.w3c.dom.*
import org.w3c.dom.events.MouseEvent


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


fun <T:Any> T.trackChanges(form: FormPanel<T>, mapper: ArgsMapper<T>) {

	val args = mapper.toForm(this)

	for ((key, control) in form.form.fields) {

		// save the key in the control name so we can find it later without the form
		control.name = key

		// initially populate the changed icons
		control.updateChanged(args)

		// hook events to keep the icons up to date
		(control.input as Widget).onEvent {
			change = { control.updateChanged(args) }
		}
		(control as? ArgsForm)?.onValuesChange = { control.updateChanged(args) }
	}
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
	for (control in form.fields.values) {
		control.updateChanged(args)
	}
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

fun <T:Any> FormPanel<T>.canSubmit(extraValid: ExtraCanSubmit = { true }): Boolean {
	if (!extraValid()) {
		return false
	}
	for (control in form.fields.values) {
		if (control is ArgsForm && !control.areRequiredArgsSpecified()) {
			return false
		}
	}
	return true
}

fun FormPanel<*>.hasChanges(): Boolean =
	form.fields.values.any { it.isChanged }

private val formActionRefreshers = HashMap<FormPanel<*>, MutableList<() -> Unit>>()

private fun registerFormActionRefresher(form: FormPanel<*>, refresh: () -> Unit) {
	formActionRefreshers.getOrPut(form) { mutableListOf() }.add(refresh)
}

private fun refreshFormActions(form: FormPanel<*>) {
	formActionRefreshers[form]?.forEach { it() }
}

private fun saveAndRunBlockedByUpToDate(form: FormPanel<*>): Boolean {
	val node = BlockArgsForm.currentNode ?: return false
	return BlockStatus.isUpToDate(node) && !form.hasChanges()
}

fun <T:Any> Modal.addSaveButton(
	form: FormPanel<T>,
	mapper: ArgsMapper<T>,
	onDone: (T) -> Unit
) {
	addButton(saveActionButton(form, mapper, onDone = { data, _ -> onDone(data) }, runAfterSave = false) {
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
	mapper: ArgsMapper<T> = ArgsMapper.nop()
) {

	// init the form with the newest args, if needed
	val newestArgs = args?.newest()?.args
	if (newestArgs != null) {
		form.setData(mapper.toForm(newestArgs))
	}

	// track changes against the finished args, if any
	args?.finished?.trackChanges(this, mapper)
}

/**
 * a button to reset the form to the finished state, if needed
 */
private fun <T:Any> resetButton(
	form: FormPanel<T>,
	args: JobArgs<T>?,
	mapper: ArgsMapper<T>
): Button =
	Button("Reset", classes = setOf("reset-button")).apply {
		title = "Set the form to match the values used at the last run of this job, erasing any current changes."
		val finishedArgs = args?.finished
		if (finishedArgs != null) {
			onClick {
				form.setDataUpdateChanged(mapper.toForm(finishedArgs))
			}
		} else {
			enabled = false
			title += " (Disabled since there are no previous values to restore)"
		}
	}

private fun formControlsFingerprint(form: FormPanel<*>): String =
	form.form.fields.entries
		.sortedBy { it.key }
		.joinToString("\u0000") { (key, control) -> "$key=${control.getValue()}" }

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
	fun update() {
		val isBlocked = blocked()
		val valid = if (requireValidForm) {
			form.canSubmit(extraValid)
		} else {
			extraValid()
		}
		button.enabled = valid && !isBlocked
		button.title = if (isBlocked) blockedTitle else enabledTitle
	}
	update()
	for (control in form.form.fields.values) {
		(control.input as? Widget)?.onEvent {
			change = { update() }
			input = { update() }
		}
		(control as? ArgsForm)?.let { argsForm ->
			val prev = argsForm.onValuesChange
			argsForm.onValuesChange = {
				prev?.invoke()
				update()
			}
		}
	}
	for (register in validityWatchers) {
		register { update() }
	}
	registerFormActionRefresher(form, ::update)
	return { update() }
}

private fun <T:Any> wireSaveEnabled(
	form: FormPanel<T>,
	button: Button,
	extraValid: ExtraCanSubmit,
	validityWatchers: List<ValidityWatcher>,
): () -> Unit {
	val baseline = formControlsFingerprint(form)
	return wireFormActionButtonEnabled(
		form,
		button,
		extraValid,
		validityWatchers,
		blocked = { formControlsFingerprint(form) == baseline },
		enabledTitle = "Save changes",
		blockedTitle = "No changes to save",
		requireValidForm = false,
	)
}

private fun <T:Any> wireSaveAndRunEnabled(
	form: FormPanel<T>,
	button: Button,
	extraValid: ExtraCanSubmit,
	validityWatchers: List<ValidityWatcher>,
): () -> Unit =
	wireFormActionButtonEnabled(
		form,
		button,
		extraValid,
		validityWatchers,
		blocked = { saveAndRunBlockedByUpToDate(form) },
		enabledTitle = "Save changes and run this block immediately",
		blockedTitle = "Block is already up to date",
	)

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
					if (form.validate() && extraValid()) {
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
					}
				} finally {
					updateEnabled()
				}
			}
		}
	}
	updateEnabled = if (runAfterSave) {
		wireSaveAndRunEnabled(form, button, extraValid, validityWatchers)
	} else {
		wireSaveEnabled(form, button, extraValid, validityWatchers)
	}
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
fun copyStringToClipboard(text: String): Boolean {

	val body = document.body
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

	body.appendChild(textarea)
	return try {
		textarea.focus()
		textarea.select()
		textarea.setSelectionRange(0, text.length)
		document.execCommand("copy")
	} catch (t: Throwable) {
		false
	} finally {
		body.removeChild(textarea)
	}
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
