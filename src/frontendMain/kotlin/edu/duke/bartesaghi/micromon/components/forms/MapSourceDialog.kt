package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.Paths
import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.onClick
import edu.duke.bartesaghi.micromon.services.EmdbDownloadRequest
import edu.duke.bartesaghi.micromon.services.EmdbDownloadStart
import edu.duke.bartesaghi.micromon.services.EmdbLookup
import edu.duke.bartesaghi.micromon.services.EmdbMapInfo
import edu.duke.bartesaghi.micromon.services.EmdbSearchHit
import edu.duke.bartesaghi.micromon.services.FileBrowserType
import edu.duke.bartesaghi.micromon.services.MapFileWrite
import edu.duke.bartesaghi.micromon.services.MapTransferEvent
import edu.duke.bartesaghi.micromon.services.Services
import edu.duke.bartesaghi.micromon.toBytesString
import io.kvision.core.StringPair
import io.kvision.core.onEvent
import io.kvision.form.select.SimpleSelect
import io.kvision.form.text.TextInput
import io.kvision.html.Button
import io.kvision.html.ButtonStyle
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.html.image
import io.kvision.html.p
import io.kvision.html.span
import io.kvision.modal.Modal
import io.kvision.panel.TabPanel
import io.kvision.progress.progress
import io.kvision.progress.progressNumeric
import kotlinext.js.jsObject
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.html.InputType
import kotlinx.html.dom.create
import kotlinx.html.js.input
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.w3c.files.File
import org.w3c.files.get
import org.w3c.xhr.FormData
import org.w3c.xhr.XMLHttpRequest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine


/**
 * Cluster file, local upload, or EMDB download. All three store a filesystem path.
 */
