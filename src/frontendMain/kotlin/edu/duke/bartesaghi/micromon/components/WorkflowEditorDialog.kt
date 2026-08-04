package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.nodes.WorkflowData
import edu.duke.bartesaghi.micromon.nodes.WorkflowEditArgChoice
import edu.duke.bartesaghi.micromon.nodes.WorkflowEditArgPreview
import edu.duke.bartesaghi.micromon.nodes.WorkflowEditBlockPreview
import edu.duke.bartesaghi.micromon.nodes.WorkflowEditBlockUpdate
import edu.duke.bartesaghi.micromon.nodes.WorkflowEditPreview
import edu.duke.bartesaghi.micromon.nodes.WorkflowType
import edu.duke.bartesaghi.micromon.nodes.WorkflowUpdateRequest
import edu.duke.bartesaghi.micromon.services.Services
import io.kvision.core.onEvent
import io.kvision.form.select.SelectInput
import io.kvision.form.select.simpleSelect
import io.kvision.form.text.TextInput
import io.kvision.form.text.text
import io.kvision.form.text.textArea
import io.kvision.html.Button
import io.kvision.html.button
import io.kvision.html.div
import io.kvision.html.h1
import io.kvision.html.p
import io.kvision.html.span
import io.kvision.modal.Modal
import io.kvision.toast.Toast


/**
 * Full template editor for a user-owned workflow: metadata + per-block Ask / Auto / Keep.
 * Topology (block types, parents, order) stays fixed.
 */
