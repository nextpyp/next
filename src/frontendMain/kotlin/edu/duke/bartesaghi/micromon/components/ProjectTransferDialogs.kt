package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.ArgsForm
import edu.duke.bartesaghi.micromon.components.forms.CreateFolderChooser
import edu.duke.bartesaghi.micromon.components.forms.FileBrowser
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.nodes.TomographyPickingNodeConfig
import edu.duke.bartesaghi.micromon.pyp.MicromonArgs
import edu.duke.bartesaghi.micromon.services.ProjectData
import edu.duke.bartesaghi.micromon.services.ProjectExportPreview
import edu.duke.bartesaghi.micromon.services.ProjectExportRequest
import edu.duke.bartesaghi.micromon.services.ProjectImportPreview
import edu.duke.bartesaghi.micromon.services.ProjectImportRequest
import edu.duke.bartesaghi.micromon.services.ProjectTransferData
import edu.duke.bartesaghi.micromon.services.ProjectTransferMode
import edu.duke.bartesaghi.micromon.services.Services
import io.kvision.core.onEvent
import io.kvision.form.select.Select
import io.kvision.form.text.TextInput
import io.kvision.html.Button
import io.kvision.html.Div
import io.kvision.html.button
import io.kvision.html.div
import io.kvision.html.p
import io.kvision.modal.Modal
import io.kvision.toast.Toast
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.launch


class TransferCancelled : Exception("canceled")

/** The cluster-resource grid is wider than the compact export/import dialog. */
private fun Modal.showClusterForm(open: Boolean) {
	if (open) addCssClass("transfer-form-wide") else removeCssClass("transfer-form-wide")
}


/** One output a newly imported root block can be attached to. */
data class TransferAttachChoice(
	val jobId: String,
	val dataId: String,
	val label: String
)


object CopyBlocksDialog {

	data class Options(val copyFiles: Boolean, val copyParticlesToManual: Boolean, val slurmValues: String)

	suspend fun ask(blocks: List<Node>): Options? = suspendCoroutine { cont ->
		var resumed = false
		fun finish(value: Options?) {
			if (resumed) return
			resumed = true
			cont.resume(value)
		}
		val picking = blocks.any { it.config.id == TomographyPickingNodeConfig.ID }
		val win = Modal(
			"Copy ${blocks.size} block" + if (blocks.size == 1) "" else "s",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "transfer-form-popup")
		)
		val copyFiles = LabeledToggle(false, "Copy files and data")
		val particles = LabeledToggle(false, "Make automatically-picked particles editable")
		particles.enabled = false
		val slurm = ArgsForm(MicromonArgs.args, enabled = true)
		slurm.visible = false
		val slurmToggle = LabeledToggle(false, "Set cluster resources")
		slurmToggle.visible = false
		fun syncClusterForm() {
			slurmToggle.visible = copyFiles.value
			val open = copyFiles.value && slurmToggle.value
			slurm.visible = open
			win.showClusterForm(open)
		}
		copyFiles.onEvent {
			change = {
				particles.enabled = copyFiles.value && picking
				if (!copyFiles.value) {
					particles.value = false
					slurmToggle.value = false
				}
				syncClusterForm()
			}
		}
		slurmToggle.onEvent { change = { syncClusterForm() } }
		win.add(copyFiles)
		if (picking) win.add(particles)
		win.p(
			"Copying files keeps the block's previews, tables, and results. " +
				"Symlinks, including links to raw movies, are copied as links. " +
				"A large block can take a while; progress stays on screen."
		)
		win.add(slurmToggle)
		win.add(slurm)
		win.onEvent { hideBsModal = { finish(null) } }
		val go = Button("Copy").onClick {
			finish(Options(
				copyFiles = copyFiles.value,
				copyParticlesToManual = particles.value && picking,
				slurmValues = if (copyFiles.value && slurmToggle.value) slurm.value ?: "" else ""
			))
			win.hide()
		}
		win.addButton(go)
		win.show()
	}
}