class MapSourceDialog(
	private val kind: MapSourceKind,
	private val filenameGlob: String?,
	private val initialFolder: String?,
	private val currentPath: String?,
	/** See [FileBrowser.memoryKey]. */
	private val memoryKey: String? = null,
	/** See [FileBrowser.startFolders]. */
	private val startFolders: List<String> = emptyList()
) {

	fun open(onDismiss: (() -> Unit)? = null, onPath: (String) -> Unit) {
		var chosen = false
		val win = Modal(
			caption = when (kind) {
				MapSourceKind.Reference -> "Choose a map"
				MapSourceKind.Mask -> "Choose a mask"
			},
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "full-height-dialog", "full-width-dialog", "map-source-dialog")
		)
		win.onEvent {
			hideBsModal = {
				if (!chosen) onDismiss?.invoke()
			}
		}
		win.show()
		val deliver: (String) -> Unit = { path ->
			chosen = true
			onPath(path)
		}

		val cluster = Div(classes = setOf("map-source-cluster"))
		val upload = Div(classes = setOf("map-source-panel"))
		val emdb = Div(classes = setOf("map-source-panel"))
		val tabs = TabPanel(classes = setOf("tabs", "map-source-tabs"))
		tabs.addTab("File system", cluster, "fas fa-folder-open")
		tabs.addTab("Upload", upload, "fas fa-upload")
		tabs.addTab("EMDB", emdb, "fas fa-database")
		win.add(tabs)

		val selected = currentPath?.takeIf { it.startsWith("/") }
		val task = FileBrowser.PickFile(
			file = selected,
			filenameGlob = filenameGlob,
			globTypes = setOf(FileBrowserType.File, FileBrowserType.Symlink)
		)
		FileBrowser(task, memoryKey, startFolders).mount(cluster, initialFolder) {
			val file = task.file ?: return@mount
			deliver(file)
			win.hide()
		}
		upload.uploadTab(win, deliver)
		emdb.emdbTab(win, deliver)
	}

	private fun Div.uploadTab(win: Modal, onPath: (String) -> Unit) {
		var localFile: File? = null
		var folder = initialFolder
		val fileLabel = span(classes = setOf("map-source-value")) {
			content = "No file chosen"
		}
		val folderLabel = span(classes = setOf("map-source-value")) {
			content = folder ?: "(none)"
		}
		val status = div(classes = setOf("map-source-status"))
		val uploadButton = Button("Upload", icon = "fas fa-upload").apply {
			disabled = true
			addCssClass("map-source-action")
		}

		fun refresh() {
			uploadButton.disabled = localFile == null || folder.isNullOrBlank()
		}

		val fileButton = Button("Choose file", icon = "fas fa-file").apply {
			addCssClass("map-source-action")
		}.onClick {
			pickLocalFile { file ->
				localFile = file
				fileLabel.content = file.name
				status.removeAll()
				refresh()
			}
		}
		val folderButton = Button("Destination folder", icon = "fas fa-folder").apply {
			addCssClass("map-source-action")
		}.onClick {
			pickFolder(folder) { chosen ->
				folder = chosen
				folderLabel.content = chosen
				status.removeAll()
				refresh()
			}
		}

		div(classes = setOf("map-source-row")) {
			add(fileButton)
			add(fileLabel)
		}
		div(classes = setOf("map-source-row")) {
			add(folderButton)
			add(folderLabel)
		}
		div(classes = setOf("map-source-row")) {
			add(uploadButton)
		}
		p("The file is copied into the folder you choose. The form stores that path.")
		add(status)

		uploadButton.onClick {
			val file = localFile ?: return@onClick
			val dest = folder ?: return@onClick
			sendUpload(file, dest, status, uploadButton, win, onPath)
		}
	}

	private fun Div.emdbTab(win: Modal, onPath: (String) -> Unit) {
		var folder = initialFolder
		var lookup: EmdbLookup? = null
		val codeInput = TextInput {
			placeholder = "EMD-12345"
		}
		val titleLabel = span(classes = setOf("map-source-value"))
		val maskHolder = div(classes = setOf("map-source-masks"))
		val stageHolder = div(classes = setOf("map-source-stage", "map-source-hidden"))
		val folderLabel = span(classes = setOf("map-source-value")) {
			content = folder ?: "(none)"
		}
		val status = div(classes = setOf("map-source-status"))
		val downloadButton = Button("Download", icon = "fas fa-download").apply {
			disabled = true
		}
		var maskSelect: SimpleSelect? = null
		var entryRow: Div? = null

		fun selectedMask(): String? =
			maskSelect?.value?.takeIf { it.isNotBlank() }

		fun stagedFile(): String? {
			val entry = lookup ?: return null
			return when (kind) {
				MapSourceKind.Reference -> entry.primaryMap
				MapSourceKind.Mask -> selectedMask()
			}
		}

		fun refresh() {
			val entry = lookup
			val file = stagedFile()
			val hasFile = when (kind) {
				MapSourceKind.Reference -> entry != null && entry.primaryMap.isNotBlank()
				MapSourceKind.Mask -> entry != null && !file.isNullOrBlank()
			}
			downloadButton.disabled = !hasFile || folder.isNullOrBlank()
			val info = if (file.isNullOrBlank()) null else entry?.maps?.firstOrNull { it.file == file }
			entryRow?.shown(entry != null)
			stageHolder.shown(entry != null)
			if (entry != null) {
				showStaged(stageHolder, info, entry.thumbnail, entry.id)
			}
		}

		val lookupButton = Button("Look up", icon = "fas fa-search").apply {
			addCssClass("map-source-action")
		}
		val authorInput = TextInput {
			placeholder = "Author"
		}
		val descriptionInput = TextInput {
			placeholder = "Description"
		}
		val searchButton = Button("Search", icon = "fas fa-search").apply {
			addCssClass("map-source-action")
		}
		val results = div(classes = setOf("map-source-results"))
		val folderButton = Button("Destination folder", icon = "fas fa-folder").apply {
			addCssClass("map-source-action")
		}.onClick {
			pickFolder(folder) { chosen ->
				folder = chosen
				folderLabel.content = chosen
				refresh()
			}
		}

		fun loadEntry(code: String) {
			if (code.isBlank()) {
				status.errorMessage("Enter an EMDB code such as EMD-12345")
				return
			}
			status.removeAll()
			val loading = status.loading("Looking up $code ...")
			lookupButton.disabled = true
			searchButton.disabled = true
			AppScope.launch {
				try {
					val entry = Services.forms.lookupEmdb(code)
					lookup = entry
					titleLabel.content = "${entry.id} — ${entry.title}"
					maskSelect = null
					maskHolder.removeAll()
					if (kind == MapSourceKind.Mask) {
						showMasks(maskHolder, entry) { select ->
							maskSelect = select
							refresh()
						}
					}
					refresh()
				} catch (ex: Throwable) {
					lookup = null
					titleLabel.content = ""
					maskSelect = null
					maskHolder.removeAll()
					refresh()
					status.errorMessage(ex)
				} finally {
					status.remove(loading)
					lookupButton.disabled = false
					searchButton.disabled = false
				}
			}
		}

		div(classes = setOf("map-source-row")) {
			add(authorInput)
		}
		div(classes = setOf("map-source-row")) {
			add(descriptionInput)
			add(searchButton)
		}
		add(results)
		div(classes = setOf("map-source-row")) {
			add(codeInput)
			add(lookupButton)
		}
		entryRow = div(classes = setOf("map-source-row", "map-source-hidden")) {
			span("Entry: ")
			add(titleLabel)
		}
		add(maskHolder)
		add(stageHolder)
		div(classes = setOf("map-source-row")) {
			add(folderButton)
			add(folderLabel)
		}
		p(
			when (kind) {
				MapSourceKind.Reference -> "Downloads the primary map and saves it as an .mrc file in the folder you choose."
				MapSourceKind.Mask -> "Downloads a mask deposited with the entry and saves it as an .mrc file in the folder you choose."
			}
		)
		add(downloadButton)
		add(status)

		lookupButton.onClick {
			loadEntry(codeInput.value?.trim().orEmpty())
		}

		searchButton.onClick {
			val author = authorInput.value?.trim().orEmpty()
			val description = descriptionInput.value?.trim().orEmpty()
			if (author.isEmpty() && description.isEmpty()) {
				status.errorMessage("Enter an author, a description, or both")
				return@onClick
			}
			status.removeAll()
			results.removeAll()
			val loading = results.loading("Searching EMDB ...")
			searchButton.disabled = true
			AppScope.launch {
				try {
					val hits = Services.forms.searchEmdb(author, description)
					results.removeAll()
					if (hits.isEmpty()) {
						results.span("No entries found")
					} else {
						showSearchHits(results, hits) { hit ->
							codeInput.value = hit.id
							loadEntry(hit.id)
						}
					}
				} catch (ex: Throwable) {
					results.removeAll()
					status.errorMessage(ex)
				} finally {
					results.remove(loading)
					searchButton.disabled = false
				}
			}
		}

		downloadButton.onClick {
			val entry = lookup ?: return@onClick
			val dest = folder ?: return@onClick
			val remote = when (kind) {
				MapSourceKind.Reference -> entry.primaryMap
				MapSourceKind.Mask -> selectedMask() ?: return@onClick
			}
			sendDownload(entry.id, remote, dest, status, downloadButton, win, onPath)
		}
	}

	private fun Div.shown(value: Boolean) {
		if (value) {
			removeCssClass("map-source-hidden")
		} else {
			addCssClass("map-source-hidden")
		}
	}

	private fun showStaged(holder: Div, info: EmdbMapInfo?, thumbnail: String?, entryId: String?) {
		holder.removeAll()
		val imageUrl = thumbnail?.takeIf { it.isNotBlank() }
		if (imageUrl != null) {
			val thumb = holder.image(imageUrl, alt = entryId ?: "EMDB map", classes = setOf("map-source-thumb"))
			thumb.addAfterInsertHook {
				val node = thumb.getElement() as? org.w3c.dom.HTMLImageElement ?: return@addAfterInsertHook
				node.onerror = { _, _, _, _, _ ->
					thumb.dispose()
					null
				}
			}
		}
		if (info == null) {
			return
		}
		val meta = holder.div(classes = setOf("map-source-meta"))
		val rows = listOfNotNull(
			info.dimensions?.let { "Dimensions" to it },
			info.pixelSize?.let { "Pixel size" to it },
			info.resolution?.let { "Resolution" to it },
			info.symmetry?.let { "Symmetry" to it },
			info.intensity?.let { "Intensity limits" to it }
		)
		if (rows.isEmpty()) {
			meta.span(
				"EMDB did not deposit dimensions, pixel size, resolution, symmetry, or intensity limits for this file.",
				classes = setOf("map-source-meta-empty")
			)
			return
		}
		for ((label, value) in rows) {
			meta.span(label, classes = setOf("map-source-meta-label"))
			meta.span(value, classes = setOf("map-source-meta-value"))
		}
	}

	private fun showSearchHits(holder: Div, hits: List<EmdbSearchHit>, onPick: (EmdbSearchHit) -> Unit) {
		holder.removeAll()
		for (hit in hits) {
			val text = buildString {
				append(hit.id)
				append(" — ")
				append(hit.title)
				if (hit.authors.isNotBlank()) {
					append(" (")
					append(hit.authors)
					append(")")
				}
			}
			val button = Button(text, style = ButtonStyle.LINK).apply {
				addCssClass("map-source-result")
				onClick { onPick(hit) }
			}
			if (hit.description.isNotBlank()) {
				button.setAttribute("title", hit.description)
			}
			holder.add(button)
		}
	}

	private fun showMasks(holder: Div, entry: EmdbLookup, onSelect: (SimpleSelect?) -> Unit) {
		holder.removeAll()
		if (entry.masks.isEmpty()) {
			holder.errorMessage("This entry has no deposited mask.")
			onSelect(null)
			return
		}
		val options = ArrayList<StringPair>()
		if (entry.masks.size > 1) {
			options.add(StringPair("", "Choose a mask"))
		}
		for (name in entry.masks) {
			options.add(StringPair(name, name))
		}
		val select = SimpleSelect(
			label = "Mask",
			options = options,
			value = if (entry.masks.size == 1) entry.masks[0] else ""
		)
		select.onEvent {
			change = { onSelect(select) }
		}
		holder.add(select)
		onSelect(select)
	}

	private fun pickFolder(current: String?, onChosen: (String) -> Unit) {
		val task = FileBrowser.PickFolder(current)
		FileBrowser(task).launch(current ?: initialFolder) {
			task.folder?.let(onChosen)
		}
	}

	private fun pickLocalFile(onChosen: (File) -> Unit) {
		val picker = document.create.input(InputType.file) {
			accept = ".mrc,.map"
		}
		picker.onchange = e@{
			val file = picker.files?.get(0) ?: return@e undefined
			onChosen(file)
			undefined
		}
		picker.click()
	}

	private fun sendUpload(
		file: File,
		folder: String,
		status: Div,
		button: Button,
		win: Modal,
		onPath: (String) -> Unit
	) {
		button.disabled = true
		AppScope.launch {
			try {
				val destination = try {
					Services.forms.mapDestination(folder, file.name)
				} catch (ex: Throwable) {
					status.errorMessage(ex.message ?: "Upload failed")
					return@launch
				}
				var replace = false
				if (destination.exists) {
					val name = Paths.filename(destination.path)
					if (window.confirm("Replace $name?") != true) {
						return@launch
					}
					replace = true
				}
				val bar = status.transferBar("Uploading ${file.name}")
				val text = try {
					postUpload(file, folder, replace, bar)
				} catch (ex: TransferCancelled) {
					status.removeAll()
					return@launch
				} catch (ex: Throwable) {
					status.errorMessage(ex.message ?: "Upload failed")
					return@launch
				}
				val written = try {
					Json.decodeFromString<MapFileWrite>(text)
				} catch (ex: Throwable) {
					status.errorMessage(text.ifBlank { "Upload failed" })
					return@launch
				}
				if (!written.written) {
					status.errorMessage("Upload did not replace the existing file")
					return@launch
				}
				onPath(written.path)
				win.hide()
			} catch (ex: Throwable) {
				status.errorMessage(ex)
			} finally {
				button.disabled = false
			}
		}
	}

	private fun sendDownload(
		code: String,
		filename: String,
		folder: String,
		status: Div,
		button: Button,
		win: Modal,
		onPath: (String) -> Unit
	) {
		button.disabled = true
		AppScope.launch {
			try {
				val destination = try {
					Services.forms.mapDestination(folder, localDownloadName(filename))
				} catch (ex: Throwable) {
					status.removeAll()
					status.errorMessage(ex.message ?: "Download failed")
					return@launch
				}
				var replace = false
				if (destination.exists) {
					val name = Paths.filename(destination.path)
					if (window.confirm("Replace $name?") != true) {
						return@launch
					}
					replace = true
				}
				val bar = status.transferBar("Downloading $filename")
				val event = try {
					postDownload(code, folder, filename, replace, bar)
				} catch (ex: TransferCancelled) {
					status.removeAll()
					return@launch
				} catch (ex: Throwable) {
					status.removeAll()
					status.errorMessage(ex.message ?: "Download failed")
					return@launch
				}
				if (event.error != null) {
					status.removeAll()
					status.errorMessage(event.error)
					return@launch
				}
				if (event.written != true) {
					status.removeAll()
					status.errorMessage("Download did not replace the existing file")
					return@launch
				}
				val path = event.path
				if (path.isNullOrBlank()) {
					status.removeAll()
					status.errorMessage("Download failed")
					return@launch
				}
				onPath(path)
				win.hide()
			} catch (ex: Throwable) {
				status.removeAll()
				status.errorMessage(ex)
			} finally {
				button.disabled = false
			}
		}
	}

	private fun Div.transferBar(title: String): TransferBar {
		removeAll()
		val box = div(classes = setOf("map-source-progress"))
		val head = box.div(classes = setOf("map-source-progress-head"))
		head.span(title, classes = setOf("map-source-progress-title"))
		val label = head.span("Connecting…", classes = setOf("map-source-progress-label"))
		val progress = box.progress(0, 100) {
			progressNumeric(0)
		}
		val note = box.span(classes = setOf("map-source-progress-note"))
		val bar = TransferBar(
			setPercent = { pct -> progress.getFirstProgressBar()?.value = pct },
			label = label,
			note = note
		)
		val cancel = Button("", icon = "fas fa-ban").apply {
			addCssClass("map-source-cancel")
			setAttribute("title", "Cancel")
			onClick { bar.cancel?.invoke() }
		}
		head.add(cancel)
		return bar
	}
}

