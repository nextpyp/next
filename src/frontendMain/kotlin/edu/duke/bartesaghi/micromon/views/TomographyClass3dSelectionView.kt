package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.BlockContentContext
import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographyClass3dSelectionNode
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographyRelionClass3dNode
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.Div
import io.kvision.navbar.navLink


class TomographyClass3dSelectionView(
	override val project: ProjectData,
	val job: TomographyClass3dSelectionData
) : View, HasProjectJobsPanel {

	companion object : Routed {

		private var active: TomographyClass3dSelectionView? = null

		suspend fun commitPendingFor(jobIds: Collection<String>) {
			val view = active ?: return
			if (view.job.jobId in jobIds) {
				view.panel?.commit()
			}
		}

		suspend fun flushActive() {
			try {
				active?.panel?.commit()
			} catch (_: Throwable) {
			}
		}

		fun discardActive() {
			active = null
		}

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParamsList(
				"^/project/($urlToken)/($urlToken)/${TomographyClass3dSelectionNode.urlFragment}/($urlToken)$"
			) { params ->
				val userId = params[0]
				val projectId = params[1]
				val jobId = params[2]
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = TomographyClass3dSelectionNode.getJob(jobId)
						viewport.setView(TomographyClass3dSelectionView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographyClass3dSelectionData): String =
			"/project/${project.owner.id}/${project.projectId}/${TomographyClass3dSelectionNode.urlFragment}/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographyClass3dSelectionData) {
			routing.show(path(project, job))
			viewport.setView(TomographyClass3dSelectionView(project, job))
		}

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: JobData) {
			flushActive()
			val data = job as? TomographyClass3dSelectionData
				?: TomographyClass3dSelectionNode.getJob(job.jobId)
			TomographyClass3dSelectionView(project, data).mountBlockContent(ctx, project, data)
		}
	}

	override val routed = Companion
	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "class-selection-view"))

	private var panel: Class3dSelectionPanel? = null

	override fun init(viewport: Viewport) {
		val nodeInfo = job.clientInfo
		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink(job.numberedName, icon = nodeInfo.type.iconClass)
					.onClick { go(viewport, project, job) }
			}
		}
		val layout = viewport.requireProjectJobsLayout()
		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyClass3dSelectionData) {
		active = this
		val panel = Class3dSelectionPanel(
			project = project,
			jobId = job.jobId,
			mapsUrlFragment = TomographyRelionClass3dNode.urlFragment,
			loadCatalog = { Services.tomographyClass3dSelection.getClasses(job.jobId) },
			loadSelection = { Services.tomographyClass3dSelection.getSelection(job.jobId) },
			saveSelection = { iteration, excluded ->
				Services.tomographyClass3dSelection.setSelection(job.jobId, iteration, excluded)
			},
			onState = { state ->
				job.common.stale = state.stale
				val node = listOfNotNull(ctx.node, BlockArgsForm.currentNode)
					.firstOrNull { it.jobId == job.jobId }
				Class3dSelectionPanel.syncNode(node, job.jobId, state)
			}
		)
		this.panel = panel
		panel.mount(ctx.content)
	}
}
