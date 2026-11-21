package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
import edu.duke.bartesaghi.micromon.components.forms.blockBarActionState
import edu.duke.bartesaghi.micromon.components.forms.enableClickIf
import edu.duke.bartesaghi.micromon.components.forms.onEnter
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.nodes.BlockStage
import edu.duke.bartesaghi.micromon.nodes.CompatibleWorkflow
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.nodes.WorkflowData
import edu.duke.bartesaghi.micromon.nodes.blockStage
import edu.duke.bartesaghi.micromon.nodes.compatibleWith
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.ProjectData
import edu.duke.bartesaghi.micromon.services.Services
import edu.duke.bartesaghi.micromon.views.admin.Admin
import io.kvision.core.Container
import io.kvision.dropdown.ddLink
import io.kvision.dropdown.dropDown
import io.kvision.dropdown.header
import io.kvision.dropdown.separator
import io.kvision.form.text.TextInput
import io.kvision.html.*
import io.kvision.modal.Modal
import kotlinx.coroutines.delay


/** Overflow kebab and Continue-with dropdown for the block page status bar. */
object BlockActionsMenu {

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
		BlockArgsForm.refreshBlockRunnableBarButtons = null

		fun afterRunnableChange() {
			if (syncRunnableWithRun) {
				onRunnableStateChanged()
			} else {
				AppScope.launch {
					delay(500)
					onRunnableStateChanged()
				}
			}
		}