/** Saved name for an EMDB download. Matches `EmdbMaps.localMrcName`. */
private fun localDownloadName(remoteFile: String): String {
	val base = remoteFile.substringAfterLast('/').substringAfterLast('\\')
	val stem = base
		.removeSuffix(".gz")
		.removeSuffix(".map")
		.removeSuffix(".mrc")
	return "$stem.mrc"
}

private class TransferCancelled : RuntimeException()

private class TransferBar(
	private val setPercent: (Int) -> Unit,
	private val label: io.kvision.html.Span,
	private val note: io.kvision.html.Span
) {
	var cancel: (() -> Unit)? = null

	fun update(loaded: Double, total: Double?) {
		if (total != null && total > 0.0) {
			val pct = (loaded / total * 100.0).toInt().coerceIn(0, 100)
			setPercent(pct)
			label.content = "$pct% · ${loaded.toLong().toBytesString()} / ${total.toLong().toBytesString()}"
		} else if (loaded > 0.0) {
			label.content = loaded.toLong().toBytesString()
		}
	}

	/** The browser has sent every byte. The server may still be writing the file. */
	fun uploadSent() {
		setPercent(100)
		label.content = "100%"
		note.content = "Saving the file on the cluster. Large files can take a while after the upload reaches 100%."
	}
}

