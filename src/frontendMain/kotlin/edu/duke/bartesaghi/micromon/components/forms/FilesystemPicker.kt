package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.pyp.Arg
import edu.duke.bartesaghi.micromon.services.FileBrowserType
import io.kvision.form.StringFormControl
import io.kvision.html.Button
import io.kvision.html.span


open class FilesystemPicker(
	val target: Target,
	defaultPaths: List<String> = emptyList(),
	name: String? = null,
	private val initialFolder: String? = null,
	/** applies a filter to filenames, only used for target=Files, ignored otherwise */
	private val filenameGlob: String? = null,
	/** controls which file browser types the glob will be applied to */
	private val globTypes: Set<FileBrowserType> = FileBrowser.PickFile.DEFAULT_GLOB_TYPES,
	private val showRemoveButton: Boolean = true
) : BaseFormInput(name, classes = setOf("filesystem-picker")) {

	companion object {
		const val AUTO_LABEL = "Parent's output (auto)"
		const val AUTO_TITLE = "Use the parent's output (auto)"
	}

	enum class Target {
		Files,
		Folders,
		FilesGlob,
		FoldersGlob
	}

	var paths: List<String> = defaultPaths
		set(value) {

			// exit early if there's no actual change
			if (field == value) {
				return
			}

			// apply the change
			field = value
			update()

			// notify listeners
			sendChangeEvent(value)
		}

	/** When set, the search button opens this instead of the plain file browser. */
	var customChoose: (() -> Unit)? = null

	/** Names the kind of value (eg the arg id): an empty picker starts where the last one of this kind was chosen. */
	var memoryKey: String? = null

	/** Shown for "auto" in place of [AUTO_LABEL] and [AUTO_TITLE]. */
	var autoLabel: String = AUTO_LABEL
	var autoTitle: String = AUTO_TITLE

	/** A friendlier name for a chosen path (eg the block it belongs to), or null to show the path. */
	var pathLabel: ((String) -> String?)? = null

	/** Folders an empty picker with no initial folder starts in, best first, asked for on each click. */
	var startFolders: () -> List<String> = { emptyList() }

	/** The value the browser starts from: "auto" names no file, so it starts as if empty. */
	private fun chosenPath(): String? =
		paths.firstOrNull()?.takeIf { it != Arg.AUTO }

	private val chooseButton =
		Button(
			text = "",
			icon = "fas fa-search"
		).apply {
			title = "Choose a new value"
		}
		.onClick {
			customChoose?.let {
				it()
				return@onClick
			}
			browse()
		}

	/** Opens the plain file browser for this picker's target. */
	fun browse() {
			// map the picker target to a file browser task
			when (target) {

				Target.Files -> {
					val task = FileBrowser.PickFile(chosenPath(), filenameGlob, globTypes)
					FileBrowser(task, memoryKey, startFolders()).launch(initialFolder) {
						paths = task.file
							?.let { listOf(it) }
							?: emptyList()
					}
				}

				Target.Folders -> {
					val task = FileBrowser.PickFolder(chosenPath())
					FileBrowser(task, memoryKey, startFolders()).launch(initialFolder) {
						paths = task.folder
							?.let { listOf(it) }
							?: emptyList()
					}
				}

				Target.FilesGlob -> {
					val task = FileBrowser.PickFileGlob(chosenPath())
					FileBrowser(task, memoryKey, startFolders()).launch(initialFolder) {
						paths = task.glob
							?.let { listOf(it) }
							?: emptyList()
					}
				}

				Target.FoldersGlob -> {
					val task = FileBrowser.PickFolderGlob(chosenPath())
					FileBrowser(task, memoryKey, startFolders()).launch(initialFolder) {
						paths = task.glob
							?.let { listOf(it) }
							?: emptyList()
					}
				}
			}
	}

	/**
	 * Offers "Use the parent's output (auto)": the value "auto", which pyp resolves to the
	 * parent block's output at run time, shown by name rather than as a file (F9, issue 056).
	 */
	var allowAuto: Boolean = false
		set(value) {
			if (field == value) {
				return
			}
			field = value
			update()
		}

	private val autoButton = Button(
		text = "auto",
		icon = "fas fa-level-up-alt",
		classes = setOf("auto-button")
	).apply {
		title = autoTitle
	}.onClick {
		paths = listOf(Arg.AUTO)
	}

	private val removeButton = Button(
		text = "",
		icon = "fas fa-trash",
		disabled = true
	).apply {
		title = "Remove the selected value"
	}.onClick {
		paths = emptyList()
	}

	private fun update() {

		val picker = this
		val showRemove = showRemoveButton

		removeAll()

		// draw the controls
		if (showRemove) {
			add(removeButton)
		}
		add(chooseButton)
		if (picker.allowAuto) {
			autoButton.title = autoTitle
			add(autoButton)
		}
		span(classes = setOf("path")) {

			fun String.filename(): String =
				split('/').last()

			fun String.prefixFilename(): Pair<String,String> =
				split('/').let {
					when (it.size) {
						0 -> "" to ""
						1 -> "" to it[0]
						else -> it.subList(0, it.size - 1).joinToString("/") to "/" + it.last()
					}
				}

			if (picker.allowAuto && picker.paths == listOf(Arg.AUTO)) {
				if (showRemove && !picker.disabled) {
					picker.removeButton.enabled = true
				}
				span(picker.autoLabel, classes = setOf("path-prefix"))
				title = picker.autoTitle
			} else if (picker.paths.isNotEmpty()) {
				if (showRemove && !picker.disabled) {
					picker.removeButton.enabled = true
				}
				when (picker.target) {

					Target.Files -> {
						span(classes = setOf("path-prefix")) {
							content = picker.paths.joinToString(", ") { it.filename() }
						}
					}

					Target.Folders -> {
						span(classes = setOf("path-prefix")) {
							content = picker.paths.joinToString(", ") { path -> picker.pathLabel?.invoke(path) ?: path }
						}
						if (picker.pathLabel != null) {
							title = picker.paths.joinToString(", ")
						}
					}

					Target.FilesGlob -> {
						picker.paths.firstOrNull()?.let {
							val (prefix, filename) = it.prefixFilename()
							span(prefix, classes = setOf("path-prefix"))
							span(filename)
						}
					}

					Target.FoldersGlob -> {
						picker.paths.firstOrNull()?.let {
							val (prefix, filename) = it.prefixFilename()
							span(prefix, classes = setOf("path-prefix"))
							span(filename)
						}
					}
				}
			} else {
				if (showRemove && !picker.disabled) {
					picker.removeButton.enabled = false
				}
				content = "(none)"
				addCssClass("empty")
			}
		}
	}

	init {
		update()
	}

	// route events and state to the button
	override var enabled: Boolean
		get() = chooseButton.enabled
		set(value) {
			if (showRemoveButton) {
				removeButton.enabled = value
			}
			chooseButton.enabled = value
			autoButton.enabled = value
		}
	override fun blur() {
		if (showRemoveButton) {
			removeButton.blur()
		}
		chooseButton.blur()
	}
	override fun focus() = chooseButton.focus()


	open class Control(override val input: FilesystemPicker, label: String? = null) : BaseFormControl<FilesystemPicker>(label) {

		override val labelReferent get() = input.chooseButton

		override fun getValue(): List<String> =
			input.paths

		/** NOTE: this toString() transformation is not generally reversible, since linux paths can contain just about any character */
		override fun getValueAsString(): String =
			input.paths.joinToString(" ")

		override fun setValue(v: Any?) {
			input.paths = when (v) {
				is List<*> -> {
					v.map { item ->
						item as? String
							?: throw IllegalArgumentException("value not a string: ${item?.let { it::class.simpleName }}")
					}
				}
				else -> emptyList()
			}
		}

		init {
			forwardChangeEventsFrom(input)
		}
	}


	/**
	 * A wrapper around FilesystemPicker that whose value functions use String instead of List<String>
	 */
	open class Single(
		target: Target,
		name: String? = null,
		initialFolder: String? = null,
		filenameGlob: String? = null,
		globTypes: Set<FileBrowserType> = FileBrowser.PickFile.DEFAULT_GLOB_TYPES,
		showRemoveButton: Boolean = true
	) : BaseFormInput(name, classes = setOf("filesystem-picker-single")) {

		private val picker = FilesystemPicker(
			target,
			name = name,
			initialFolder = initialFolder,
			filenameGlob = filenameGlob,
			globTypes = globTypes,
			showRemoveButton = showRemoveButton
		)

		init {
			add(picker)
			forwardChangeEventsFrom(picker)
		}

		var value: String?
			get() = picker.paths.firstOrNull()
			set(value) {
				picker.paths = if (value != null) {
					listOf(value)
				} else {
					emptyList()
				}
			}

		override var enabled
			get() = picker.enabled
			set(value) { picker.enabled = value }

		override fun blur() = picker.blur()
		override fun focus() = picker.focus()

		/** See [FilesystemPicker.allowAuto]. */
		var allowAuto: Boolean
			get() = picker.allowAuto
			set(value) { picker.allowAuto = value }

		fun installChooser(block: () -> Unit) {
			picker.customChoose = block
		}

		/** See [FilesystemPicker.memoryKey]. */
		var memoryKey: String?
			get() = picker.memoryKey
			set(value) { picker.memoryKey = value }

		/** See [FilesystemPicker.startFolders]. */
		var startFolders: () -> List<String>
			get() = picker.startFolders
			set(value) { picker.startFolders = value }


		open class Control(override val input: Single, label: String? = null) : BaseFormControl<Single>(label), StringFormControl {

			override val labelReferent get() = input.picker.chooseButton

			override var value: String?
				get() = input.value
				set(value) { input.value = value }

			// make no-op implementations for stuff we don't care about
			override fun subscribe(observer: (String?) -> Unit): () -> Unit = {}

			init {
				forwardChangeEventsFrom(input)
			}
		}
	}
}
