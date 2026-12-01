package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Component
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.form.text.TextInput
import io.kvision.html.*
import io.kvision.modal.Modal
import io.kvision.remote.ServiceException
import js.getHTMLElement
import js.getHTMLElementOrThrow
import kotlinx.browser.document
import kotlinx.browser.localStorage
import kotlinx.dom.addClass
import kotlinx.dom.removeClass
import kotlinx.html.dom.create
import kotlinx.html.js.div
import kotlinx.html.span
import org.w3c.dom.HTMLDivElement
import org.w3c.dom.HTMLInputElement


open class FileBrowser(
	val task: Task,
	/**
	 * Names the kind of field being browsed for (eg an arg id). The folder the browser was
	 * showing when the user chose something is remembered under this key, and a later browser
	 * with the same key and no value or initial folder starts there.
	 */
	val memoryKey: String? = null,
	/**
	 * Folders to start in when there is no value and no initial folder, best first.
	 * The first that loads is shown; the remembered folder comes after these; the root list last.
	 */
	val startFolders: List<String> = emptyList()
) {

	sealed interface Task

	data class PickFile(
		var file: String? = null,
		val filenameGlob: String? = null,
		val globTypes: Set<FileBrowserType> = DEFAULT_GLOB_TYPES,
		/** hide entries whose name starts with "." (eg the staging folders an export leaves next to its archive) */
		val hideDotEntries: Boolean = false
	) : Task {

		companion object {
			val DEFAULT_GLOB_TYPES = setOf(FileBrowserType.File)
		}
	}

	data class PickFolder(
		var folder: String? = null,
		/** list folders (and links, which may point to one) only, no files */
		val foldersOnly: Boolean = false,
		/** hide entries whose name starts with "." (eg an export's staging folders) */
		val hideDotEntries: Boolean = false
	) : Task

	data class PickFileGlob(
		var glob: String? = null
	) : Task

	data class PickFolderGlob(
		var glob: String? = null
	) : Task

	interface FileEntryFilter {
		fun filter(type: FileBrowserType, name: String): Boolean
	}

	private abstract inner class UI(
		val win: Container,
		val init: FileBrowserInit,
		val callback: () -> Unit
	) {

		/** a pre-defined (rather than UI-created) filter */
		open val fileEntryFilter: FileEntryFilter? = null

		// make the popup window
		val location = TextInput(classes = setOf("file-browser-location-text"))
		val content = Div(classes = setOf("file-browser-content"))
		val metadata = Div(classes = setOf("file-browser-metadata"))
		val controls = Div(classes = setOf("file-browser-controls"))

		val rootButton = Button(
			"",
			icon = "fas fa-warehouse"
		).apply {
			title = "Go to the root folder"
		}

		val homeButton = Button(
			"",
			icon = "fas fa-house-user"
		).apply {
			title = "Go to your home folder"
		}

		val upButton = Button(
			"",
			icon = "fas fa-level-up-alt",
			classes = setOf("up-button")
		).apply {
			title = "Go up to the containing folder"
		}

		val goButton = Button(
			"",
			icon = "fas fa-location-arrow",
			classes = setOf("go-button")
		).apply {
			title = "Navigate to the specified destination"
		}

		val okButton = Button(
			text = when (task) {
				is PickFile -> "Choose File"
				is PickFolder -> "Choose Folder"
				is PickFileGlob -> "Choose File Pattern"
				is PickFolderGlob -> "Choose Folder Pattern"
			}
		)

		var currentFolder: Folder? = null
			private set

		var onFolder: ((Folder) -> Unit)? = null

		/** Shows what the clicked image file holds. Only when picking files: there is nothing to show of a folder. */
		val preview: FilePreviewPane? =
			if (task is PickFile || task is PickFileGlob) {
				FilePreviewPane()
			} else {
				null
			}

		/** the entry whose preview is showing */
		var previewed: EntryElement? = null
			private set

		private var lastClicked: EntryElement? = null

		init {

			// The file list is appended directly to content. KVision drops that node when a
			// tab is hidden and later renders the div empty, so put the list back on insert.
			content.addAfterInsertHook { vnode ->
				val folder = currentFolder ?: return@addAfterInsertHook
				val parent = vnode.elm as? HTMLDivElement ?: return@addAfterInsertHook
				if (folder.elem.parentElement !== parent) {
					parent.appendChild(folder.elem)
				}
			}

			// build the layout
			win.div(classes = setOf("file-browser")) {
				div(classes = setOf("file-browser-location")) {
					add(this@UI.rootButton)
					add(this@UI.homeButton)
					add(this@UI.upButton)
					add(this@UI.location)
					add(this@UI.goButton)
				}
				div(classes = setOf("file-browser-main")) {
					add(this@UI.content)
					this@UI.preview?.let { add(it) }
				}
				div(classes = setOf("file-browser-bottom")) {
					add(this@UI.metadata)
					div(classes = setOf("file-browser-spacer"))
					add(this@UI.controls)
				}
			}
			val modal = win as? Modal
			if (modal != null) {
				modal.addButton(okButton)
			} else {
				okButton.addCssClass("file-browser-ok")
				controls.add(okButton)
			}

			// init state
			upButton.enabled = false
			okButton.enabled = false

			// wire up events
			rootButton.onClick {
				loadRoot()
			}
			homeButton.onClick {
				loadFolder(init.homeDir())
			}
			upButton.onClick {
				loadUp()
			}
			okButton.onClick {
				commitSelection()
				// remember where this kind of field was browsed, for the next empty one
				val key = memoryKey
				val path = currentFolder?.path
				if (key != null && path != null) {
					LastFolders.set(key, path)
				}
				callback()
				(win as? Modal)?.hide()
			}
			content.onClick {
				currentFolder?.let {
					loadMetadata(it, null)
				}
				clearPreview()
				// a link still resolving is no longer the one wanted
				lastClicked = null
				onEmptyClick(currentFolder)
			}
			location.onEnter {
				navigate()
			}
			goButton.onClick {
				navigate()
			}
		}

		fun locationPath(): String? {
			// read straight from the DOM: kvision's cached value can lag behind an
			// edit that never fired a change event, eg pasting and then clicking a button
			val raw = (location.getHTMLElement() as? HTMLInputElement)?.value
				?: location.value
			return raw
				?.trim()
				?.takeIf { it.isNotEmpty() }
		}

		open fun navigate() {
			val path = locationPath() ?: return
			loadFolder(path)
		}

		fun loadRoot() {
			AppScope.launch {

				// build the data model for this folder
				val folder = Folder(this@UI, null)
				folder.addAll(init.dataDirs)

				show(folder)
			}
		}

		/**
		 * Where to start with no value and no initial folder: the first of [startFolders] and the
		 * remembered folder that loads, else the root list as before.
		 */
		fun loadStart() {

			val candidates = (startFolders + listOfNotNull(memoryKey?.let { LastFolders.get(it) }))
				.filter { it.startsWith("/") }
				.distinct()
			if (candidates.isEmpty()) {
				loadRoot()
				return
			}

			content.removeAll()
			currentFolder?.elem?.remove()

			val loading = content.loading("Loading folder ...")
			AppScope.launch {
				var shown = false
				try {
					for (path in candidates) {
						// the user went somewhere else meanwhile: stop trying start folders
						if (currentFolder != null) {
							shown = true
							break
						}
						val folderInfo = try {
							Services.forms.fileBrowserFolderFast(path)
						} catch (ex: Throwable) {
							// missing or not readable: try the next one
							continue
						}
						// the user went somewhere else meanwhile
						if (currentFolder != null) {
							shown = true
							break
						}
						val folder = Folder(this@UI, path)
						folder.addAll(folderInfo.entries)
						show(folder)
						shown = true
						break
					}
				} finally {
					content.remove(loading)
				}
				if (!shown && currentFolder == null) {
					loadRoot(null)
				}
			}
		}

		fun loadInitialFolder(path: String) {

			onLoadStarted()
			content.removeAll()
			currentFolder?.elem?.remove()

			// load the init info
			AppScope.launch {

				// NOTE: all job/project paths are absolute now
				val absPath = path

				// load the next folder
				val loading = content.loading("Loading folder ...")
				try {
					val folderInfo = Services.forms.fileBrowserFolderFast(absPath)

					// build the folder model
					val folder = Folder(this@UI, absPath)
					folder.addAll(folderInfo.entries)

					show(folder)

				} catch (ex: ServiceException) {
					content.errorMessage(ex)
					content.errorMessage("Unable to load initial folder. The folder may not exist.")
				} catch (ex: Throwable) {
					content.errorMessage(ex)
				} finally {
					content.remove(loading)
				}
			}
		}

		fun loadContainingFolder(path: String, andSelect: Boolean = false) {

			onLoadStarted()

			// is this a root path?
			if (init.dataDirs.names.any { it == path }) {

				// yup, load the root folder
				loadRoot(path.takeIf { andSelect })

			} else {

				// nope, split the path and load the parent
				val (parent, target) = path.popPath()
				if (parent == null) {
					content.errorMessage("invalid path: $path")
					return
				}

				loadFolder(parent, target.takeIf { andSelect })
			}
		}

		fun loadRoot(andSelect: String? = null) {

			onLoadStarted()
			content.removeAll()
			currentFolder?.elem?.remove()

			// yup, just show the root pseudo-folder
			val folder = Folder(this@UI, null)
			folder.addAll(init.dataDirs)

			show(folder)

			// select the target element, if needed
			if (andSelect != null) {
				folder.entries
					.find { it.name == andSelect }
					?.let { it.selected = true }
			}
		}

		fun loadFolder(path: String, andSelect: String? = null) {

			onLoadStarted()
			content.removeAll()
			currentFolder?.elem?.remove()

			// load the folder
			val loading = content.loading("Loading folder ...")
			AppScope.launch {
				try {

					val folderInfo = try {
						Services.forms.fileBrowserFolderFast(path)
					} catch (ex: Throwable) {
						content.errorMessage(ex)
						return@launch
					}

					// build the folder model
					val folder = Folder(this@UI, path)
					folder.addAll(folderInfo.entries)

					show(folder)

					// select the target element, if needed
					if (andSelect != null) {
						folder.entries
							.find { it.name == andSelect }
							?.let {
								it.selected = true
								if (it.type == FileBrowserType.File) {
									showPreview(it)
								}
							}
					}

				} finally {
					content.remove(loading)
				}
			}
		}

		fun loadUp() {
			val path = currentFolder?.path ?: return
			loadContainingFolder(path)
		}

		fun load(elem: EntryElement) {

			onLoadStarted()
			content.removeAll()
			currentFolder?.elem?.remove()

			location.value = elem.path

			// load the next folder
			val loading = content.loading("Loading folder ...")
			AppScope.launch {
				try {
					val folderInfo = Services.forms.fileBrowserFolderFast(elem.path)

					// build the folder model
					val subfolder = elem.folder.sub(elem.name)
					subfolder.addAll(folderInfo.entries)

					show(subfolder)

				} catch (ex: Throwable) {
					content.errorMessage(ex)
				} finally {
					content.remove(loading)
				}
			}
		}

		fun show(folder: Folder) {

			// clean up the old folder
			content.removeAll()
			currentFolder?.elem?.remove()
			clearPreview()
			// a link still resolving in the old folder is no longer the one wanted
			lastClicked = null

			currentFolder = folder

			location.value = folder.path ?: ""
			rootButton.enabled = folder.path != null
			homeButton.enabled = folder.path != init.homeDir()
			upButton.enabled = folder.path != null

			// show the folder element
			content.getHTMLElementOrThrow().appendChild(folder.elem)

			// show folder metadata
			loadMetadata(folder, null)

			// call the callback, if needed
			onFolder?.invoke(folder)
		}

		fun loadMetadata(folder: Folder, entry: EntryElement?) {

			metadata.removeAll()

			if (entry == null) {

				// show folder metadata
				metadata.span {
					content = "${folder.entries.size} entries in this folder"
				}

				return
			}

			AppScope.launch {
				val loading = metadata.loading()
				try {
					val file = Services.forms.fileBrowserFile(entry.path)

					// update the entry with more detailed info from the server
					val wasFile = entry.type == FileBrowserType.File
					entry.file = file

					// a link only says what it points to now: if that's a file, and still the one wanted, pick and show it
					if (!wasFile && entry.type == FileBrowserType.File && lastClicked === entry && currentFolder === folder) {
						onLinkResolved(entry)
						showPreview(entry)
					}

					// TODO: pretty formatting

					// show the file size, if possible
					val filesize = file.linkTarget?.size ?: file.size
					if (filesize != null) {
						metadata.span {
							content = "file size: ${filesize.toBytesString()}"
						}
					}

				} catch (ex: Throwable) {
					metadata.errorMessage(ex)
				} finally {
					metadata.remove(loading)
				}
			}
		}

		fun showPreview(entry: EntryElement) {
			val pane = preview
				?: return
			if (!FilePreview.supports(entry.name)) {
				clearPreview()
				return
			}
			if (previewed !== entry) {
				previewed?.previewed = false
				previewed = entry
				entry.previewed = true
			}
			pane.preview(entry.path)
		}

		fun clearPreview() {
			previewed?.previewed = false
			previewed = null
			preview?.dismiss()
		}

		/** Called for every click on an entry, after the click has been handled as a selection. */
		fun previewAfterClick(entry: EntryElement) {
			if (preview == null) {
				return
			}
			lastClicked = entry
			when (entry.type) {
				// on the way into the folder, which clears the preview when it shows
				FileBrowserType.Folder -> Unit
				FileBrowserType.File ->
					if (previewOnClick(entry)) {
						showPreview(entry)
					} else {
						clearPreview()
					}
				// a link gets its preview once loadMetadata() knows what it points to
				else -> clearPreview()
			}
		}

		/** Whether a click on this file should leave its preview showing. */
		open fun previewOnClick(entry: EntryElement): Boolean = true

		abstract fun launch(initialFolder: String?)
		/** A folder starts loading: what was on screen goes away, and the load may fail or never finish. */
		open fun onLoadStarted() {}
		open fun commitSelection() {}
		open fun onEmptyClick(folder: Folder?) {}
		open fun onEntryClick(elem: EntryElement) {}
		open fun onEntryDblClick(elem: EntryElement) {}
		/** A clicked link turned out to point to a file. Links are listed as links, so the click itself couldn't pick it. */
		open fun onLinkResolved(elem: EntryElement) {}
	}

	private inner class FileUI(
		val task: PickFile,
		win: Container,
		init: FileBrowserInit,
		callback: () -> Unit
	) : UI(win, init, callback) {

		override val fileEntryFilter: FileEntryFilter? =
			if (task.filenameGlob == null && !task.hideDotEntries) {
				null
			} else {
				object : FileEntryFilter {

					val matcher = task.filenameGlob?.let { GlobMatcher(it) }

					override fun filter(type: FileBrowserType, name: String): Boolean =
						if (task.hideDotEntries && name.startsWith(".")) {
							false
						} else if (matcher != null && type in task.globTypes) {
							matcher.matches(name)
						} else {
							// not one of the types we care about, let it through
							true
						}
				}
			}

		override fun launch(initialFolder: String?) {

			val file = task.file
			if (file != null) {
				loadContainingFolder(file, andSelect = true)
				okButton.enabled = true
			} else if (initialFolder != null) {
				loadInitialFolder(initialFolder)
				okButton.enabled = false
			} else {
				loadStart()
				okButton.enabled = false
			}
		}

		override fun onEmptyClick(folder: Folder?) {

			// select nothing
			(win as Component).batch {
				folder?.entries?.forEach { it.selected = false }
			}

			// update the state
			task.file = null
			okButton.enabled = false
		}

		override fun onEntryClick(elem: EntryElement) {

			// navigate into folders, but only select files
			when (elem.type) {
				FileBrowserType.Folder -> {
					load(elem)
					return
				}
				FileBrowserType.File -> Unit // allowed
				else -> return // ignore
			}

			// update the selection
			(win as Component).batch {
				elem.selected = !elem.selected
				for (e in elem.folder.entries) {
					if (e !== elem) {
						e.selected = false
					}
				}
			}

			// update the state
			if (elem.selected) {
				task.file = elem.path
				okButton.enabled = true
			} else {
				task.file = null
				okButton.enabled = false
			}
		}

		override fun onEntryDblClick(elem: EntryElement) {

			// clear the current selection
			task.file = null

			okButton.enabled = false

			when (elem.type) {
				FileBrowserType.Folder -> load(elem)
				// TODO: if file, select that file and close the popup?
				else -> Unit // ignore
			}
		}

		// the preview follows the selection: clicking the selected file again clears both
		override fun previewOnClick(entry: EntryElement): Boolean =
			entry.selected

		// Relion maps in frealign/maps are links: select one once it is known to be a file (issue 152)
		override fun onLinkResolved(elem: EntryElement) {
			// the listing let the link through as a link; as a file it must still match the pattern
			if (fileEntryFilter?.filter(FileBrowserType.File, elem.name) == false) {
				return
			}
			(win as Component).batch {
				for (e in elem.folder.entries) {
					e.selected = e === elem
				}
			}
			task.file = elem.path
			okButton.enabled = true
		}
	}

	private inner class FolderUI(
		val task: PickFolder,
		win: Container,
		init: FileBrowserInit,
		callback: () -> Unit
	) : UI(win, init, callback) {

		override val fileEntryFilter: FileEntryFilter? =
			if (!task.foldersOnly && !task.hideDotEntries) {
				null
			} else {
				object : FileEntryFilter {
					override fun filter(type: FileBrowserType, name: String): Boolean =
						!(task.hideDotEntries && name.startsWith("."))
							&& (!task.foldersOnly || type == FileBrowserType.Folder || type == FileBrowserType.Symlink)
				}
			}

		init {
			// Choose Folder takes what is on screen: the selected entry, else the folder listed.
			// A value whose folder is not the one listed (eg a deleted block's folder, then a
			// typed path) must not be what Choose Folder returns (issue 180).
			onFolder = { folder ->
				task.folder = folderChoiceOnShow(launchValue, folder.path, folder.entries.map { it.path })
				okButton.enabled = task.folder != null
				// a kept value shows as selected, so it is clear which folder Choose Folder takes
				folder.entries
					.find { it.path == task.folder }
					?.let { it.selected = true }
			}
		}

		/** The field's value when the picker opened, kept while loads clear [PickFolder.folder]. */
		private var launchValue: String? = null

		/** Nothing selected: Choose Folder takes the folder listed, if it is a real one still on screen. */
		private fun chooseListedFolder() {
			val folder = currentFolder
			task.folder = folder?.path?.takeIf { folder.elem.isConnected }
			okButton.enabled = task.folder != null
		}

		// until the folder shows (see onFolder), there is nothing on screen to choose:
		// a failed or pending load must not leave the previous folder chosen
		override fun onLoadStarted() {
			task.folder = null
			okButton.enabled = false
		}

		override fun launch(initialFolder: String?) {

			// Choose Folder turns on once a folder is listed (see onFolder): a value whose
			// folder can't be listed any more is not offered
			okButton.enabled = false
			launchValue = task.folder
			val folder = launchValue
			if (folder != null) {
				loadContainingFolder(folder, andSelect = true)
			} else if (initialFolder != null) {
				loadInitialFolder(initialFolder)
			} else {
				loadStart()
			}
		}

		override fun onEmptyClick(folder: Folder?) {

			// update the state
			(win as Component).batch {
				folder?.entries?.forEach { it.selected = false }
			}

			// select nothing
			chooseListedFolder()
		}

		override fun onEntryClick(elem: EntryElement) {

			// only select folders
			if (elem.type != FileBrowserType.Folder) {
				return
			}

			// update the selection
			(win as Component).batch {
				elem.selected = !elem.selected
				for (e in elem.folder.entries) {
					if (e !== elem) {
						e.selected = false
					}
				}
			}

			// update the state
			if (elem.selected) {
				task.folder = elem.path
				okButton.enabled = true
			} else {
				chooseListedFolder()
			}
		}

		override fun onEntryDblClick(elem: EntryElement) {

			// clear the current selection, until the folder opened is listed
			task.folder = null

			okButton.enabled = false

			when (elem.type) {
				FileBrowserType.Folder -> load(elem)
				else -> Unit // ignore
			}
		}
	}

	private inner class FileGlobUI(
		val task: PickFileGlob,
		win: Container,
		init: FileBrowserInit,
		callback: () -> Unit
	) : UI(win, init, callback) {

		val defaultGlob = "*"

		val countLabel = Span(classes = setOf("file-browser-count"))
		val globText = TextInput(classes = setOf("file-browser-glob")).apply {
			placeholder = defaultGlob
		}
		val button = Button(
			text = "",
			icon = "fas fa-filter"
		)

		val currentGlob: String get() =
			globText.value
				?.takeIf { it.isNotBlank() }
				?: defaultGlob

		init {

			// layout controls
			controls.apply {
				add(countLabel)
				add(globText)
				add(button)
			}

			// always enabled
			okButton.enabled = true

			// wire up events
			button.onClick {
				currentFolder?.applyGlob()
				syncTaskGlob()
			}
			globText.onEvent {
				change = {
					syncTaskGlob()
				}
			}
			onFolder = { folder ->
				// keep the committed glob in sync with the folder actually on screen
				syncTaskGlob()
				folder.applyGlob()
			}
		}

		private fun syncTaskGlob() {
			task.glob = currentFolder?.path?.div(currentGlob)
		}

		override fun commitSelection() {
			val path = locationPath()
			if (path == null) {
				syncTaskGlob()
				return
			}

			// Honor the location bar so cut/paste of a path is saved even
			// when the glob text input never fired a change event.
			val (first, last) = Paths.pop(path)
			task.glob = if ('*' in last) {
				first?.div(last) ?: last
			} else {
				path.div(currentGlob)
			}
		}

		private fun Folder.applyGlob() {
			val count = setFilesFilter(currentGlob)
			countLabel.content = when (count) {
				1 -> "1 match"
				else -> "$count matches"
			}
		}

		override fun navigate() {

			val path = locationPath() ?: return

			// look for a wildcard in the path
			val (first, last) = Paths.pop(path)
			if ('*' in last) {

				// got it, make the wildcard the current glob
				globText.value = last
				location.value = first
			}

			super.navigate()
		}

		override fun launch(initialFolder: String?) {

			// start in the glob's folder, if any
			val glob = task.glob
			if (glob != null) {
				loadContainingFolder(glob)
			} else if (initialFolder != null) {
				loadInitialFolder(initialFolder)
			} else {
				loadStart()
			}

			globText.value = task.glob?.let { Paths.filename(it) }
		}

		override fun onEntryClick(elem: EntryElement) {

			// navigate to the folder
			when (elem.type) {
				FileBrowserType.Folder -> {
					task.glob = elem.path.div(currentGlob)
					load(elem)
				}
				else -> Unit // ignore
			}
		}

		// Files can't be selected here, only looked at: the pattern is what gets chosen.
		// Clicking the file being previewed again puts the preview away.
		override fun previewOnClick(entry: EntryElement): Boolean =
			entry !== previewed
	}

	private inner class FolderGlobUI(
		val task: PickFolderGlob,
		win: Container,
		init: FileBrowserInit,
		callback: () -> Unit
	) : UI(win, init, callback) {

		override fun launch(initialFolder: String?) {

			// start in the glob's folder, if any
			val file = task.glob
			if (file != null) {
				loadContainingFolder(file, andSelect = true)
				okButton.enabled = true
			} else if (initialFolder != null) {
				loadInitialFolder(initialFolder)
				okButton.enabled = false
			} else {
				loadStart()
				okButton.enabled = false
			}
		}

		override fun onEntryDblClick(elem: EntryElement) {

			// navigate to the folder
			when (elem.type) {
				FileBrowserType.Folder -> load(elem)
				else -> Unit // ignore
			}
		}
	}

	/**
	 * The folder each kind of field was last chosen in, kept in this browser only.
	 * Storage may be unavailable (private window, blocked site data): then it lasts for the page.
	 */
	object LastFolders {

		private const val prefix = "fileBrowser.lastFolder."
		private val memory = HashMap<String,String>()

		fun get(key: String): String? =
			memory[key]
				?: try {
					localStorage.getItem(prefix + key)
				} catch (t: Throwable) {
					null
				}

		fun set(key: String, folder: String) {
			memory[key] = folder
			try {
				localStorage.setItem(prefix + key, folder)
			} catch (t: Throwable) {
				// keep it in memory only
			}
		}
	}

	companion object {

		private const val iconFile = "fas fa-file"
		private const val iconFolder = "fas fa-folder"
		private const val iconSymlink = "fas fa-external-link-square-alt"
		private const val iconBrokenSymlink = "fas fa-unlink"
		private const val iconOther = "fas fa-question-circle"

		/**
		 * What Choose Folder takes when the folder [listed] is shown, holding [entryPaths]:
		 * the [chosen] folder if it is one of those entries (it shows as selected), else the
		 * listed folder itself. Null for the root list, which is not a folder to choose.
		 */
		fun folderChoiceOnShow(chosen: String?, listed: String?, entryPaths: List<String>): String? =
			chosen
				?.let(Paths::removeTrailingSeparator)
				?.takeIf { it in entryPaths }
				?: listed

		/**
		 * The folder to start browsing in for a path or pattern another field holds:
		 * a folder as is, else its containing folder, stopping before the first part with a wildcard.
		 * Only the first of comma-separated patterns counts. Null if nothing absolute is left.
		 */
		fun folderOf(path: String?, isFolder: Boolean = false): String? {
			val first = path
				?.split(',')
				?.firstOrNull()
				?.trim()
				?.takeIf { it.startsWith("/") }
				?: return null
			val parts = first.split('/')
			val wild = parts.indexOfFirst { part -> part.any { it == '*' || it == '?' || it == '[' } }
			val kept = when {
				wild >= 0 -> parts.subList(0, wild)
				isFolder -> parts
				else -> parts.dropLast(1)
			}
			return kept.joinToString("/")
				.let { Paths.removeTrailingSeparator(it) }
				.takeIf { it.isNotEmpty() }
		}
	}


	fun launch(initialFolder: String? = null, onDismiss: (() -> Unit)? = null, callback: () -> Unit) {

		var chosen = false
		var ui: UI? = null
		val win = Modal(
			caption = when (task) {
				is PickFile -> "Choose a file"
				is PickFolder -> "Choose a folder"
				is PickFileGlob -> "Choose a file pattern"
				is PickFolderGlob -> "Choose a folder pattern"
			},
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "full-height-dialog", "full-width-dialog")
		)
		win.onEvent {
			hideBsModal = {
				ui?.clearPreview()
				if (!chosen) onDismiss?.invoke()
			}
		}
		win.show()

		val done = {
			chosen = true
			callback()
		}

		AppScope.launch l@{

			val loading = win.loading("Querying filesystems ...")
			val init = try {
				Services.forms.fileBrowserInit()
			} catch (ex: Throwable) {
				win.errorMessage(ex)
				return@l
			} finally {
				win.remove(loading)
			}

			ui = when (task) {
				is PickFile -> FileUI(task, win, init, done)
				is PickFolder -> FolderUI(task, win, init, done)
				is PickFileGlob -> FileGlobUI(task, win, init, done)
				is PickFolderGlob -> FolderGlobUI(task, win, init, done)
			}.also {
				it.launch(initialFolder)
			}
		}
	}

	/**
	 * Draw the browser into an existing container. Choosing a file calls [onChosen]
	 * and does not hide [host]; the caller closes its own dialog.
	 */
	fun mount(host: Container, initialFolder: String? = null, onChosen: () -> Unit) {
		AppScope.launch l@{
			val loading = host.loading("Querying filesystems ...")
			val init = try {
				Services.forms.fileBrowserInit()
			} catch (ex: Throwable) {
				host.errorMessage(ex)
				return@l
			} finally {
				host.remove(loading)
			}

			val ui = when (task) {
				is PickFile -> FileUI(task, host, init, onChosen)
				is PickFolder -> FolderUI(task, host, init, onChosen)
				is PickFileGlob -> FileGlobUI(task, host, init, onChosen)
				is PickFolderGlob -> FolderGlobUI(task, host, init, onChosen)
			}
			ui.launch(initialFolder)
		}
	}

	private class Folder(
		val ui: UI,
		val path: String?
	) {

		private val _elems = ArrayList<EntryElement>()
		val entries: List<EntryElement> get() = _elems

		val elem = document.create.div(classes = "file-browser-folder")

		fun addAll(entries: FileBrowserEntries) {

			for (i in 0 until entries.size) {

				val name = entries.names[i]
				val type = entries.type(i)

				// apply the file entry filter, if any
				val filter = ui.fileEntryFilter
				if (filter != null && !filter.filter(type, name)) {
					continue
				}

				// create the entry
				val entry = EntryElement(this, name, FileBrowserFile(type))
				_elems.add(entry)

				// add it to the folder
				// but wrap the element in an extra div, to absorb the layout sizing from the flexbox container
				elem.appendChild(document.create.div().apply {
					appendChild(entry.elem)
				})

				entry.elem.onclick = {
					// handle the event here, but don't let it bubble up to the empty click handler too
					it.stopPropagation()
					ui.onEntryClick(entry)
					ui.previewAfterClick(entry)
					ui.loadMetadata(this, entry)
				}
				entry.elem.ondblclick = {
					// handle the event here, but don't let it bubble up to the regular click handler too
					it.stopPropagation()
					ui.onEntryDblClick(entry)
				}
			}
		}

		fun sub(name: String): Folder =
			Folder(
				ui,
				path
					?.let { it / name }
					?: name
			)

		fun setFilesFilter(glob: String?): Int? {

			// if no filter, show everything
			if (glob == null) {
				for (entry in entries) {
					entry.visible = true
				}
				return null
			}

			var count = 0

			// apply the filter
			val matcher = GlobMatcher(glob)
			for (entry in entries) {
				when (entry.type) {

					// folders are always visible
					FileBrowserType.Folder -> entry.visible = true

					// filter everything else
					else -> {
						entry.visible = matcher.matches(entry.name)
						if (entry.visible) {
							count += 1
						}
					}
				}
			}

			return count
		}
	}

	private class EntryElement(
		val folder: Folder,
		val name: String,
		file: FileBrowserFile
	) {

		// NOTE: snabbdom is WAAAAY too slow to handle thousands of file entries in less than a few seconds
		// so fall back to good ol' fast and reliable raw DOM
		// seriously, raw DOM is like 10x faster than snabbdom, according to real-world benchmarks on this file browser code
		// personally, I think virtual DOMs are dumb... =P the marketing gloss pretends they're faster, but they're just not
		// the tree sync/diff overhead is real!
		val elem: HTMLDivElement =
			document.create.div(classes = "file-browser-entry")

		var visible: Boolean
			get() = !elem.hidden
			set(value) { elem.hidden = !value }

		var file: FileBrowserFile = file
			set (value) {
				field = value
				update()
			}

		// lay out the display elements
		// use raw HTML here, for speed
		private val elemIcon = document.create.span()
		private val elemText = document.create.span()
		init {
			elem.append(elemIcon, elemText)
			update()
		}

		private fun update() {
			// NOTE: don't delete/replace the HTML elements here
			// that will mess up double-click detection
			// just edit the existing HTML elements in-place
			elemIcon.className = "icon " + when (type) {
				FileBrowserType.Folder -> iconFolder
				FileBrowserType.File -> iconFile
				FileBrowserType.Symlink -> iconSymlink
				FileBrowserType.BrokenSymlink -> iconBrokenSymlink
				FileBrowserType.Other -> iconOther
			}
			elemText.textContent = name
		}

		val type: FileBrowserType get() =
			file.linkTarget?.type ?: file.type

		var selected: Boolean = false
			set(value) {
				field = value
				"file-browser-entry-selected".let {
					if (value) {
						elem.addClass(it)
					} else {
						elem.removeClass(it)
					}
				}
			}

		/** marks the file whose preview is showing */
		var previewed: Boolean = false
			set(value) {
				field = value
				"file-browser-entry-previewed".let {
					if (value) {
						elem.addClass(it)
					} else {
						elem.removeClass(it)
					}
				}
			}

		/** the absolute path of this entry */
		val path: String get() =
			folder.path
				?.let { it / name }
				?: name
	}
}