private suspend fun postUpload(file: File, folder: String, replace: Boolean, bar: TransferBar): String =
	suspendCancellableCoroutine { cont ->
		val xhr = XMLHttpRequest()
		xhr.open("POST", "/kv/form/mapUpload")
		xhr.upload.asDynamic().onprogress = { ev: dynamic ->
			val loaded = ev.loaded as Double
			val total = if (ev.lengthComputable == true) ev.total as Double else (file.asDynamic().size as Double)
			if (total > 0.0 && loaded >= total) {
				bar.uploadSent()
			} else {
				bar.update(loaded, total)
			}
			undefined
		}
		xhr.upload.asDynamic().onload = {
			bar.uploadSent()
			undefined
		}
		xhr.onload = onload@{
			if (!cont.isActive) {
				return@onload undefined
			}
			if (xhr.status in 200..299) {
				cont.resume(xhr.responseText)
			} else {
				cont.resumeWithException(RuntimeException(xhr.responseText.ifBlank { "Upload failed" }))
			}
			undefined
		}
		xhr.onerror = {
			if (cont.isActive) {
				cont.resumeWithException(RuntimeException("Upload failed"))
			}
		}
		xhr.onabort = {
			if (cont.isActive) {
				cont.resumeWithException(TransferCancelled())
			}
		}
		bar.cancel = { xhr.abort() }
		cont.invokeOnCancellation { xhr.abort() }
		xhr.send(FormData().apply {
			append("folder", folder)
			append("replace", if (replace) "true" else "false")
			append("size", (file.asDynamic().size as Double).toLong().toString())
			append("file", file, file.name)
		})
	}

