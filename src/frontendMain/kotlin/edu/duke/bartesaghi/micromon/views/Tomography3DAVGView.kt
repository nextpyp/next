package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.Tomography3DAVGNode
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Widget
import io.kvision.html.*
import io.kvision.navbar.navLink


fun Widget.onGoToTomography3DAVG(viewport: Viewport, project: ProjectData, job: Tomography3DAVGData) {
	onShow(Tomography3DAVGView.path(project, job)) {
		viewport.setView(Tomography3DAVGView(project, job))
	}
}


class Tomography3DAVGView(override val project: ProjectData, val job: Tomography3DAVGData) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/Tomography3DAVG/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomography3DAVG.get(jobId)
						viewport.setView(Tomography3DAVGView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: Tomography3DAVGData) = "/project/${project.owner.id}/${project.projectId}/Tomography3DAVG/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: Tomography3DAVGData) {
			routing.show(path(project, job))
			viewport.setView(Tomography3DAVGView(project, job))
		}
	

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: Tomography3DAVGData) {
			Tomography3DAVGView(project, job as Tomography3DAVGData).mountBlockContent(ctx, project, job)
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "tomography-drgn-eval"))

	private var tabs: LazyTabPanel? = null
	private var averagesMapTab: SvaAveragesMapTab? = null
	private var averagesThreeDeeTab: SvaAveragesThreeDeeTab? = null

	private var classesMapTab: SvaClassesMapTab? = null
	private var classesMovieTab: SvaClassesMovieTab? = null
	private var mrcThreeDeeTab: SvaMrcThreeDeeTab? = null

	private var refinedClassesMapTab: SvaRefinedClassesMapTab? = null
	private var refinedClassesMovieTab: SvaClassesMovieTab? = null
	private var refinedMrcThreeDeeTab: SvaMrcThreeDeeTab? = null

	private var referencesMapTab: SvaReferencesMapTab? = null
	private var referencesMrcThreeDeeTab: SvaReferencesMrcThreeDeeTab? = null

	private var testMetricFilterMapTab: SvaTestMetricFilterMapTab? = null
	private var testMetricFilterMrcThreeDeeTab: SvaTestMetricFilterMrcThreeDeeTab? = null

	// init the iteration nav
	private val iterations = ArrayList<Int>()
	private val iterationsNav = BigListNav(
		iterations,
		initialIndex = 0,
		initialLive = null, // no streaming, so hide the live options
		has100 = false
	)
	private fun currentIteration(): Int? =
		iterationsNav.currentIndex
			?.let { iterations[it] }

	override fun init(viewport: Viewport) {


		// update the navbar
		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink(job.numberedName, icon = Tomography3DAVGNode.type.iconClass)
					.onGoToTomography3DAVG(viewport, project, job)
			}
		}

		val layout = viewport.requireProjectJobsLayout()

		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: Tomography3DAVGData) {
		val content = ctx.content

		// load all the converenge, if any
		val loadingElem = content.loading("Fetching analysis ...")
		val evalParams: Tomography3DAVGParams? = try {
			delayAtLeast(200) {
				Services.tomography3DAVG.getParams(job.jobId)
					.unwrap()
			}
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

		// init the iterations
		iterations.clear()
		iterations.addAll(
			(1 .. evalParams.numIterations)
				.toList()
		)
		iterationsNav.newItem()
		val src = SvaTabSource(job, iterations, iterationsNav) { currentIteration() }

		// make the tabs panel (4 top-level tabs with nested sub-tabs where needed)
		tabs = content.lazyTabPanel {

			// 1. Global average: Global averages + 3D view (global averages)
			addTab("Centering", "fas fa-circle") { lazyTab ->
				lazyTab.elem.flatLazyTabPanel {
					addTab("Reconstruction", "fas fa-tv") { subTab ->
						averagesMapTab = SvaAveragesMapTab(job, evalParams.centeringIterations, evalParams.applySymmetry).also {
							subTab.elem.add(it)
							subTab.onActivate = { it.revalidate() }
						}
					}
					addTab("3D view", "fas fa-cube") { subTab ->
						averagesThreeDeeTab = SvaAveragesThreeDeeTab(job, evalParams.centeringIterations).also {
							subTab.elem.add(it)
						}
					}
				}
			}

			// 2. Classes: Classes + Movie view + 3D view
			addTab("Classification", "fas fa-bars") { lazyTab ->
				lazyTab.elem.flatLazyTabPanel {
					addTab("Reconstruction", "fas fa-tv") { subTab ->
						classesMapTab = SvaClassesMapTab(src, evalParams.classes).also {
							subTab.elem.add(it)
							subTab.onActivate = { it.revalidate() }
						}
					}
					addTab("3D view", "fas fa-cube") { subTab ->
						mrcThreeDeeTab = SvaMrcThreeDeeTab(src, evalParams.classes).also {
							subTab.elem.add(it)
						}
					}
					addTab("Movie view", "fas fa-film") { subTab ->
						classesMovieTab = SvaClassesMovieTab(src, evalParams.classes).also {
							subTab.elem.add(it)
						}
					}
				}
			}

			// 3. Aligned Classes: Classes (aligned) + Movie view (aligned) + 3D view (aligned)
			addTab("Aligned classes", "fas fa-tasks") { lazyTab ->
				lazyTab.elem.flatLazyTabPanel {
					addTab("Reconstruction", "fas fa-tv") { subTab ->
						refinedClassesMapTab = SvaRefinedClassesMapTab(src, evalParams.classes).also {
							subTab.elem.add(it)
							subTab.onActivate = { it.revalidate() }
						}
					}
					addTab("3D view", "fas fa-cube") { subTab ->
						refinedMrcThreeDeeTab = SvaMrcThreeDeeTab(src, evalParams.classes, refined = true).also {
							subTab.elem.add(it)
						}
					}
					addTab("Movie view", "fas fa-film") { subTab ->
						refinedClassesMovieTab = SvaClassesMovieTab(src, evalParams.classes, refined = true).also {
							subTab.elem.add(it)
						}
					}
				}
			}

			// 4. Reference: Test filter only
			addTab("References", "fas fa-compass") { lazyTab ->
				lazyTab.elem.flatLazyTabPanel {
					addTab("Reconstruction", "fas fa-tv") { subTab ->
						referencesMapTab = SvaReferencesMapTab(job, evalParams.numIterations).also {
							subTab.elem.add(it)
							subTab.onActivate = { it.revalidate() }
						}
					}
					addTab("3D view", "fas fa-cube") { subTab ->
						referencesMrcThreeDeeTab = SvaReferencesMrcThreeDeeTab(job, evalParams.numIterations).also {
							subTab.elem.add(it)
						}
					}
				}
			}

			// 4. Reference: Test filter only
			addTab("Filtered reference", "fas fa-filter") { lazyTab ->
				lazyTab.elem.flatLazyTabPanel {
					addTab("Reconstruction", "fas fa-tv") { subTab ->
						testMetricFilterMapTab = SvaTestMetricFilterMapTab(job).also {
							subTab.elem.add(it)
							subTab.onActivate = { it.revalidate() }
						}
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
		mrcThreeDeeTab?.close()
		refinedMrcThreeDeeTab?.close()
		averagesThreeDeeTab?.close()
		referencesMrcThreeDeeTab?.close()
		testMetricFilterMrcThreeDeeTab?.close()
	}
}
