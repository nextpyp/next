package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographySvaCenterNode
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.Div
import io.kvision.navbar.navLink


class TomographySvaCenterView(
	override val project: ProjectData,
	val job: TomographySvaCenterData
) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/${TomographySvaCenterNode.urlFragment}/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographySvaCenter.get(jobId)
						viewport.setView(TomographySvaCenterView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographySvaCenterData) =
			"/project/${project.owner.id}/${project.projectId}/${TomographySvaCenterNode.urlFragment}/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographySvaCenterData) {
			routing.show(path(project, job))
			viewport.setView(TomographySvaCenterView(project, job))
		}

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographySvaCenterData) {
			TomographySvaCenterView(project, job).mountBlockContent(ctx)
		}
	}

	override val routed = Companion
	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "tomography-drgn-eval"))

	private var averagesThreeDeeTab: SvaAveragesThreeDeeTab? = null
	private var testMetricFilterMrcThreeDeeTab: SvaTestMetricFilterMrcThreeDeeTab? = null

	override fun init(viewport: Viewport) {
		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open").onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram").onGoToProject(project)
				navLink(job.numberedName, icon = TomographySvaCenterNode.type.iconClass)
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
		content.lazyTabPanel {
			addTab("Centering", "fas fa-circle") { lazyTab ->
				lazyTab.elem.flatLazyTabPanel {
					addTab("Reconstruction", "fas fa-tv") { subTab ->
						val tab = SvaAveragesMapTab(job, evalParams.centeringIterations, evalParams.applySymmetry)
						subTab.elem.add(tab)
						subTab.onActivate = { tab.revalidate() }
					}
					addTab("3D view", "fas fa-cube") { subTab ->
						averagesThreeDeeTab = SvaAveragesThreeDeeTab(job, evalParams.centeringIterations).also {
							subTab.elem.add(it)
						}
					}
				}
			}
			addTab("Filtered reference", "fas fa-filter") { lazyTab ->
				lazyTab.elem.flatLazyTabPanel {
					addTab("Reconstruction", "fas fa-tv") { subTab ->
						val tab = SvaTestMetricFilterMapTab(job)
						subTab.elem.add(tab)
						subTab.onActivate = { tab.revalidate() }
					}
					addTab("3D view", "fas fa-cube") { subTab ->
						testMetricFilterMrcThreeDeeTab = SvaTestMetricFilterMrcThreeDeeTab(job).also {
							subTab.elem.add(it)
						}
					}
				}
			}
		}
	}

	override fun close() {
		averagesThreeDeeTab?.close()
		testMetricFilterMrcThreeDeeTab?.close()
	}
}
