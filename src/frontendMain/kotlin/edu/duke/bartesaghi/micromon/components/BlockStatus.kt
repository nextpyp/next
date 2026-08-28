package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.IconStyled
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import io.kvision.core.Container


object BlockStatus {

	const val IconMissingRequired = "fas fa-exclamation-circle"
	const val TitleMissingRequired = "This block is missing required parameters"
	/** Marks the warning icon itself. */
	const val ClassMissingRequiredIcon = "block-missing-required-icon"
	/** Marks the whole block (graph node, card or row) so its chrome can be tinted. */
	const val ClassMissingRequired = "missing-required"

	private data class Display(
		val icon: String?,
		val statusClass: String?,
		val title: String,
	)

	fun isOutOfDate(node: Node): Boolean =
		BlockRunState.isServerRunnable(node)

	fun isUpToDate(node: Node): Boolean =
		node.status == Node.Status.Ended && !isOutOfDate(node) && !BlockRunState.isRunningOrWaiting(node)

	/** Status display aligned with diagram node indicators in [Node.renderButtons]. */
	private fun display(node: Node): Display {
		val outOfDate = isOutOfDate(node)
		return when (node.status) {
			Node.Status.Unknown -> Display(
				icon = "fas fa-question",
				statusClass = "status-unknown",
				title = "Unknown",
			)
			Node.Status.Changed -> Display(
				icon = "fas fa-asterisk",
				statusClass = "status-changed",
				title = "This block has changes",
			)
			Node.Status.Waiting -> Display(
				icon = "fas fa-clock",
				statusClass = "status-waiting",
				title = "This block is waiting to run",
			)
			Node.Status.Running -> Display(
				icon = JobsMonitor.IconRunning,
				statusClass = "status-running",
				title = "Running",
			)
			Node.Status.Ended -> if (outOfDate) {
				Display(
					icon = "fas fa-recycle",
					statusClass = "status-out-of-date",
					title = "This block is out-of-date",
				)
			} else {
				Display(
					icon = null,
					statusClass = null,
					title = "Up-to-date",
				)
			}
		}
	}

	fun title(node: Node): String = display(node).title

	fun createStatusIcon(node: Node): IconStyled? {
		val info = display(node)
		val icon = info.icon ?: return null
		val classes = buildSet {
			add("block-status-icon")
			add("status-icon")
			info.statusClass?.let { add(it) }
		}
		return IconStyled(icon, classes).apply {
			title = info.title
		}
	}

	fun renderIcon(container: Container, node: Node): IconStyled? {
		val icon = createStatusIcon(node) ?: return null
		container.add(icon)
		return icon
	}

	/** The warning shown next to blocks whose required parameters haven't been filled in yet. */
	fun createMissingRequiredIcon(node: Node): IconStyled? {
		if (!node.isMissingRequiredArgs) {
			return null
		}
		return IconStyled(IconMissingRequired, setOf(ClassMissingRequiredIcon)).apply {
			title = TitleMissingRequired
		}
	}
}
