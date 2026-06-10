package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.IconStyled
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.iconStyled
import edu.duke.bartesaghi.micromon.services.RunStatus
import io.kvision.core.Container


object BlockStatus {

	private data class Display(
		val icon: String,
		val statusClass: String,
		val title: String,
	)

	private val statusCssClasses =
		RunStatus.values().map { "status-${it.name.lowercase()}" } +
			listOf("status-unknown", "status-changed")

	fun isOutOfDate(node: Node): Boolean =
		node.baseJob.common.stale || node.getUpstreamNodesIteratively().any { it.baseJob.isChanged() }

	fun isUpToDate(node: Node): Boolean =
		node.status == Node.Status.Ended && !isOutOfDate(node)

	private fun display(node: Node, latestRunStatus: RunStatus? = null): Display {
		val outOfDate = isOutOfDate(node)
		return when (node.status) {
			Node.Status.Unknown -> Display(
				icon = "fas fa-spinner fa-pulse",
				statusClass = "status-unknown",
				title = "Unknown",
			)
			Node.Status.Changed -> Display(
				icon = RunStatus.Waiting.toIcon(),
				statusClass = "status-waiting",
				title = "Has changes",
			)
			Node.Status.Waiting -> Display(
				icon = RunStatus.Waiting.toIcon(),
				statusClass = "status-waiting",
				title = "Waiting to run",
			)
			Node.Status.Running -> Display(
				icon = RunStatus.Running.toIcon(),
				statusClass = "status-running",
				title = "Running",
			)
			Node.Status.Ended -> endedDisplay(outOfDate, latestRunStatus)
		}
	}

	private fun endedDisplay(outOfDate: Boolean, latestRunStatus: RunStatus?): Display =
		when (latestRunStatus) {
			RunStatus.Failed -> Display(
				icon = RunStatus.Failed.toIcon(),
				statusClass = "status-failed",
				title = "Failed",
			)
			RunStatus.Canceled -> Display(
				icon = RunStatus.Canceled.toIcon(),
				statusClass = "status-canceled",
				title = "Canceled",
			)
			RunStatus.Running -> Display(
				icon = RunStatus.Running.toIcon(),
				statusClass = "status-running",
				title = "Running",
			)
			RunStatus.Waiting -> Display(
				icon = RunStatus.Waiting.toIcon(),
				statusClass = "status-waiting",
				title = if (outOfDate) "Out-of-date" else "Waiting to run",
			)
			RunStatus.Succeeded,
			null,
			-> if (outOfDate) {
				Display(
					icon = RunStatus.Waiting.toIcon(),
					statusClass = "status-waiting",
					title = "Out-of-date",
				)
			} else {
				Display(
					icon = RunStatus.Succeeded.toIcon(),
					statusClass = "status-succeeded",
					title = "Up-to-date",
				)
			}
		}

	fun iconClass(node: Node): String = display(node).icon

	fun statusCssClass(node: Node): String = display(node).statusClass

	/** Full class string for raw `<i>` tags (e.g. diagram node buttons). */
	fun elementClassName(node: Node): String =
		"${iconClass(node)} block-status-icon ${statusCssClass(node)}"

	fun title(node: Node): String = display(node).title

	fun renderIcon(container: Container, node: Node, latestRunStatus: RunStatus? = null): IconStyled {
		val info = display(node, latestRunStatus)
		return container.iconStyled(
			info.icon,
			classes = setOf("block-status-icon", "status-icon", info.statusClass),
		).apply {
			title = info.title
		}
	}

	fun updateIcon(icon: IconStyled, node: Node, latestRunStatus: RunStatus? = null) {
		val info = display(node, latestRunStatus)
		icon.icon = info.icon
		icon.title = info.title
		for (cssClass in statusCssClasses) {
			icon.removeCssClass(cssClass)
		}
		icon.addCssClass(info.statusClass)
	}
}