private suspend fun postDownload(
	code: String,
	folder: String,
	filename: String,
	replace: Boolean,
	bar: TransferBar
): MapTransferEvent {
	val started = requestText(
		"POST",
		"/kv/form/emdbDownload",
		Json.encodeToString(EmdbDownloadRequest(code, folder, filename, replace))
	)
	val id = Json.decodeFromString<EmdbDownloadStart>(started).id
	var stop = false
	bar.cancel = {
		stop = true
		AppScope.launch {
			try {
				requestText("POST", "/kv/form/emdbDownload/$id/cancel", "")
			} catch (ex: Throwable) {
				// The poll below leaves the dialog when stop is set.
			}
		}
	}
	while (true) {
		if (stop) {
			throw TransferCancelled()
		}
		val event = Json.decodeFromString<MapTransferEvent>(
			requestText("GET", "/kv/form/emdbDownload/$id", null)
		)
		bar.update(event.loaded, event.total)
		if (event.cancelled) {
			throw TransferCancelled()
		}
		if (event.done) {
			return event
		}
		delay(400)
	}
}

private suspend fun requestText(method: String, url: String, body: String?): String =
	suspendCancellableCoroutine { cont ->
		val xhr = XMLHttpRequest()
		xhr.open(method, url)
		if (body != null) {
			xhr.setRequestHeader("Content-Type", "application/json")
		}
		xhr.onload = onload@{
			if (!cont.isActive) {
				return@onload undefined
			}
			if (xhr.status.toInt() !in 200..299) {
				cont.resumeWithException(RuntimeException(xhr.responseText.ifBlank { "Download failed (${xhr.status})" }))
			} else {
				cont.resume(xhr.responseText)
			}
			undefined
		}
		xhr.onerror = {
			if (cont.isActive) {
				cont.resumeWithException(RuntimeException("Download failed"))
			}
		}
		cont.invokeOnCancellation { xhr.abort() }
		if (body != null) {
			xhr.send(body)
		} else {
			xhr.send()
		}
	}
