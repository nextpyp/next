package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.services.BlockNotesData
import edu.duke.bartesaghi.micromon.services.IJobsService
import edu.duke.bartesaghi.micromon.services.Services
import io.kvision.html.Button
import io.kvision.html.Div
import io.kvision.html.Span
import io.kvision.html.button
import io.kvision.html.div
import io.kvision.html.span
import io.kvision.require
import io.kvision.toast.Toast
import js.UnshadowedWidget
import kotlin.js.Date
import kotlin.js.Promise
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.promise
import org.w3c.dom.HTMLAnchorElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.url.URL
import org.w3c.files.Blob
import org.w3c.files.BlobPropertyBag


/**
 * TipTap notebook for one block. Markdown is saved beside the job; PDF is written on demand.
 */
class BlockNotesPane(
	private val parametersText: () -> String?,
	private val onHasNotes: (Boolean) -> Unit,
	private val downloadFilename: (String) -> String = { extension -> "notes.$extension" },
) : Div(classes = setOf("block-page-pane", "block-page-notes", "block-page-pane-hidden")) {

	private val statusText = Span("Notes", classes = setOf("block-notes-status"))
	private val starters = Div(classes = setOf("block-notes-starters"))
	private val formatHost = UnshadowedWidget(setOf("block-notes-format-host"))
	private val host = UnshadowedWidget(setOf("block-notes-editor"))
	private var editor: BlockNotesEditorHandle? = null
	private var jobId: String? = null
	private var writable = false
	private var loaded = false
	private var lastSaved = ""
	private var generation = 0
	private var saveTask: Job? = null
	private lateinit var insertButton: Button
	private lateinit var pdfButton: Button

	init {
		val pane = this
		div(classes = setOf("block-notes-toolbar")) {
			add(pane.statusText)
			div(classes = setOf("block-notes-toolbar-actions")) {
				button("", icon = "fas fa-undo", classes = setOf("btn", "btn-sm", "block-notes-btn")).apply {
					title = "Undo"
					onClick { pane.editor?.undo() }
				}
				button("", icon = "fas fa-redo", classes = setOf("btn", "btn-sm", "block-notes-btn")).apply {
					title = "Redo"
					onClick { pane.editor?.redo() }
				}
				pane.insertButton = button("Insert parameters", icon = "fas fa-sliders-h", classes = setOf("btn", "btn-sm", "block-notes-btn")).apply {
					onClick { pane.insertParameters() }
				}
				button("Download Markdown", icon = "fas fa-download", classes = setOf("btn", "btn-sm", "block-notes-btn")).apply {
					onClick { pane.downloadMarkdown() }
				}
				pane.pdfButton = button("Download PDF", icon = "fas fa-file-pdf", classes = setOf("btn", "btn-sm", "block-notes-btn")).apply {
					onClick { pane.downloadPdf() }
				}
			}
		}
		add(formatHost)
		div(classes = setOf("block-notes-scroll")) {
			div(classes = setOf("block-notes-page")) {
				add(pane.starters)
				add(pane.host)
			}
		}
		starters.visible = false
		for (template in TEMPLATES) {
			starters.button(template.title, classes = setOf("btn", "btn-sm", "block-notes-btn", "block-notes-template")).onClick {
				pane.applyTemplate(template.markdown)
			}
		}
	}

	fun prepare(nextJobId: String) {
		if (jobId == nextJobId) {
			return
		}
		generation++
		flush(jobId, editor)
		destroyEditor()
		jobId = nextJobId
		loaded = false
		writable = false
		statusText.content = "Notes"
		starters.visible = false
	}

	fun bind(nextJobId: String, open: Boolean) {
		if (jobId != nextJobId) {
			prepare(nextJobId)
		}
		refreshStatus()
		if (open) {
			open()
		}
	}

	fun open() {
		ensureLoaded()
	}

	fun close() {
		flush(jobId, editor)
		destroyEditor()
		jobId = null
		loaded = false
	}

	private fun refreshStatus() {
		val id = jobId ?: return
		val gen = generation
		AppScope.launch {
			val status = try {
				Services.jobs.notesStatus(id)
			} catch (_: Throwable) {
				return@launch
			}
			if (gen != generation || jobId != id) {
				return@launch
			}
			onHasNotes(status.hasNotes)
		}
	}

	private fun ensureLoaded() {
		if (loaded && editor != null) {
			window.setTimeout({ editor?.focus() }, 0)
			return
		}
		val id = jobId ?: return
		if (loaded) {
			return
		}
		loaded = true
		val gen = generation
		statusText.content = "Loading notes..."
		AppScope.launch {
			val notes = try {
				Services.jobs.getNotes(id)
			} catch (t: Throwable) {
				if (gen != generation) {
					return@launch
				}
				loaded = false
				if (t.isNotesCancellation()) {
					return@launch
				}
				statusText.content = "Could not load notes"
				Toast.error(t.message ?: "Could not load notes")
				return@launch
			}
			if (gen != generation || jobId != id) {
				return@launch
			}
			mount(id, notes)
		}
	}

	private fun mount(id: String, notes: BlockNotesData) {
		destroyEditor()
		writable = notes.writable
		lastSaved = notes.markdown
		insertButton.visible = writable
		pdfButton.visible = writable
		starters.visible = writable && notes.markdown.isBlank()
		val options = js("{}")
		options.markdown = notes.markdown
		options.imageBase = IJobsService.noteImageUrl(id, "")
		options.formatHost = formatHost.elem
		options.editable = writable
		options.onChange = { onEditorChange() }
		options.uploadImage = { filename: String, base64: String, mediaType: String ->
			uploadImage(id, filename, base64, mediaType)
		}
		editor = try {
			createBlockNotesEditor(host.elem, options)
		} catch (t: Throwable) {
			console.error("Failed to open the notes editor", t)
			statusText.content = "Could not open the editor"
			Toast.error(t.message ?: "Could not open the notes editor")
			loaded = false
			null
		}
		onHasNotes(notes.hasNotes)
		showSaved(notes.updatedMs, notes.hasNotes)
		if (!writable) {
			statusText.content = if (notes.hasNotes) statusText.content else "Notes are read-only"
		}
	}

	private fun onEditorChange() {
		val current = editor ?: return
		val empty = current.isEmpty()
		starters.visible = writable && empty
		onHasNotes(!empty)
		if (!writable) {
			return
		}
		statusText.content = "Saving..."
		saveTask?.cancel()
		val gen = generation
		val id = jobId ?: return
		saveTask = AppScope.launch {
			try {
				delay(700)
				persist(gen, id, current)
			} catch (t: Throwable) {
				if (!t.isNotesCancellation()) {
					throw t
				}
			}
		}
	}

	private fun flush(id: String?, current: BlockNotesEditorHandle?) {
		saveTask?.cancel()
		saveTask = null
		if (!writable || id == null || current == null) {
			return
		}
		val markdown = try {
			current.getMarkdown()
		} catch (_: Throwable) {
			return
		}
		if (markdown == lastSaved) {
			return
		}
		lastSaved = markdown
		AppScope.launch {
			try {
				Services.jobs.saveNotes(id, markdown)
			} catch (t: Throwable) {
				if (!t.isNotesCancellation()) {
					console.error("Failed to save block notes", t)
				}
			}
		}
	}

	private suspend fun persist(gen: Int, id: String, current: BlockNotesEditorHandle) {
		val markdown = try {
			current.getMarkdown()
		} catch (_: Throwable) {
			return
		}
		if (markdown == lastSaved) {
			if (gen == generation) {
				showSaved(null, markdown.isNotBlank())
			}
			return
		}
		val saved = try {
			Services.jobs.saveNotes(id, markdown)
		} catch (t: Throwable) {
			if (t.isNotesCancellation() || gen != generation || jobId != id) {
				return
			}
			statusText.content = "Could not save"
			Toast.error(t.message ?: "Could not save notes")
			return
		}
		if (gen != generation || jobId != id) {
			return
		}
		lastSaved = saved.markdown
		onHasNotes(saved.hasNotes)
		showSaved(saved.updatedMs, saved.hasNotes)
	}

	private fun showSaved(updatedMs: Long?, hasNotes: Boolean) {
		if (!hasNotes && (editor == null || editor?.isEmpty() != false)) {
			statusText.content = if (writable) "Notes" else "No notes"
			return
		}
		val whenText = updatedMs?.let { Date(it.toDouble()).toLocaleString() }
		statusText.content = if (whenText != null) "Saved · $whenText" else "Saved"
	}

	private fun applyTemplate(markdown: String) {
		val current = editor ?: return
		if (!writable) {
			return
		}
		current.setMarkdown(markdown)
		current.focus()
		onEditorChange()
	}

	private fun insertParameters() {
		val current = editor ?: return
		val text = parametersText()?.trim().orEmpty()
		if (text.isEmpty()) {
			Toast.info("This block has no parameters to insert")
			return
		}
		val fence = if (text.contains("```")) "~~~~" else "```"
		current.insertMarkdown("\n$fence\n$text\n$fence\n")
	}

	private fun downloadMarkdown() {
		val markdown = editor?.getMarkdown() ?: lastSaved
		downloadBlob(downloadFilename("md"), "text/markdown;charset=utf-8", markdown)
	}

	private fun downloadPdf() {
		val id = jobId ?: return
		val current = editor ?: return
		if (!writable) {
			return
		}
		pdfButton.disabled = true
		val gen = generation
		AppScope.launch {
			try {
				persist(gen, id, current)
				val url = Services.jobs.exportNotesPdf(id, current.getHTML())
				downloadUrl("$url?t=${Date.now()}", downloadFilename("pdf"))
			} catch (t: Throwable) {
				if (!t.isNotesCancellation()) {
					Toast.error(t.message ?: "Could not write the PDF")
				}
			} finally {
				pdfButton.disabled = false
			}
		}
	}

	private fun uploadImage(id: String, filename: String, base64: String, mediaType: String): Promise<String> =
		CoroutineScope(window.asCoroutineDispatcher()).promise {
			try {
				Services.jobs.uploadNoteImage(id, filename, mediaType, base64)
			} catch (t: Throwable) {
				if (!t.isNotesCancellation()) {
					Toast.error(t.message ?: "Could not save the image")
				}
				throw t
			}
		}

	private fun destroyEditor() {
		saveTask?.cancel()
		saveTask = null
		editor?.destroy()
		editor = null
	}

	private fun downloadBlob(filename: String, type: String, text: String) {
		val blob = Blob(arrayOf(text), BlobPropertyBag(type))
		val url = URL.createObjectURL(blob)
		downloadUrl(url, filename)
		URL.revokeObjectURL(url)
	}

	private fun downloadUrl(url: String, filename: String? = null) {
		val anchor = document.createElement("a") as HTMLAnchorElement
		anchor.href = url
		if (filename != null) {
			anchor.download = filename
		}
		document.body?.appendChild(anchor)
		anchor.click()
		anchor.remove()
	}

	private fun Throwable.isNotesCancellation(): Boolean {
		var current: Throwable? = this
		while (current != null) {
			if (current is CancellationException) {
				return true
			}
			if (current.message?.endsWith("was cancelled") == true) {
				return true
			}
			current = current.cause
		}
		return false
	}

	private data class NoteTemplate(val title: String, val markdown: String)

	companion object {
		private val TEMPLATES = listOf(
			NoteTemplate(
				"Decision",
				"""
				## Decision

				What I chose:

				Why:

				What I left out:
				""".trimIndent(),
			),
			NoteTemplate(
				"Failed run",
				"""
				## Failed run

				What I ran:

				What failed:

				What to try next:
				""".trimIndent(),
			),
			NoteTemplate(
				"Handoff notes",
				"""
				## Handoff

				Status:

				Next step:

				Open questions:
				""".trimIndent(),
			),
		)
	}
}


private external interface BlockNotesEditorHandle {
	fun getMarkdown(): String
	fun setMarkdown(markdown: String)
	fun getHTML(): String
	fun insertMarkdown(markdown: String)
	fun undo()
	fun redo()
	fun focus()
	fun destroy()
	fun setEditable(value: Boolean)
	fun isEmpty(): Boolean
}


private val blockNotesEditorModule: dynamic = require("block-notes-editor")

private fun createBlockNotesEditor(host: HTMLElement, options: dynamic): BlockNotesEditorHandle {
	val factory = blockNotesEditorModule.createBlockNotesEditor
		?: blockNotesEditorModule.default.createBlockNotesEditor
	return factory(host, options).unsafeCast<BlockNotesEditorHandle>()
}
