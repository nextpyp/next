package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.routing
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.ProjectData


/** Canonical URL paths for project blocks. */
object BlockPaths {

	private var pendingTab: BlockPageTab? = null
	private var pendingOpenLogs = false
	private var pendingCreatedBlock: PendingCreatedBlock? = null

	/** Block created on the project page, not yet registered in the block-page diagram. */
	data class PendingCreatedBlock(
		val job: JobData,
		val status: Node.Status,
	)

	/** Stash a just-created block so the block page can open parameters without reloading the diagram. */
	fun setPendingCreatedBlock(job: JobData, status: Node.Status) {
		pendingCreatedBlock = PendingCreatedBlock(job, status)
	}

	fun consumePendingCreatedBlock(jobId: String): PendingCreatedBlock? =
		pendingCreatedBlock?.takeIf { it.job.jobId == jobId }?.also { pendingCreatedBlock = null }

	fun path(project: ProjectData, jobId: String): String =
		"/project/${project.owner.id}/${project.projectId}/block/$jobId"

	fun path(project: ProjectData, job: JobData): String =
		path(project, job.jobId)

	/** Navigate to a block page, opening [tab] once the view loads. */
	fun go(path: String, tab: BlockPageTab = BlockPageTab.View, openLogs: Boolean = false) {
		pendingTab = tab
		pendingOpenLogs = openLogs
		routing.go(path)
	}

	fun go(project: ProjectData, jobId: String, tab: BlockPageTab = BlockPageTab.View, openLogs: Boolean = false) {
		go(path(project, jobId), tab, openLogs)
	}

	fun go(project: ProjectData, job: JobData, tab: BlockPageTab = BlockPageTab.View, openLogs: Boolean = false) {
		go(project, job.jobId, tab, openLogs)
	}

	/** Tab requested by the most recent [go]; defaults to View. */
	fun consumePendingTab(): BlockPageTab {
		val tab = pendingTab ?: BlockPageTab.View
		pendingTab = null
		return tab
	}

	/** Whether the most recent [go] asked to open logs for the block once the view loads. */
	fun consumePendingOpenLogs(): Boolean {
		val open = pendingOpenLogs
		pendingOpenLogs = false
		return open
	}

	/** Legacy type-specific block view URL, if the block type defines one. */
	fun legacyDataViewPath(project: ProjectData, urlFragment: String, jobId: String): String =
		"/project/${project.owner.id}/${project.projectId}/$urlFragment/$jobId"
}
