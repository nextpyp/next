package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.diagram.nodes.Node


/**
 * Single source of truth for whether a block is runnable or up-to-date.
 *
 * A block is **runnable** when any of:
 * 1. It is new or has unrun parameter changes ([JobData.isChanged], when no inline form).
 * 2. Its inline parameters differ from the last run (checked in [forms.kt] when the server is up to date).
 * 3. Files and data were deleted ([JobData.isChanged] after wipe; inline form may still match the last run).
 * 4. It was marked as runnable ([CommonJobData.stale]).
 *
 * A block is **up-to-date** when it completed successfully or was marked up-to-date.
 */
object BlockRunState {

	fun isRunningOrWaiting(node: Node): Boolean =
		node.status == Node.Status.Waiting || node.status == Node.Status.Running

	/** Runnable from persisted job state (Run panel, menus without an inline form). */
	fun isServerRunnable(node: Node): Boolean =
		node.baseJob.common.stale || node.baseJob.isChanged()

	fun isServerUpToDate(node: Node): Boolean =
		!isServerRunnable(node)

	/** Whether the block should appear on the Run panel or be startable from the diagram. */
	fun isRunnableForRunPanel(node: Node): Boolean {
		if (node.status == Node.Status.Unknown) {
			return false
		}
		if (isRunningOrWaiting(node)) {
			return false
		}
		if (node.status != Node.Status.Changed && node.status != Node.Status.Ended) {
			return false
		}
		return isServerRunnable(node)
	}

	fun canMakeRunnableServer(node: Node): Boolean =
		!isRunningOrWaiting(node) && isServerUpToDate(node)

	/** Diagram menu: only blocks explicitly marked runnable can be reset to up-to-date. */
	fun canMarkUpToDateServer(node: Node): Boolean =
		node.baseJob.common.stale

	fun canMarkUpToDateServerMenu(node: Node): Boolean =
		!isRunningOrWaiting(node) && canMarkUpToDateServer(node)
}
