package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.BlockContentContext
import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
import edu.duke.bartesaghi.micromon.diagram.nodes.SingleParticleClass3dSelectionNode
import edu.duke.bartesaghi.micromon.diagram.nodes.SingleParticleRelionClass3dNode
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.Div
import io.kvision.navbar.navLink


class SingleParticleClass3dSelectionView(
	override val project: ProjectData,
	val job: SingleParticleClass3dSelectionData
) : View, HasProjectJobsPanel {

	companion object : Routed {

		private var active: SingleParticleClass3dSelectionView? = null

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
				"^/project/($urlToken)/($urlToken)/${SingleParticleClass3dSelectionNode.urlFragment}/($urlToken)$"
			) { params ->
				val userId = params[0]
				val projectId = params[1]
				val jobId = params[2]
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = SingleParticleClass3dSelectionNode.getJob(jobId)
						viewport.setView(SingleParticleClass3dSelectionView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: SingleParticleClass3dSelectionData): String =
			"/project/${project.owner.id}/${project.projectId}/${SingleParticleClass3dSelectionNode.urlFragment}/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: SingleParticleClass3dSelectionData) {
			routing.show(path(project, job))
			viewport.setView(SingleParticleClass3dSelectionView(project, job))
		}

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: JobData) {
			flushActive()
			val data = job as? SingleParticleClass3dSelectionData
				?: SingleParticleClass3dSelectionNode.getJob(job.jobId)
			SingleParticleClass3dSelectionView(project, data).mountBlockContent(ctx, project, data)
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

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: SingleParticleClass3dSelectionData) {
		active = this
		val panel = Class3dSelectionPanel(
			project = project,
			jobId = job.jobId,
			mapsUrlFragment = SingleParticleRelionClass3dNode.urlFragment,
			loadCatalog = { Services.singleParticleClass3dSelection.getClasses(job.jobId) },
			loadSelection = { Services.singleParticleClass3dSelection.getSelection(job.jobId) },
			saveSelection = { iteration, excluded ->
				Services.singleParticleClass3dSelection.setSelection(job.jobId, iteration, excluded)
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
