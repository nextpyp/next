package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.IconStyled
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.iconStyled
import io.kvision.core.Container


object BlockStatus {

	private val statusCssClasses = listOf(
		"block-status-unknown",
		"block-status-changed",
		"block-status-waiting",
		"block-status-running",
		"block-status-ended",
		"block-status-out-of-date",
	)

	fun isOutOfDate(node: Node): Boolean =
		node.baseJob.common.stale || node.getUpstreamNodesIteratively().any { it.baseJob.isChanged() }

	fun iconClass(node: Node): String = iconClass(node.status, isOutOfDate(node))

	fun iconClass(status: Node.Status, outOfDate: Boolean = false): String = when (status) {
		Node.Status.Unknown -> "fas fa-spinner fa-pulse"
		Node.Status.Changed -> "fas fa-asterisk"
		Node.Status.Waiting -> "fas fa-clock job-waiting-indicator"
		Node.Status.Running -> "fas fa-dot-circle job-running-indicator"
		Node.Status.Ended -> if (outOfDate) "fas fa-recycle" else "fas fa-check"
	}

	fun statusCssClass(node: Node): String = statusCssClass(node.status, isOutOfDate(node))

	fun statusCssClass(status: Node.Status, outOfDate: Boolean = false): String = when (status) {
		Node.Status.Unknown -> "block-status-unknown"
		Node.Status.Changed -> "block-status-changed"
		Node.Status.Waiting -> "block-status-waiting"
		Node.Status.Running -> "block-status-running"
		Node.Status.Ended -> if (outOfDate) "block-status-out-of-date" else "block-status-ended"
	}

	/** Full class string for raw `<i>` tags (e.g. diagram node buttons). */
	fun elementClassName(node: Node): String =
		"${iconClass(node)} block-status-icon ${statusCssClass(node)}"

	fun title(node: Node): String = when (node.status) {
		Node.Status.Unknown -> "Unknown"
		Node.Status.Changed -> "Has changes"
		Node.Status.Waiting -> "Waiting to run"
		Node.Status.Running -> "Running"
		Node.Status.Ended -> if (isOutOfDate(node)) "Out-of-date" else "Up-to-date"
	}

	fun renderIcon(container: Container, node: Node): IconStyled =
		container.iconStyled(
			iconClass(node),
			classes = setOf("block-status-icon", statusCssClass(node)),
		).apply {
			title = title(node)
		}

	fun updateIcon(icon: IconStyled, node: Node) {
		icon.icon = iconClass(node)
		icon.title = title(node)
		for (cssClass in statusCssClasses) {
			icon.removeCssClass(cssClass)
		}
		icon.addCssClass(statusCssClass(node))
	}
}
