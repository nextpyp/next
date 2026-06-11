package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.enableClickIf
import edu.duke.bartesaghi.micromon.components.forms.wireBlockBarRunnableButtons
import edu.duke.bartesaghi.micromon.components.forms.onEnter
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.ProjectData
import edu.duke.bartesaghi.micromon.services.Services
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.form.text.TextInput
import io.kvision.html.*
import io.kvision.modal.Modal
import kotlinx.coroutines.delay
import org.w3c.dom.events.MouseEvent


/** Icon and text action buttons shared by the gallery context menu and block view status bar. */
object BlockActionsMenu {

	private fun Container.actionButton(
		label: String = "",
		icon: String? = null,
		block: Button.() -> Unit = {},
	): Button = button(label, icon = icon).apply {
		addCssClass(if (label.isEmpty()) "block-action-btn-icon" else "block-action-btn")
		block()
	}

	fun build(
		container: Container,
		project: ProjectData,
		node: Node,
		onRename: suspend (String) -> Unit,
		onRunnableStateChanged: () -> Unit = {},
		syncRunnableWithRun: Boolean = false,
		includeCopy: Boolean = true,
		includeEdit: Boolean = true,
		onEdit: (() -> Unit)? = null,
	) {
		val job = node.baseJob

		fun stopBarDismiss(event: MouseEvent) {
			event.stopPropagation()
		}

		container.actionButton(icon = "fas fa-i-cursor") {
			title = "Rename this block"
			onEvent { mousedown = ::stopBarDismiss }
			enableClickIf(project.canWrite()) {
				val win = Modal(
					caption = "Rename",
					escape = true,
					closeButton = true,
					classes = setOf("dashboard-popup")
				)
				val nameText = TextInput(value = job.name)
				win.add(nameText)
				val renameButton = Button("Rename")
				win.addButton(renameButton)

				fun submit() {
					val name = nameText.value ?: return
					win.hide()
					AppScope.launch {
						onRename(name)
					}
				}
				renameButton.onClick { submit() }
				nameText.onEnter { submit() }
				win.show()
			}
		}

		if (includeCopy) {
			container.actionButton(icon = "far fa-clone") {
				title = "Make a copy of this block"
				onEvent { mousedown = ::stopBarDismiss }
				enableClickIf(project.canWrite() && node.onCopyClick != null) {
					node.onCopyClick?.invoke()
				}
			}
		}

		if (includeEdit) {
			container.actionButton(icon = "fas fa-edit") {
				title = "Edit this block's settings"
				onEvent { mousedown = ::stopBarDismiss }
				onClick {
					stopBarDismiss(it)
					if (onEdit != null) {
						onEdit()
					} else {
						BlockPaths.go(project, job.jobId, BlockPageTab.Parameters)
					}
				}
			}
		}

		container.add(PathPopup.button("${job.numberedName} filesystem location", job.common.path).apply {
			addCssClass("block-action-btn-icon")
			onEvent { mousedown = ::stopBarDismiss }
		})

		val makeRunnableButton = container.actionButton(icon = "fas fa-recycle") {
			onEvent { mousedown = ::stopBarDismiss }
		}
		val markUpToDateButton = container.actionButton(icon = "fas fa-check-double") {
			onEvent { mousedown = ::stopBarDismiss }
		}
		val deleteFilesButton = container.actionButton(icon = "fas fa-eraser") {
			onEvent { mousedown = ::stopBarDismiss }
		}
		val deleteBlockButton = container.actionButton(icon = "fas fa-trash") {
			onEvent { mousedown = ::stopBarDismiss }
		}
		if (syncRunnableWithRun) {
			wireBlockBarRunnableButtons(
				project = project,
				makeRunnable = makeRunnableButton,
				markUpToDate = markUpToDateButton,
				onMakeRunnable = {
					node.onMakeRunnableClick?.invoke()
					onRunnableStateChanged()
				},
				onMarkUpToDate = {
					node.onMakeUpToDateClick?.invoke()
					onRunnableStateChanged()
				},
				deleteFiles = deleteFilesButton,
				onDeleteFiles = { node.onDeleteFilesClick?.invoke() },
				deleteBlock = deleteBlockButton,
				onDelete = { node.onDeleteClick?.invoke() },
			)
		} else {
			makeRunnableButton.apply {
				title = "Make this block runnable"
				enableClickIf(project.canWrite() && !job.common.stale) {
					node.onMakeRunnableClick?.invoke()
					AppScope.launch {
						delay(500)
						onRunnableStateChanged()
					}
				}
			}
			markUpToDateButton.apply {
				title = "Mark this block as up to date"
				enableClickIf(project.canWrite() && job.common.stale) {
					node.onMakeUpToDateClick?.invoke()
					AppScope.launch {
						delay(500)
						onRunnableStateChanged()
					}
				}
			}
			deleteFilesButton.apply {
				title = "Delete files and data produced by this block, but keep the block configuration"
				enableClickIf(project.canWrite()) {
					node.onDeleteFilesClick?.invoke()
				}
			}
			deleteBlockButton.apply {
				title = "Delete this block"
				enableClickIf(project.canWrite()) {
					node.onDeleteClick?.invoke()
				}
			}
		}
	}

	suspend fun defaultRename(node: Node, name: String) {
		node.baseJob = JobData.deserialize(Services.projects.renameJob(node.jobId, name))
	}
}