class ProjectExportDialog(
	private val project: ProjectData,
	private var jobIds: List<String>,
	private val onStarted: (ProjectTransferData) -> Unit
) {
	private val preview = Div(classes = setOf("export-preview"))
	private var upstreamIds: List<String> = emptyList()

	fun show() {
		val win = Modal("Export blocks", escape = true, closeButton = true, classes = setOf("dashboard-popup", "transfer-form-popup"))
		val mode = LabeledToggle(false, "Metadata and previews only")
		val pack = LabeledToggle(false, "Pack into a single .tbz")
		val logs = LabeledToggle(false, "Include pipeline logs")
		val dest = TextInput()
		val name = TextInput(value = project.projectName)
		val slurm = ArgsForm(MicromonArgs.args, enabled = true)
		win.div(className = "export-options") {
			add(mode)
			add(pack)
			add(logs)
		}
		win.div(className = "export-field") {
			div("Folder", className = "export-label")
			div(className = "export-folder-row") {
				add(dest)
				button("Browse", className = "btn btn-sm").onClick {
					val task = FileBrowser.PickFolder(dest.value)
					FileBrowser(task).launch(dest.value) {
						dest.value = task.folder
					}
				}
			}
		}
		win.div(className = "export-field") {
			div("Name", className = "export-label")
			add(name)
		}
		win.add(preview)
		win.div(className = "export-upstream") {
			button("Add upstream blocks", className = "btn btn-sm").onClick {
				if (upstreamIds.isEmpty()) return@onClick
				jobIds = (jobIds + upstreamIds).distinct()
				loadPreview()
			}
		}
		val resources = LabeledToggle(false, "Set cluster resources")
		slurm.visible = false
		resources.onEvent { change = { slurm.visible = resources.value } }
		win.add(resources)
		win.add(slurm)
		val go = Button("Export", icon = "fas fa-file-export")
		go.onClick {
			val folder = dest.value?.trim().orEmpty()
			val bundle = name.value?.trim().orEmpty()
			if (folder.isEmpty() || bundle.isEmpty()) {
				Toast.error("Choose a folder and a name")
				return@onClick
			}
			go.disabled = true
			AppScope.launch {
				try {
					val transfer = Services.projectTransfers.startExport(ProjectExportRequest(
						userId = project.owner.id,
						projectId = project.projectId,
						jobIds = jobIds,
						mode = if (mode.value) ProjectTransferMode.Light else ProjectTransferMode.Full,
						destDir = folder,
						name = bundle,
						packTar = pack.value,
						includeLogs = logs.value,
						slurmValues = if (resources.value) slurm.value ?: "" else ""
					))
					win.hide()
					onStarted(transfer)
					Toast.info("Export started. ${transfer.bundlePath ?: ""}")
				} catch (t: Throwable) {
					preview.removeAll()
					preview.errorMessage(t)
				} finally {
					go.disabled = false
				}
			}
		}
		win.addButton(go)
		win.show()
		loadPreview()
	}

	private fun loadPreview() {
		preview.removeAll()
		preview.spanText("Looking at the selected blocks…")
		AppScope.launch {
			val result = try {
				Services.projectTransfers.previewExport(project.owner.id, project.projectId, jobIds)
			} catch (t: Throwable) {
				preview.removeAll()
				preview.errorMessage(t)
				return@launch
			}
			showPreview(result)
		}
	}

	private fun showPreview(result: ProjectExportPreview) {
		upstreamIds = result.upstream.map { it.jobId }
		preview.removeAll()
		preview.add(Div("${result.blocks.size} blocks", classes = setOf("export-preview-heading")))
		for (block in result.blocks) {
			preview.add(Div("B${block.jobNumber ?: "?"} ${block.name}"))
		}
		if (result.upstream.isNotEmpty()) {
			preview.add(Div("Not included, but used by the selection:", classes = setOf("export-preview-note")))
			for (block in result.upstream) {
				preview.add(Div("B${block.jobNumber ?: "?"} ${block.name}"))
			}
		}
		for (warning in result.warnings) preview.add(Div(warning, classes = setOf("export-preview-note")))
		if (result.externalRefs.isNotEmpty()) {
			preview.add(Div("Paths outside the project (kept as references):", classes = setOf("export-preview-note")))
			for (path in result.externalRefs) preview.add(Div(path))
		}
	}
}


