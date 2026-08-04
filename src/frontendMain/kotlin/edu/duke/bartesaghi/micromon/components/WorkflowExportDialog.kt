package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.nodes.WorkflowAskArgRef
import edu.duke.bartesaghi.micromon.nodes.WorkflowData
import edu.duke.bartesaghi.micromon.nodes.WorkflowExportArgPreview
import edu.duke.bartesaghi.micromon.nodes.WorkflowExportPreview
import edu.duke.bartesaghi.micromon.nodes.WorkflowExportRequest
import edu.duke.bartesaghi.micromon.nodes.WorkflowType
import edu.duke.bartesaghi.micromon.services.ProjectData
import edu.duke.bartesaghi.micromon.services.Services
import io.kvision.form.select.SelectInput
import io.kvision.form.select.simpleSelect
import io.kvision.form.text.text
import io.kvision.form.text.textArea
import io.kvision.html.Button
import io.kvision.html.div
import io.kvision.html.h1
import io.kvision.html.p
import io.kvision.html.span
import io.kvision.modal.Modal
import io.kvision.toast.Toast


class WorkflowExportDialog(
	private val project: ProjectData,
	private val jobIds: List<String>
) {

	private enum class ArgMode(val id: String, val label: String) {
		Ask("ask", "Ask at import"),
		Auto("auto", "Use auto"),
		Keep("keep", "Keep current value");

		companion object {
			operator fun get(id: String?): ArgMode =
				values().find { it.id == id } ?: Keep
		}
	}

	private sealed class ArgChoice {
		class Toggle(val arg: WorkflowExportArgPreview, val toggle: LabeledToggle) : ArgChoice()
		class ModeSelect(val arg: WorkflowExportArgPreview, val select: SelectInput) : ArgChoice()
	}

	fun show(onExported: (WorkflowData) -> Unit = {}) {

		val win = Modal(
			caption = "Export as workflow",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "max-height-dialog", "workflow-form-popup", "workflow-export-popup")
		)

		val loading = win.loading("Preparing export ...")
		win.show()

		AppScope.launch {

			val preview = try {
				Services.projects.previewExportWorkflow(project.owner.id, project.projectId, jobIds)
			} catch (t: Throwable) {
				win.remove(loading)
				win.errorMessage(t)
				return@launch
			}
			win.remove(loading)

			buildForm(win, preview, onExported)
		}
	}

	private fun buildForm(win: Modal, preview: WorkflowExportPreview, onExported: (WorkflowData) -> Unit) {

		val nameText = win.text(label = "Name") {
			placeholder = "Workflow name"
		}
		val descriptionText = win.textArea(label = "Description") {
			placeholder = "Optional description"
			rows = 3
		}
		val typeSelect = win.simpleSelect(
			label = "Type",
			options = WorkflowType.values().map { it.id to it.displayName },
			value = preview.inferredType.id
		)

		win.h1("Ask at import")
		win.p(
			"Choose how to handle each argument when someone imports this workflow. " +
				"Path arguments start as Ask; initial models and par files can use Auto.",
			classes = setOf("workflow-export-hint")
		)

		val choices = ArrayList<ArgChoice>()
		val argsHost = win.div(classes = setOf("workflow-export-args"))
		for (block in preview.blocks) {
			argsHost.div(classes = setOf("workflow-export-block")) {
				span("${block.name} (${block.blockId})", classes = setOf("workflow-export-block-title"))
				if (block.args.isEmpty()) {
					p("No saved arguments on this block.", classes = setOf("empty"))
				} else {
					for (arg in block.args) {
						val label = buildString {
							append(arg.displayName)
							append(" (")
							append(arg.argFullId)
							append(')')
							arg.valueDisplay?.takeIf { it.isNotBlank() }?.let {
								append(" = ")
								append(it.take(80))
								if (it.length > 80) append('…')
							}
						}
						if (arg.supportsAuto) {
							div(classes = setOf("workflow-export-arg-mode")) {
								span(label, classes = setOf("workflow-export-arg-mode-label"))
								val select = SelectInput(
									options = ArgMode.values().map { it.id to it.label },
									value = ArgMode.Auto.id,
									classes = setOf("workflow-export-arg-mode-select")
								)
								add(select)
								choices.add(ArgChoice.ModeSelect(arg, select))
							}
						} else {
							val toggle = LabeledToggle(
								value = arg.defaultAsk,
								label = label,
								title = "Ask for this argument when importing",
								classes = setOf("labeled-toggle", "workflow-export-arg-toggle")
							)
							choices.add(ArgChoice.Toggle(arg, toggle))
							add(toggle)
						}
					}
				}
			}
		}

		val exportButton = Button("Export", icon = "fas fa-file-export")
		exportButton.onClick {

			val name = nameText.value?.trim().orEmpty()
			if (name.isEmpty()) {
				Toast.error("Please enter a workflow name")
				return@onClick
			}
			val typeId = typeSelect.value
				?: preview.inferredType.id

			exportButton.disabled = true
			AppScope.launch {
				try {
					val askArgs = ArrayList<WorkflowAskArgRef>()
					val autoArgs = ArrayList<WorkflowAskArgRef>()
					for (choice in choices) {
						when (choice) {
							is ArgChoice.Toggle -> {
								if (choice.toggle.value) {
									askArgs.add(WorkflowAskArgRef(choice.arg.instanceId, choice.arg.argFullId))
								}
							}
							is ArgChoice.ModeSelect -> {
								when (ArgMode[choice.select.value]) {
									ArgMode.Ask -> askArgs.add(WorkflowAskArgRef(choice.arg.instanceId, choice.arg.argFullId))
									ArgMode.Auto -> autoArgs.add(WorkflowAskArgRef(choice.arg.instanceId, choice.arg.argFullId))
									ArgMode.Keep -> Unit
								}
							}
						}
					}

					val created = Services.projects.exportWorkflow(
						WorkflowExportRequest(
							userId = project.owner.id,
							projectId = project.projectId,
							jobIds = jobIds,
							name = name,
							description = descriptionText.value,
							type = typeId,
							askArgs = askArgs,
							autoArgs = autoArgs
						)
					)
					win.hide()
					Toast.success("Exported workflow \"${created.name}\"")
					onExported(created)
				} catch (t: Throwable) {
					t.printStackTrace()
					Toast.error("Export failed:", t.message ?: "(unknown reason)")
					exportButton.disabled = false
				}
			}
		}
		win.addButton(exportButton)
	}
}
