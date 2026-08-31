package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographySvaMraNode
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.Div
import io.kvision.navbar.navLink


class TomographySvaMraView(
	override val project: ProjectData,
	val job: TomographySvaMraData
) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/${TomographySvaMraNode.urlFragment}/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographySvaMra.get(jobId)
						viewport.setView(TomographySvaMraView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographySvaMraData) =
			"/project/${project.owner.id}/${project.projectId}/${TomographySvaMraNode.urlFragment}/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographySvaMraData) {
			routing.show(path(project, job))
			viewport.setView(TomographySvaMraView(project, job))
		}

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographySvaMraData) {
			TomographySvaMraView(project, job).mountBlockContent(ctx)
		}
	}

	override val routed = Companion
	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "tomography-drgn-eval"))

	private var referencesMrcThreeDeeTab: SvaReferencesMrcThreeDeeTab? = null

	override fun init(viewport: Viewport) {
		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open").onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram").onGoToProject(project)
				navLink(job.numberedName, icon = TomographySvaMraNode.type.iconClass)
					.onClick { go(viewport, project, job) }
			}
		}
		val layout = viewport.requireProjectJobsLayout()
		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job))
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext) {
		val content = ctx.content
		val loadingElem = content.loading("Fetching analysis ...")
		val evalParams = try {
			delayAtLeast(200) { loadSvaParams(job.jobId) }
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		} finally {
			content.remove(loadingElem)
		}
		if (evalParams == null) {
			content.emptyMessage("No data to show yet")
			return
		}
		content.flatLazyTabPanel {
			addTab("Reconstruction", "fas fa-tv") { subTab ->
				val tab = SvaReferencesMapTab(job, evalParams.numIterations)
				subTab.elem.add(tab)
				subTab.onActivate = { tab.revalidate() }
			}
			addTab("3D view", "fas fa-cube") { subTab ->
				referencesMrcThreeDeeTab = SvaReferencesMrcThreeDeeTab(job, evalParams.numIterations).also {
					subTab.elem.add(it)
				}
			}
		}
	}

	override fun close() {
		referencesMrcThreeDeeTab?.close()
	}
}
