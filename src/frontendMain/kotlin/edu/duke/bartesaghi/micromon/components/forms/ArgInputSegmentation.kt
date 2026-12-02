package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.Paths
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.nodes.TomographyEasymodeEvalNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographySegmentationOpenNodeConfig
import edu.duke.bartesaghi.micromon.onClick
import edu.duke.bartesaghi.micromon.pyp.Arg
import io.kvision.html.Button
import io.kvision.html.ButtonStyle
import io.kvision.html.div
import io.kvision.html.icon
import io.kvision.html.p
import io.kvision.html.span
import io.kvision.modal.Modal


/**
 * A folder of *_seg.rec segmentations, chosen as a segmentation block of the project rather than
 * as a path. Stores the block's mrc/ folder, so pyp and older forms read it as before.
 * "auto" lets pyp take the segmentation chosen upstream (or an upstream segmentation block).
 */
class ArgInputSegmentation(
	arg: Arg,
	/** Every block of the project, asked for each time the chooser opens. */
	private val projectNodes: () -> List<Node>
) : ArgInputPath(arg) {

	companion object {

		/** Blocks that write *_seg.rec into their mrc/ folder. */
		private val producerIds = setOf(
			TomographySegmentationOpenNodeConfig.ID,
			TomographyEasymodeEvalNodeConfig.ID
		)

		fun folderOf(node: Node): String =
			Paths.join(node.jobDir, "mrc")
	}

	private fun producers(): List<Node> =
		projectNodes().filter { it.config.id in producerIds }

	private fun nodeOf(path: String): Node? {
		val trimmed = path.trimEnd('/')
		return producers().firstOrNull { trimmed == folderOf(it) || trimmed == it.jobDir }
	}

	init {
		input.autoLabel = "Segmentation chosen upstream (auto)"
		input.autoTitle = "Use the segmentation chosen in an upstream block, or an upstream segmentation block (auto)"
		input.pathLabel = { path -> nodeOf(path)?.let { "${it.baseJob.numberedName}  (${folderOf(it)})" } }
		input.customChoose = { openChooser() }
	}

	private fun openChooser() {

		val win = Modal(
			caption = "Choose a segmentation",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "segmentation-source-dialog")
		)

		val current = getValue().firstOrNull()?.let { nodeOf(it) }
		val blocks = producers().sortedBy { it.baseJob.common.jobNumber ?: Int.MAX_VALUE }

		if (blocks.isEmpty()) {
			win.p("This project has no segmentation blocks yet. Run a Segmentation block, or browse for a folder of *_seg.rec files.",
				classes = setOf("segmentation-source-empty"))
		} else {
			win.p("Choose the block whose segmentations to use:", classes = setOf("segmentation-source-intro"))
			win.div(classes = setOf("segmentation-source-list")) {
				for (node in blocks) {
					val selected = node === current
					val folder = folderOf(node)
					div(classes = setOfNotNull("segmentation-source-item", "selected".takeIf { selected })) {
						title = folder
						span(classes = setOf("segmentation-source-icon")) {
							icon(if (selected) "fas fa-check-circle" else "fas fa-layer-group")
						}
						div(classes = setOf("segmentation-source-text")) {
							span(node.baseJob.numberedName, classes = setOf("segmentation-source-name"))
							// the project folder is the same for every block: show the block's own part
							span(folder.split('/').takeLast(2).joinToString("/"), classes = setOf("segmentation-source-path"))
						}
					}.onClick {
						this@ArgInputSegmentation.setValue(listOf(folder))
						win.hide()
					}
				}
			}
		}

		win.addButton(Button("Browse folders…", icon = "fas fa-folder-open", style = ButtonStyle.OUTLINESECONDARY).apply {
			title = "Choose a folder of *_seg.rec files, or a segmentation block's folder (its mrc/ folder is used)"
		}.onClick {
			win.hide()
			this@ArgInputSegmentation.input.browse()
		})

		win.show()
	}
}
