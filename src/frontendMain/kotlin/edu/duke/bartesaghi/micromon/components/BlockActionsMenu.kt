package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.enableClickIf
import edu.duke.bartesaghi.micromon.components.forms.wireBlockBarRunnableButtons
import edu.duke.bartesaghi.micromon.components.forms.onEnter
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.nodes.TomographyMiloEvalNodeConfig
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.ProjectData
import edu.duke.bartesaghi.micromon.services.Services
import edu.duke.bartesaghi.micromon.views.admin.Admin
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.dropdown.ddLink
import io.kvision.dropdown.dropDown
import io.kvision.dropdown.header
import io.kvision.dropdown.separator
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

	data class AddBlockEntry(
		val outData: NodeConfig.Data,
		val inData: NodeConfig.Data,
		val inConfig: NodeConfig,
	)

	/**
	 * Downstream blocks that can consume [node]'s outputs — same set as the gallery / status-bar
	 * "Add Block" dropdown (all statuses, plus the MiLoPYP special case).
	 */
	fun listAddBlockEntries(node: Node): List<AddBlockEntry> {
		val outputDatas = node.config.outputs
		if (outputDatas.isEmpty()) {
			return emptyList()
		}

		val entries = mutableListOf<AddBlockEntry>()
		for (data in outputDatas) {
			val primary = NodeConfigs.findNodesUsing(data).flatMap { (cfg, usingInputs) ->
				usingInputs.map { input -> AddBlockEntry(data, input, cfg) }
			}
			// MiLoPYP (eval) exposes one connector (MiloCoordinates) but also feeds blocks that only
			// import MovieRefinement (e.g. Particle picking eval).
			val rows = if (node.config.id == TomographyMiloEvalNodeConfig.ID && data.id == TomographyMiloEvalNodeConfig.coordinates.id) {
				val primaryConfigIds = primary.map { it.inConfig.id }.toSet()
				val movieRefinementOnly = NodeConfigs.nodes.flatMap { cfg ->
					if (cfg.id in primaryConfigIds) {
						emptyList()
					} else {
						cfg.findInputs(NodeConfig.Data.Type.MovieRefinement).map { input -> AddBlockEntry(data, input, cfg) }
					}
				}
				(primary + movieRefinementOnly).distinctBy { it.inConfig.id }
			} else {
				primary
			}
			entries.addAll(rows)
		}
		return entries.distinctBy { it.inConfig.configId }
	}

	/** Nested menu items for [listAddBlockEntries], grouped Regular / Legacy / Preview. */
	fun addBlockMenuChildren(
		node: Node,
		onCreate: (
			inConfig: NodeConfig,
			outNode: Node,
			outData: NodeConfig.Data,
			inData: NodeConfig.Data,
		) -> Unit,
	): List<RowActionsMenu.Item> {
		val distinctEntries = listAddBlockEntries(node)
		if (distinctEntries.isEmpty()) {
			return emptyList()
		}

		val byStatus = distinctEntries.groupBy { it.inConfig.status }
		fun section(status: NodeConfig.NodeStatus) =
			byStatus[status].orEmpty().sortedBy { it.inConfig.name }

		val regular = section(NodeConfig.NodeStatus.Regular)
		val legacy = section(NodeConfig.NodeStatus.Legacy)
		val preview = if (Admin.info.peek()?.debug == true) {
			section(NodeConfig.NodeStatus.Preview)
		} else {
			emptyList()
		}
		if (regular.isEmpty() && legacy.isEmpty() && preview.isEmpty()) {
			return emptyList()
		}

		fun entryItem(entry: AddBlockEntry) = RowActionsMenu.Item(
			label = entry.inConfig.name,
			iconClass = entry.inConfig.clientInfo.type.iconClass,
			enabled = entry.inConfig.enabled,
		) {
			onCreate(entry.inConfig, node, entry.outData, entry.inData)
		}

		return buildList {
			for (entry in regular) {
				add(entryItem(entry))
			}
			if (legacy.isNotEmpty()) {
				if (regular.isNotEmpty()) {
					add(RowActionsMenu.Item("", "", isSeparator = true))
				}
				add(RowActionsMenu.Item("Legacy", "", isHeader = true))
				for (entry in legacy) {
					add(entryItem(entry))
				}
			}
			if (preview.isNotEmpty()) {
				if (regular.isNotEmpty() || legacy.isNotEmpty()) {
					add(RowActionsMenu.Item("", "", isSeparator = true))
				}
				add(RowActionsMenu.Item("Preview", "", isHeader = true))
				for (entry in preview) {
					add(entryItem(entry))
				}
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
	) {
		if (!project.canWrite()) {
			return
		}

		val children = addBlockMenuChildren(node, onCreate)
		if (children.isEmpty()) {
			return
		}

		// Keep the existing Bootstrap dropdown UI for the status bar / host toolbars.
		val distinctEntries = listAddBlockEntries(node)
		val byStatus = distinctEntries.groupBy { it.inConfig.status }
		fun section(status: NodeConfig.NodeStatus) =
			byStatus[status].orEmpty().sortedBy { it.inConfig.name }

		val regular = section(NodeConfig.NodeStatus.Regular)
		val legacy = section(NodeConfig.NodeStatus.Legacy)
		val preview = if (Admin.info.peek()?.debug == true) {
			section(NodeConfig.NodeStatus.Preview)
		} else {
			emptyList()
		}

		container.dropDown("Add Block", icon = "fas fa-plus") {

			fun addEntry(entry: AddBlockEntry) {
				ddLink(entry.inConfig.name, icon = entry.inConfig.clientInfo.type.iconClass)
					.enableClickIf(entry.inConfig.enabled) {
						onCreate(entry.inConfig, node, entry.outData, entry.inData)
					}
			}

			for (entry in regular) {
				addEntry(entry)
			}
			if (legacy.isNotEmpty()) {
				if (regular.isNotEmpty()) {
					separator()
				}
				header("Legacy")
				for (entry in legacy) {
					addEntry(entry)
				}
			}
			if (preview.isNotEmpty()) {
				if (regular.isNotEmpty() || legacy.isNotEmpty()) {
					separator()
				}
				header("Preview")
				for (entry in preview) {
					addEntry(entry)
				}
			}
		}
	}
}
