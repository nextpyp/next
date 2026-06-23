package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.enableClickIf
import edu.duke.bartesaghi.micromon.components.forms.wireBlockBarRunnableButtons
import edu.duke.bartesaghi.micromon.components.forms.onEnter
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.ProjectData
import edu.duke.bartesaghi.micromon.services.Services
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.dropdown.ddLink
import io.kvision.dropdown.dropDown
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
		wireBlockBarRunnableButtons(
			project = project,
			node = node,
			makeRunnable = makeRunnableButton,
			markUpToDate = markUpToDateButton,
			onMakeRunnable = {
				node.onMakeRunnableClick?.invoke()
				if (syncRunnableWithRun) {
					onRunnableStateChanged()
				} else {
					AppScope.launch {
						delay(500)
						onRunnableStateChanged()
					}
				}
			},
			onMarkUpToDate = {
				node.onMakeUpToDateClick?.invoke()
				if (syncRunnableWithRun) {
					onRunnableStateChanged()
				} else {
					AppScope.launch {
						delay(500)
						onRunnableStateChanged()
					}
				}
			},
			deleteFiles = deleteFilesButton,
			onDeleteFiles = { node.onDeleteFilesClick?.invoke() },
			deleteBlock = deleteBlockButton,
			onDelete = { node.onDeleteClick?.invoke() },
		)
	}

	suspend fun defaultRename(node: Node, name: String) {
		node.baseJob = JobData.deserialize(Services.projects.renameJob(node.jobId, name))
	}

	/** Dropdown to create a new block downstream of [node], matching the gallery context menu. */
	fun buildAddBlockDropdown(
		container: Container,
		project: ProjectData,
		node: Node,
		onCreate: (
			inConfig: NodeConfig,
			outNode: Node,
			outData: NodeConfig.Data,
			inData: NodeConfig.Data,
		) -> Unit,
	) {
		val outputDatas = node.config.outputs
		if (outputDatas.isEmpty() || !project.canWrite()) {
			return
		}

		data class AddBlockEntry(
			val outData: NodeConfig.Data,
			val inData: NodeConfig.Data,
			val inConfig: NodeConfig,
		)

		val entries = mutableListOf<AddBlockEntry>()
		for (data in outputDatas) {
			for ((nodeConfig, usingInputs) in NodeConfigs.findNodesUsing(data)) {
				if (nodeConfig.enabled && nodeConfig.status == NodeConfig.NodeStatus.Regular) {
					entries.add(AddBlockEntry(data, usingInputs.first(), nodeConfig))
				}
			}
		}
		if (entries.isEmpty()) {
			return
		}

		container.dropDown("Add Block", icon = "fas fa-plus") {
			for (entry in entries.distinctBy { it.inConfig.configId }.sortedBy { it.inConfig.name }) {
				ddLink(entry.inConfig.name, icon = entry.inConfig.clientInfo.type.iconClass).onClick {
					onCreate(entry.inConfig, node, entry.outData, entry.inData)
				}
			}
		}
	}
}
