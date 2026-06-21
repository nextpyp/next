package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.ProjectData
import io.kvision.core.Container
import io.kvision.html.*


/** Summary of block metadata, workflow links, and current state. */
class BlockDetailsPanel(
	private val project: ProjectData,
	private val job: JobData,
	private val config: NodeConfig,
	private val node: Node?,
) : Div(classes = setOf("block-details-panel")) {

	init {
		buildContent()
	}

	private fun buildContent() {
		val job = this.job
		val config = this.config
		val node = this.node

		addDetailSection("Block") {
			addDetailRow("Name", job.numberedName)
			addDetailRow("Type", config.name)
			addDetailRow("Block ID", job.jobId)
			node?.let { addDetailRow("State", BlockStatus.title(it)) }
			if (node != null) {
				addDetailRow("Runnable", if (BlockRunState.isServerRunnable(node)) "Yes" else "No")
			}
			if (job.isChanged()) {
				addDetailRow("Changes", "Unsaved parameter changes")
			} else if (job.common.stale) {
				addDetailRow("Changes", "Marked as runnable")
			}
		}

		val metaLines = job.metaInfoLines()
		if (metaLines.isNotEmpty()) {
			addDetailSection("Metadata") {
				unorderedList(classes = setOf("block-details-list")) {
					for (line in metaLines) {
						element(line)
					}
				}
			}
		}

		addDetailSection("Location") {
			add(PathPopup.button("${job.numberedName} filesystem location", job.common.path))
		}

		if (config.inputs.isNotEmpty() || config.outputs.isNotEmpty()) {
			addDetailSection("Workflow") {
				if (config.inputs.isNotEmpty()) {
					h3("Inputs")
					unorderedList(classes = setOf("block-details-list")) {
						for (input in config.inputs) {
							val linked = job.common.inputs[input.id]
							element {
								span(input.name)
								if (linked != null) {
									span(" → ", classes = setOf("block-details-muted"))
									span(linked.jobId, classes = setOf("block-details-muted"))
								}
							}
						}
					}
				}
				if (config.outputs.isNotEmpty()) {
					h3("Outputs")
					unorderedList(classes = setOf("block-details-list")) {
						for (output in config.outputs) {
							element(output.name)
						}
					}
				}
			}
		}
	}

	private fun addDetailSection(title: String, block: Container.() -> Unit) {
		div(classes = setOf("block-details-section")) {
			h2(title)
			block()
		}
	}

	private fun Container.addDetailRow(label: String, value: String) {
		div(classes = setOf("block-details-row")) {
			span(label, classes = setOf("block-details-label"))
			span(value)
		}
	}
}
