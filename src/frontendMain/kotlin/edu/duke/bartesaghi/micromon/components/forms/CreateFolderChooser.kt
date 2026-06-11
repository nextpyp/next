package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.Paths
import io.kvision.core.onEvent
import io.kvision.form.StringFormControl
import io.kvision.form.text.Text


class CreateFolderChooser(
	name: String? = null,
	value: String? = null,
	private val splitLayout: Boolean = false,
): BaseFormInput(name, classes = setOf("create-folder-chooser")) {

	val locationPicker = FilesystemPicker.Single(
		target = FilesystemPicker.Target.Folders,
	)

	val locationControl = FilesystemPicker.Single.Control(
		locationPicker,
		label = if (splitLayout) null else "Parent",
	)

	val folderNameText = Text(
		label = if (splitLayout) null else "Name",
	)

	private var path: String? = value

	init {

		if (!splitLayout) {
			add(locationControl)
			add(folderNameText)
		}

		// wire up events
		locationPicker.onEvent {
			change = {
				if (!parsing) {
					assemble()
				}
			}
		}
		folderNameText.onEvent {
			input = {
				if (!parsing) {
					assemble()
				}
			}
		}

		// apply the intial value
		parse()
	}

	private var parsing = false

	private fun assemble() {

		path = null

		val parent = locationControl.value
			?: return
		val name = folderNameText.value
			?.takeIf { it.isNotBlank() }
			?: return

		path = Paths.join(parent, name)

		// notify listeners
		sendChangeEvent(value)
	}

	private fun parse() {
		parsing = true
		try {

			folderNameText.value = null
			locationControl.value = null

			val path = path
				?: return
			val (parent, name) = Paths.pop(path)
			parent
				?: return

			locationControl.value = parent
			folderNameText.value = name

		} finally {
			parsing = false
		}
	}

	var value: String?
		get() = path
		set(value) {
			path = value
			parse()
		}

	/** Set only the folder name (last path component), keeping the current parent. */
	fun setFolderName(name: String?) {
		parsing = true
		try {
			folderNameText.value = name
			assemble()
		} finally {
			parsing = false
		}
	}

	override var enabled: Boolean = true
		set(value) {
			field = value
			locationControl.disabled = !value
			folderNameText.disabled = !value
		}

	override fun blur() = folderNameText.blur()
	override fun focus() = folderNameText.focus()


	class Control(override val input: CreateFolderChooser, label: String? = null) : BaseFormControl<CreateFolderChooser>(label), StringFormControl {

		override val labelReferent get() = input

		override var value: String?
			get() = input.value
			set(value) { input.value = value }

		// make no-op implementations for stuff we don't care about
		override fun subscribe(observer: (String?) -> Unit): () -> Unit = {}

		init {
			forwardChangeEventsFrom(input)
		}
	}

	fun control(label: String? = null) =
		Control(this, label)
}