class WorkflowEditorDialog(
	private val ownerUserId: String,
	private val workflowId: String
) {

	private enum class ArgMode(val id: String, val label: String) {
		Ask("ask", "Ask at import"),
		Auto("auto", "Use auto"),
		Keep("keep", "Keep value");

		companion object {
			operator fun get(id: String?): ArgMode =
				values().find { it.id == id } ?: Keep

			fun optionsFor(supportsAuto: Boolean): List<Pair<String, String>> =
				if (supportsAuto) values().map { it.id to it.label }
				else listOf(Ask, Keep).map { it.id to it.label }
		}
	}

	private class ArgRowState(
		val preview: WorkflowEditArgPreview,
		val modeSelect: SelectInput,
		val valueInput: TextInput
	) {
		fun choice(): WorkflowEditArgChoice {
			val mode = ArgMode[modeSelect.value]
			return WorkflowEditArgChoice(
				argFullId = preview.argFullId,
				mode = mode.id,
				value = when (mode) {
					ArgMode.Keep -> valueInput.value
					ArgMode.Auto -> "auto"
					ArgMode.Ask -> null
				}
			)
		}

		fun syncValueEnabled() {
			val mode = ArgMode[modeSelect.value]
			valueInput.disabled = mode != ArgMode.Keep
			if (mode == ArgMode.Auto) {
				valueInput.value = "auto"
			} else if (mode == ArgMode.Ask) {
				// leave value for when user switches back to Keep
			}
		}
	}

	private class BlockState(
		val preview: WorkflowEditBlockPreview,
		var name: String?,
		val args: List<ArgRowState>
	)

	fun show(onSaved: (WorkflowData) -> Unit = {}) {
		val win = Modal(
			caption = "Edit workflow template",
			escape = true,
			closeButton = true,
			classes = setOf(
				"dashboard-popup",
				"max-height-dialog",
				"workflow-form-popup",
				"workflow-editor-popup"
			)
		)

		val loading = win.loading("Loading template ...")
		win.show()

		AppScope.launch {
			val preview = try {
				Services.projects.editWorkflowPreview(ownerUserId, workflowId)
			} catch (t: Throwable) {
				win.remove(loading)
				win.errorMessage(t)
				return@launch
			}
			win.remove(loading)
			buildForm(win, preview, onSaved)
		}
	}

	private fun buildForm(win: Modal, preview: WorkflowEditPreview, onSaved: (WorkflowData) -> Unit) {
		val nameText = win.text(label = "Name", value = preview.name)
		val descriptionText = win.textArea(label = "Description", value = preview.description.orEmpty()) {
			rows = 2
		}
		val typeSelect = win.simpleSelect(
			label = "Type",
			options = WorkflowType.values().map { it.id to it.displayName },
			value = preview.type.id
		)

		win.p(
			"Choose Ask / Auto / Keep for each argument. Block types and order are fixed; rename a block on the right.",
			classes = setOf("workflow-export-hint")
		)

		val blockStates = preview.blocks.map { block ->
			BlockState(
				preview = block,
				name = block.name,
				args = block.args.map { arg ->
					val modeSelect = SelectInput(
						options = ArgMode.optionsFor(arg.supportsAuto),
						value = when {
							arg.mode == "auto" && arg.supportsAuto -> ArgMode.Auto.id
							arg.mode == "ask" -> ArgMode.Ask.id
							else -> ArgMode.Keep.id
						},
						classes = setOf("workflow-editor-arg-mode")
					)
					val valueInput = TextInput(classes = setOf("workflow-editor-arg-value")).apply {
						value = arg.valueDisplay.orEmpty()
						placeholder = "Value"
					}
					ArgRowState(arg, modeSelect, valueInput).also { row ->
						row.syncValueEnabled()
						modeSelect.onEvent {
							change = { row.syncValueEnabled() }
						}
					}
				}
			)
		}

		var selectedIndex = 0
		val body = win.div(classes = setOf("workflow-editor-body"))
		val listHost = body.div(classes = setOf("workflow-editor-block-list"))
		val detailHost = body.div(classes = setOf("workflow-editor-block-detail"))

		lateinit var renderList: () -> Unit
		lateinit var renderDetail: () -> Unit

		renderDetail = {
			detailHost.removeAll()
			val state = blockStates.getOrNull(selectedIndex)
			if (state == null) {
				detailHost.p("Select a block.", classes = setOf("empty"))
			} else {
				val block = state.preview
				detailHost.h1(block.name ?: block.instanceId)
				detailHost.span(
					buildString {
						append(block.blockId)
						append(" · ")
						append(block.instanceId)
						block.parentInstanceId?.let {
							append(" · parent ")
							append(it)
						}
					},
					classes = setOf("workflow-editor-block-meta")
				)
				val nameInput = TextInput(classes = setOf("workflow-editor-block-name")).apply {
					value = state.name.orEmpty()
					placeholder = "Display name"
				}
				nameInput.onEvent {
					input = {
						state.name = nameInput.value?.trim()?.takeIf { it.isNotEmpty() }
						renderList()
					}
					change = {
						state.name = nameInput.value?.trim()?.takeIf { it.isNotEmpty() }
						renderList()
					}
				}
				detailHost.div(classes = setOf("workflow-editor-block-name-row")) {
					span("Display name", classes = setOf("workflow-editor-field-label"))
					add(nameInput)
				}

				if (state.args.isEmpty()) {
					detailHost.p("No arguments on this block.", classes = setOf("empty"))
				} else {
					detailHost.div(classes = setOf("workflow-editor-args")) {
						for (row in state.args) {
							div(classes = setOf("workflow-editor-arg-row")) {
								div(classes = setOf("workflow-editor-arg-label")) {
									span(row.preview.displayName, classes = setOf("workflow-editor-arg-name"))
									span(row.preview.argFullId, classes = setOf("workflow-editor-arg-id"))
								}
								add(row.modeSelect)
								add(row.valueInput)
							}
						}
					}
				}
			}
		}

		renderList = {
			listHost.removeAll()
			listHost.span("Blocks", classes = setOf("workflow-editor-list-title"))
			blockStates.forEachIndexed { index, state ->
				val block = state.preview
				val label = state.name?.takeIf { it.isNotEmpty() } ?: block.instanceId
				val classes = buildSet {
					add("workflow-editor-block-btn")
					if (index == selectedIndex) add("active")
				}
				val btn = listHost.button(text = label, classes = classes)
				btn.title = "${block.blockId} (${block.instanceId})"
				btn.onClick {
					selectedIndex = index
					renderList()
					renderDetail()
				}
			}
		}

		renderList()
		renderDetail()

		val saveButton = Button("Save", icon = "fas fa-save")
		saveButton.onClick {
			val name = nameText.value?.trim().orEmpty()
			if (name.isEmpty()) {
				Toast.error("Please enter a workflow name")
				return@onClick
			}
			saveButton.disabled = true
			AppScope.launch {
				try {
					val updated = Services.projects.updateWorkflow(
						WorkflowUpdateRequest(
							ownerUserId = preview.ownerUserId,
							workflowId = preview.workflowId,
							name = name,
							description = descriptionText.value,
							type = typeSelect.value ?: preview.type.id,
							blocks = blockStates.map { state ->
								WorkflowEditBlockUpdate(
									instanceId = state.preview.instanceId,
									name = state.name,
									args = state.args.map { it.choice() }
								)
							}
						)
					)
					win.hide()
					Toast.success("Saved workflow \"${updated.name}\"")
					onSaved(updated)
				} catch (t: Throwable) {
					t.printStackTrace()
					Toast.error("Save failed:", t.message ?: "(unknown reason)")
					saveButton.disabled = false
				}
			}
		}
		win.addButton(saveButton)
	}
}