class ProjectImportDialog(
	private val into: ProjectData?,
	private val attachChoices: List<TransferAttachChoice>,
	private val onStarted: (edu.duke.bartesaghi.micromon.services.ProjectImportResult) -> Unit
) {
	fun show() {
		val win = Modal(
			if (into == null) "Import Project" else "Import Blocks",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "transfer-form-popup")
		)
		val path = TextInput()
		val intoCurrent = LabeledToggle(into != null, "Import into this project")
		intoCurrent.visible = into != null
		val newName = TextInput()
		val preview = Div(classes = setOf("export-preview"))
		val attach = Select(options = listOf("" to "(leave unlinked)") + attachChoices.map {
			"${it.jobId}\t${it.dataId}" to it.label
		})
		val slurm = ArgsForm(MicromonArgs.args, enabled = true)
		val resources = LabeledToggle(false, "Set cluster resources")
		slurm.visible = false
		resources.onEvent { change = { slurm.visible = resources.value } }
		win.div(className = "export-field") {
			div("Bundle folder, .tbz, or .tar", className = "export-label")
			div(className = "export-folder-row") {
				add(path)
				button("Folder", className = "btn btn-sm").onClick {
					// only folders, and not the hidden staging folders an export leaves beside its bundle
					val task = FileBrowser.PickFolder(path.value, foldersOnly = true, hideDotEntries = true)
					FileBrowser(task).launch(path.value) { path.value = task.folder; load(path.value, preview) }
				}
				button("Archive", className = "btn btn-sm").onClick {
					// only bundles (.tbz, .tar, .tar.bz2), and not the hidden staging folders an export leaves beside them
					val task = FileBrowser.PickFile(path.value, filenameGlob = "*.tbz|*.tar|*.tar.bz2", hideDotEntries = true)
					FileBrowser(task).launch(path.value) { path.value = task.file; load(path.value, preview) }
				}
			}
		}
		win.div(className = "export-options") {
			add(intoCurrent)
		}
		val nameField = win.div(className = "export-field") {
			div("New project name", className = "export-label")
			add(newName)
		}
		val folderChooser = CreateFolderChooser()
		// The project name above is the folder name. Don't ask for it again.
		folderChooser.folderNameText.visible = false
		val folderToggle = LabeledToggle(
			value = false,
			label = "Choose folder location (advanced)",
		)
		val folderSection = Div(classes = setOf("create-project-advanced")).apply {
			visible = false
			add(folderChooser)
		}
		win.add(folderToggle)
		win.add(folderSection)
		val attachField = win.div(className = "export-field") {
			div("Connect unlinked blocks to", className = "export-label")
			add(attach)
		}
		fun syncTarget() {
			val here = into != null && intoCurrent.value
			nameField.visible = !here
			attachField.visible = here
			folderToggle.visible = !here
			folderSection.visible = !here && folderToggle.value
		}
		intoCurrent.onEvent { change = { syncTarget() } }
		folderToggle.onEvent { change = { syncTarget() } }
		syncTarget()
		newName.onEvent {
			input = {
				val name = newName.value ?: ""
				AppScope.launch {
					if (name.isNotBlank()) {
						folderChooser.setFolderName(Services.projects.suggestFolderName(name))
					} else {
						folderChooser.setFolderName("")
					}
				}
			}
		}
		AppScope.launch {
			folderChooser.value = Services.projects.pickFolder()
			folderChooser.setFolderName("")
		}
		win.add(preview)
		win.add(resources)
		win.add(slurm)
		path.onEvent { change = { load(path.value, preview) } }
		val go = Button("Import", icon = "fas fa-file-import")
		go.onClick {
			val source = path.value?.trim().orEmpty()
			if (source.isEmpty()) {
				Toast.error("Choose a bundle")
				return@onClick
			}
			val choice = attach.value?.split('\t')
			val creating = into == null || !intoCurrent.value
			go.disabled = true
			AppScope.launch {
				try {
					val result = Services.projectTransfers.startImport(ProjectImportRequest(
						sourcePath = source,
						targetUserId = if (intoCurrent.value) into?.owner?.id else null,
						targetProjectId = if (intoCurrent.value) into?.projectId else null,
						newProjectName = if (intoCurrent.value) null else newName.value?.trim(),
						projectPath = if (creating) folderChooser.value?.takeIf { it.isNotBlank() } else null,
						attachJobId = choice?.getOrNull(0)?.ifBlank { null },
						attachDataId = choice?.getOrNull(1)?.ifBlank { null },
						slurmValues = if (resources.value) slurm.value ?: "" else ""
					))
					win.hide()
					onStarted(result)
					Toast.info("Import started")
				} catch (t: Throwable) {
					preview.removeAll()
					preview.errorMessage(t)
				} finally {
					go.disabled = false
				}
			}
		}
		win.addButton(go)
		win.show()
	}

	private fun load(path: String?, preview: Div) {
		val source = path?.trim().orEmpty()
		if (source.isEmpty()) return
		preview.removeAll()
		preview.spanText("Reading the bundle…")
		AppScope.launch {
			val result = try {
				Services.projectTransfers.previewImport(source)
			} catch (t: Throwable) {
				preview.removeAll()
				preview.errorMessage(t)
				return@launch
			}
			show(preview, result)
		}
	}

	private fun show(preview: Div, result: ProjectImportPreview) {
		preview.removeAll()
		preview.add(Div("${result.sourceProjectName} · ${result.blocks.size} blocks · ${result.mode}", classes = setOf("export-preview-heading")))
		for (block in result.blocks) preview.add(Div("${block.name} (${block.configId})"))
		for (warning in result.warnings) preview.add(Div(warning, classes = setOf("export-preview-note")))
		if (result.unknownBlockTypes.isNotEmpty()) {
			preview.add(Div("Unknown block types: ${result.unknownBlockTypes.joinToString(", ")}", classes = setOf("export-preview-note")))
		}
	}
}

private fun Div.spanText(text: String) {
	removeAll()
	add(io.kvision.html.Span(text))
}
