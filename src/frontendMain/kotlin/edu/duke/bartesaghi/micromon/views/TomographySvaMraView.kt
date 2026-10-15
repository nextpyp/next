package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographySvaMraNode
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.Div
import io.kvision.navbar.navLink
import kotlinx.browser.window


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

		/** Stop a view that is about to be replaced, so its reference poll does not keep running. */
		fun discardActive() {
			active?.close()
			active = null
		}

		/** Reload the reference previews after the maps are published. */
		fun refreshReference() {
			active?.referencesMapTab?.let { tab ->
				tab.revalidateImages()
				tab.reloadDownloads()
			}
		}

		private var active: TomographySvaMraView? = null
	}

	override val routed = Companion
	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "tomography-drgn-eval"))

	private var referencesMrcThreeDeeTab: SvaReferencesMrcThreeDeeTab? = null
	private var referencesMapTab: SvaReferencesMapTab? = null
	private var watchTimer: Int? = null
	private var closed = false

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
		active?.takeIf { it !== this }?.close()
		active = this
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
		if (closed) {
			return
		}
		if (evalParams == null) {
			content.emptyMessage("No data to show yet")
			watchUntilReady(ctx)
			return
		}
		showReference(ctx, evalParams)
		watchUntilReady(ctx)
	}

	private fun showReference(ctx: BlockContentContext, evalParams: Tomography3DAVGParams) {
		val content = ctx.content
		content.flatLazyTabPanel {
			addTab("Reconstruction", "fas fa-tv") { subTab ->
				val tab = SvaReferencesMapTab(job, evalParams.numIterations)
				referencesMapTab = tab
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

	/**
	 * The reference is written before volume alignment finishes, and alignment does not
	 * change it. Keep looking until that map is on disk instead of waiting for the run to end.
	 */
	private fun watchUntilReady(ctx: BlockContentContext) {
		watchTimer?.let { window.clearInterval(it) }
		var downloadsLoaded = false
		var loadingParams = false
		watchTimer = window.setInterval({
			if (closed) {
				return@setInterval
			}
			val tab = referencesMapTab
			if (tab != null) {
				if (tab.referencesReady()) {
					if (!downloadsLoaded) {
						downloadsLoaded = true
						tab.reloadDownloads()
					}
					stopWatch()
					return@setInterval
				}
				tab.revalidateImages()
				return@setInterval
			}
			if (loadingParams) {
				return@setInterval
			}
			loadingParams = true
			AppScope.launch {
				val params = try {
					loadSvaParams(job.jobId)
				} catch (_: Throwable) {
					null
				}
				loadingParams = false
				if (closed || params == null || referencesMapTab != null) {
					return@launch
				}
				ctx.content.removeAll()
				showReference(ctx, params)
			}
		}, 3000)
	}

	private fun stopWatch() {
		watchTimer?.let { window.clearInterval(it) }
		watchTimer = null
	}

	override fun close() {
		closed = true
		stopWatch()
		referencesMrcThreeDeeTab?.close()
		if (active === this) {
			active = null
		}
	}
}
