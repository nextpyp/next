package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Widget
import io.kvision.html.*
import io.kvision.navbar.navLink


fun Widget.onGoToBlock(viewport: Viewport, project: ProjectData, job: JobData) {
	onShow(BlockView.path(project, job.jobId)) {
		BlockPaths.go(project, job.jobId, BlockPageTab.View)
	}
}


/**
 * Unified page for any project block: data view, parameters, metadata, logs, state, and actions.
 */
class BlockView(
	override val project: ProjectData,
	private val jobId: String,
) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/block/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						viewport.setView(BlockView(project, jobId))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, jobId: String) = BlockPaths.path(project, jobId)

		fun go(viewport: Viewport, project: ProjectData, jobId: String, tab: BlockPageTab = BlockPageTab.View) {
			BlockPaths.go(project, jobId, tab)
		}
	}

	override val routed = Companion

	override val focusJobId get() = jobId
	override val elem = Div(classes = setOf("dock-page", "block-view"))

	private var loadedJob: JobData? = null
	private var loadGeneration = 0

	override fun init(viewport: Viewport) {
		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink("…", icon = "fas fa-cube")
			}
		}

		val generation = ++loadGeneration
		val layout = viewport.requireProjectJobsLayout()
		val content = layout.content

		AppScope.launch {
			val loadingElem = content.loading("Loading block ...")
			val job = try {
				delayAtLeast(200) {
					loadJob()
				}
			} catch (t: Throwable) {
				content.errorMessage(t)
				return@launch
			} finally {
				content.remove(loadingElem)
			}

			if (generation != loadGeneration) {
				return@launch
			}

			loadedJob = job
			viewport.updateFocusJobName(job.numberedName)

			val ctx = BlockContentContext(
				viewport,
				layout,
				project,
				job,
				BlockArgsForm.currentNode?.takeIf { it.jobId == job.jobId },
			)
			if (!BlockViewContents.mount(ctx)) {
				layout.bar.clearBlockMetaBar()
				content.add(BlockDetailsPanel(project, job, job.clientInfo.config, node = null))
				layout.bar.setJobMetaInfo(job)
			}
			if (generation != loadGeneration) {
				return@launch
			}
			layout.blockPage!!.refreshViewTab()
		}
	}

	override fun close() {
		loadGeneration++
	}

	private suspend fun loadJob(): JobData {
		val jobs = Services.projects.getJobs(project.owner.id, project.projectId)
			.map { JobData.deserialize(it) }
		val base = jobs.find { it.jobId == jobId }
			?: throw NoSuchElementException("Block not found: $jobId")
		return base.clientInfo.getJob(jobId)
	}
}