		ProjectActions.addKebabButton(
			container,
			classes = setOf("row-actions-trigger", "project-actions-trigger", "block-action-btn-icon"),
			title = "Block actions",
		) {
			val state = blockBarActionState(project, node)
			val starred = job.jobId in Storage.starredBlockKeys
			buildList {
				add(RowActionsMenu.Item(
					if (starred) "Unstar" else "Star",
					if (starred) "fas fa-star" else "far fa-star",
				) {
					val keys = Storage.starredBlockKeys.toMutableSet()
					if (starred) {
						keys.remove(job.jobId)
					} else {
						keys.add(job.jobId)
					}
					Storage.starredBlockKeys = keys
					Storage.noteStarredBlocksChanged()
				})
				add(RowActionsMenu.Item("Rename", "fas fa-i-cursor", enabled = state.canRename) {
					showRename(job.name, onRename)
				})
				if (includeCopy) {
					add(RowActionsMenu.Item(
						"Copy block",
						"far fa-clone",
						enabled = project.canWrite() && node.onCopyClick != null,
					) {
						node.onCopyClick?.invoke()
					})
				}
				if (includeEdit) {
					add(RowActionsMenu.Item("Edit settings", "fas fa-edit") {
						if (onEdit != null) {
							onEdit()
						} else {
							BlockPaths.go(project, job.jobId, BlockPageTab.Parameters)
						}
					})
				}
				add(RowActionsMenu.Item("Get location", "fas fa-location-arrow") {
					PathPopup.show("${job.numberedName} filesystem location", job.common.path)
				})
				add(RowActionsMenu.Item("Make runnable", "fas fa-recycle", enabled = state.canMakeRunnable) {
					node.onMakeRunnableClick?.invoke()
					afterRunnableChange()
				})
				add(RowActionsMenu.Item("Make up-to-date", "fas fa-check-double", enabled = state.canMarkUpToDate) {
					node.onMakeUpToDateClick?.invoke()
					afterRunnableChange()
				})
				add(RowActionsMenu.Item("Delete files and data", "fas fa-eraser", enabled = state.canMutate) {
					node.onDeleteFilesClick?.invoke()
				})
				add(RowActionsMenu.Item("Delete", "fas fa-trash-alt", enabled = state.canMutate) {
					node.onDeleteClick?.invoke()
				})
			}
		}
	}

	private fun showRename(currentName: String, onRename: suspend (String) -> Unit) {
		val win = Modal(
			caption = "Rename",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup")
		)
		val nameText = TextInput(value = currentName)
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

	suspend fun defaultRename(node: Node, name: String) {
		node.baseJob = JobData.deserialize(Services.projects.renameJob(node.jobId, name))
	}

	data class AddBlockEntry(
		val outData: NodeConfig.Data,
		val inData: NodeConfig.Data,
		val inConfig: NodeConfig,
	)

	/**
	 * Downstream blocks that can consume [node]'s outputs — same set as the gallery / status-bar
	 * "Continue with" dropdown (via [NodeConfigs.findCompatibleConsumers]).
	 */
	fun listAddBlockEntries(node: Node): List<AddBlockEntry> {
		val outputDatas = node.config.outputs
		if (outputDatas.isEmpty()) {
			return emptyList()
		}

		val entries = mutableListOf<AddBlockEntry>()
		for (data in outputDatas) {
			entries.addAll(
				NodeConfigs.findCompatibleConsumers(node.config, data)
					.map { (cfg, input) -> AddBlockEntry(data, input, cfg) }
			)
		}
		// One entry per block. Prefer an exact-type input over a cross-type bridge
		// (e.g. MiLoPYP (train) matching both MiloCoordinates and MovieRefinement).
		return entries
			.sortedByDescending { it.inData.type == it.outData.type }
			.distinctBy { it.inConfig.configId }
	}

	/** Nested menu items for [listAddBlockEntries], grouped by stage within Regular / Legacy / Preview. */
	fun addBlockMenuChildren(
		node: Node,
		onCreate: (
			inConfig: NodeConfig,
			outNode: Node,
			outData: NodeConfig.Data,
			inData: NodeConfig.Data,
		) -> Unit,
		onCreateWorkflow: ((
			workflow: WorkflowData,
			outNode: Node,
			outData: NodeConfig.Data,
			inData: NodeConfig.Data,
		) -> Unit)? = null,
	): List<RowActionsMenu.Item> {
		val distinctEntries = listAddBlockEntries(node)
		val workflows = if (onCreateWorkflow != null) {
			WorkflowCatalog.peek().orEmpty().compatibleWith(node.config)
		} else {
			emptyList()
		}
		if (distinctEntries.isEmpty() && workflows.isEmpty()) {
			return emptyList()
		}

		val byStatus = distinctEntries.groupBy { it.inConfig.status }
		fun section(status: NodeConfig.NodeStatus) =
			byStatus[status].orEmpty()

		val regular = section(NodeConfig.NodeStatus.Regular)
		val legacy = section(NodeConfig.NodeStatus.Legacy)
		val preview = if (Admin.info.peek()?.debug == true) {
			section(NodeConfig.NodeStatus.Preview)
		} else {
			emptyList()
		}
		if (regular.isEmpty() && legacy.isEmpty() && preview.isEmpty() && workflows.isEmpty()) {
			return emptyList()
		}

		fun entryItem(entry: AddBlockEntry) = RowActionsMenu.Item(
			label = entry.inConfig.name,
			iconClass = entry.inConfig.clientInfo.type.iconClass,
			enabled = entry.inConfig.enabled,
		) {
			onCreate(entry.inConfig, node, entry.outData, entry.inData)
		}

		fun workflowItem(entry: CompatibleWorkflow) = RowActionsMenu.Item(
			label = entry.workflow.attachableTitle(),
			iconClass = "fas fa-forward",
		) {
			onCreateWorkflow?.invoke(entry.workflow, node, entry.outData, entry.inData)
		}

		fun MutableList<RowActionsMenu.Item>.addStageGrouped(entries: List<AddBlockEntry>) {
			val groups = BlockStage.group(entries, { it.inConfig.blockStage() }) { it.inConfig.name }
			for ((index, pair) in groups.withIndex()) {
				val (stage, group) = pair
				if (index > 0) {
					add(RowActionsMenu.Item("", "", isSeparator = true))
				}
				add(RowActionsMenu.Item(stage.displayName, "", isHeader = true))
				for (entry in group) {
					add(entryItem(entry))
				}
			}
		}

		return buildList {
			addStageGrouped(regular)
			if (workflows.isNotEmpty()) {
				if (isNotEmpty()) {
					add(RowActionsMenu.Item("", "", isSeparator = true))
				}
				add(RowActionsMenu.Item("Workflows", "", isHeader = true))
				for (entry in workflows) {
					add(workflowItem(entry))
				}
			}
			if (legacy.isNotEmpty()) {
				if (isNotEmpty()) {
					add(RowActionsMenu.Item("", "", isSeparator = true))
				}
				add(RowActionsMenu.Item("Legacy", "", isHeader = true))
				addStageGrouped(legacy)
			}
			if (preview.isNotEmpty()) {
				if (isNotEmpty()) {
					add(RowActionsMenu.Item("", "", isSeparator = true))
				}
				add(RowActionsMenu.Item("Preview", "", isHeader = true))
				addStageGrouped(preview)
			}
		}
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
		onCreateWorkflow: ((
			workflow: WorkflowData,
			outNode: Node,
			outData: NodeConfig.Data,
			inData: NodeConfig.Data,
		) -> Unit)? = null,
	) {
		if (!project.canWrite()) {
			return
		}

		val children = addBlockMenuChildren(node, onCreate, onCreateWorkflow)
		if (children.isEmpty()) {
			return
		}

		// Keep the existing Bootstrap dropdown UI for the status bar / host toolbars.
		val distinctEntries = listAddBlockEntries(node)
		val byStatus = distinctEntries.groupBy { it.inConfig.status }
		fun section(status: NodeConfig.NodeStatus) =
			byStatus[status].orEmpty()

		val regular = section(NodeConfig.NodeStatus.Regular)
		val legacy = section(NodeConfig.NodeStatus.Legacy)
		val preview = if (Admin.info.peek()?.debug == true) {
			section(NodeConfig.NodeStatus.Preview)
		} else {
			emptyList()
		}
		val workflows = if (onCreateWorkflow != null) {
			WorkflowCatalog.peek().orEmpty().compatibleWith(node.config)
		} else {
			emptyList()
		}

		container.dropDown("Continue with", icon = "fas fa-plus") {

			fun addEntry(entry: AddBlockEntry) {
				ddLink(entry.inConfig.name, icon = entry.inConfig.clientInfo.type.iconClass)
					.enableClickIf(entry.inConfig.enabled) {
						onCreate(entry.inConfig, node, entry.outData, entry.inData)
					}
			}

			fun addWorkflow(entry: CompatibleWorkflow) {
				ddLink(entry.workflow.attachableTitle(), icon = "fas fa-forward")
					.onClick {
						onCreateWorkflow?.invoke(entry.workflow, node, entry.outData, entry.inData)
					}
			}

			fun addStageGrouped(entries: List<AddBlockEntry>, leadSeparator: Boolean) {
				val groups = BlockStage.group(entries, { it.inConfig.blockStage() }) { it.inConfig.name }
				for ((index, pair) in groups.withIndex()) {
					val (stage, group) = pair
					if (leadSeparator || index > 0) {
						separator()
					}
					header(stage.displayName)
					for (entry in group) {
						addEntry(entry)
					}
				}
			}

			addStageGrouped(regular, leadSeparator = false)
			if (workflows.isNotEmpty()) {
				if (regular.isNotEmpty()) {
					separator()
				}
				header("Workflows")
				for (entry in workflows) {
					addWorkflow(entry)
				}
			}
			if (legacy.isNotEmpty()) {
				if (regular.isNotEmpty() || workflows.isNotEmpty()) {
					separator()
				}
				header("Legacy")
				addStageGrouped(legacy, leadSeparator = false)
			}
			if (preview.isNotEmpty()) {
				if (regular.isNotEmpty() || workflows.isNotEmpty() || legacy.isNotEmpty()) {
					separator()
				}
				header("Preview")
				addStageGrouped(preview, leadSeparator = false)
			}
		}
	}
}
