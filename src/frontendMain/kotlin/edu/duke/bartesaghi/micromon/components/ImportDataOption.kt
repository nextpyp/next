package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Session
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.iconStyled
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.WorkflowData
import edu.duke.bartesaghi.micromon.nodes.WorkflowSource
import edu.duke.bartesaghi.micromon.onClick
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.html.div
import io.kvision.html.span


internal data class ImportDataOptionInfo(
	val title: String,
	val description: String,
	val icon: String
)


object ImportDataOptions {

	private val byNodeId = mapOf(
		"sp-rawdata" to ImportDataOptionInfo(
			title = "Raw Data",
			description = "Import micrographs or movie frames from disk.",
			icon = "fas fa-film"
		),
		"sp-merge" to ImportDataOptionInfo(
			title = "From nextPYP",
			description = "Import micrographs (without particles) from existing nextPYP sessions or projects. Use From nextPYP (particles) to bring particles.",
			icon = "fas fa-object-group"
		),
		"sp-merge-particles" to ImportDataOptionInfo(
			title = "From nextPYP (particles)",
			description = "Import particles from existing nextPYP blocks.",
			icon = "fas fa-dot-circle"
		),
		"sp-reliondata" to ImportDataOptionInfo(
			title = "From Relion",
			description = "Import a Relion project from STAR files.",
			icon = "fas fa-star"
		),
		"sp-import" to ImportDataOptionInfo(
			title = "From Project (legacy)",
			description = "Legacy import from nextPYP projects. Prefer From nextPYP for new projects.",
			icon = "fas fa-project-diagram"
		),
		"sp-session" to ImportDataOptionInfo(
			title = "From Session (legacy)",
			description = "Legacy import from a single-particle session. Prefer From nextPYP for new projects.",
			icon = "fas fa-satellite-dish"
		),
		"tomo-rawdata" to ImportDataOptionInfo(
			title = "Raw Data",
			description = "Import tilt-series or tilt-movies from disk.",
			icon = "fas fa-film"
		),
		"tomo-merge" to ImportDataOptionInfo(
			title = "From nextPYP",
			description = "Import tilt-series (without particles) from existing nextPYP sessions or projects. Use From nextPYP (particles) to bring particles.",
			icon = "fas fa-object-group"
		),
		"tomo-merge-particles" to ImportDataOptionInfo(
			title = "From nextPYP (particles)",
			description = "Import particles from existing nextPYP blocks.",
			icon = "fas fa-dot-circle"
		),
		"tomo-reliondata" to ImportDataOptionInfo(
			title = "From Relion",
			description = "Import a Relion project from STAR files.",
			icon = "fas fa-star"
		),
		"tomo-import-pure" to ImportDataOptionInfo(
			title = "From Project (legacy)",
			description = "Legacy import from nextPYP project. Prefer From nextPYP for new projects.",
			icon = "fas fa-project-diagram"
		),
		"tomo-import" to ImportDataOptionInfo(
			title = "Legacy Project",
			description = "Import from a legacy tomography project format.",
			icon = "fas fa-archive"
		),
		"tomo-session" to ImportDataOptionInfo(
			title = "From Session (legacy)",
			description = "Legacy import from a nextPYP session. Prefer From nextPYP for new projects.",
			icon = "fas fa-satellite-dish"
		)
	)

	internal fun info(node: NodeConfig): ImportDataOptionInfo =
		byNodeId[node.id]
			?: ImportDataOptionInfo(
				title = displayTitle(node),
				description = "Import data using this block.",
				icon = "fas fa-file-import"
			)

	private fun displayTitle(node: NodeConfig): String {
		val prefix = when (node.type) {
			NodeConfig.NodeType.SingleParticleRawData -> "Single Particle ("
			NodeConfig.NodeType.TomographyRawData -> "Tomography ("
			else -> return node.name
		}
		if (node.name.startsWith(prefix) && node.name.endsWith(")")) {
			return node.name.removePrefix(prefix).removeSuffix(")")
		}
		return node.name
	}
}


fun Container.importDataOptionCard(
	node: NodeConfig,
	enabled: Boolean,
	onSelect: () -> Unit
) {
	val option = ImportDataOptions.info(node)

	div(classes = setOf("import-data-option") + if (enabled) emptySet() else setOf("disabled")) {
		div(classes = setOf("import-data-option-graphic")) {
			iconStyled(option.icon)
		}
		div(classes = setOf("import-data-option-text")) {
			span(option.title, classes = setOf("import-data-option-title"))
			span(option.description, classes = setOf("import-data-option-description"))
		}

		if (enabled) {
			onClick { onSelect() }
		}
	}
}


/** Same card layout as [importDataOptionCard], for the Use Data dialog. */
fun Container.useDataOptionCard(
	node: NodeConfig,
	description: String?,
	enabled: Boolean,
	onSelect: () -> Unit
) {
	div(classes = setOf("import-data-option", "use-data-option") + if (enabled) emptySet() else setOf("disabled")) {
		div(classes = setOf("import-data-option-graphic")) {
			iconStyled(node.clientInfo.type.iconClass)
		}
		div(classes = setOf("import-data-option-text")) {
			span(node.name, classes = setOf("import-data-option-title"))
			val descriptionText = description?.trim()?.takeIf { it.isNotEmpty() }
			if (descriptionText != null) {
				span(descriptionText, classes = setOf("import-data-option-description"))
			}
		}

		if (enabled) {
			onEvent {
				mousedown = {
					it.stopPropagation()
					onSelect()
				}
			}
		}
	}
}


/** Same card layout as [importDataOptionCard], for the Import Workflow dialog. [number] is shown in place of an icon (1-based). */
fun Container.workflowImportOptionCard(workflow: WorkflowData, number: Int, onSelect: () -> Unit) {
	val blockCount = workflow.blocks.size
	val sourceLabel = when (workflow.source) {
		WorkflowSource.System -> "System"
		WorkflowSource.User -> when {
			workflow.owner?.id == Session.get()?.id -> "Mine"
			else -> "Shared"
		}
	}
	div(classes = setOf("import-data-option")) {
		div(classes = setOf("import-data-option-graphic")) {
			span(number.toString(), classes = setOf("import-data-option-index"))
		}
		div(classes = setOf("import-data-option-text")) {
			span(workflow.name, classes = setOf("import-data-option-title"))
			span(
				workflow.description?.trim()?.takeIf { it.isNotEmpty() }
					?: "Configure options and add this workflow to the diagram.",
				classes = setOf("import-data-option-description")
			)
			span(sourceLabel, classes = setOf("import-data-option-source"))
		}
		span(
			if (blockCount == 1) "1 block" else "$blockCount blocks",
			classes = setOf("import-data-option-block-count")
		)
		onClick { onSelect() }
	}
}


/** Attachable-workflow card: numbered graphic, name (block count), and a short description. */
fun Container.attachableWorkflowOptionCard(workflow: WorkflowData, number: Int, onSelect: () -> Unit) {
	div(classes = setOf("import-data-option", "use-data-option")) {
		div(classes = setOf("import-data-option-graphic")) {
			span(number.toString(), classes = setOf("import-data-option-index"))
		}
		div(classes = setOf("import-data-option-text")) {
			span(workflow.attachableTitle(), classes = setOf("import-data-option-title"))
			workflow.shortDescription()?.let { desc ->
				span(desc, classes = setOf("import-data-option-description"))
			}
		}
		onClick { onSelect() }
	}
}
