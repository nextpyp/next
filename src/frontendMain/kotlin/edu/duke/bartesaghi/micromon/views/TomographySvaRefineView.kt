package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographySvaRefineNode
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.html.span
import io.kvision.navbar.navLink


class TomographySvaRefineView(
	override val project: ProjectData,
	val job: TomographySvaRefineData
) : View, HasProjectJobsPanel {

	companion object : Routed {

		private var active: TomographySvaRefineView? = null

		suspend fun commitPendingFor(jobIds: Collection<String>) {
			val view = active ?: return
			if (view.job.jobId in jobIds) {
				view.commitSelection()
			}
		}

		suspend fun flushActive() {
			try {
				active?.commitSelection()
			} catch (_: Throwable) {
			}
		}

		/** Drop the open gallery without writing its selection (used after wipe). */
		fun discardActive() {
			active = null
		}

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/${TomographySvaRefineNode.urlFragment}/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographySvaRefine.get(jobId)
						viewport.setView(TomographySvaRefineView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographySvaRefineData) =
			"/project/${project.owner.id}/${project.projectId}/${TomographySvaRefineNode.urlFragment}/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographySvaRefineData) {
			routing.show(path(project, job))
			viewport.setView(TomographySvaRefineView(project, job))
		}

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographySvaRefineData) {
			flushActive()
			TomographySvaRefineView(project, job).mountBlockContent(ctx)
		}
	}

	override val routed = Companion
	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "tomo-class-selection-view"))

	private val gallery = TwoDClassGallery(
		showPills = true,
		showReference = false,
		metadataFallbackLabel = "3-fold symmetry score"
	)
	private val iterations = ArrayList<Int>()
	private val iterationsNav = BigListNav(iterations, initialIndex = 0, initialLive = null, has100 = false)
	private fun currentIteration(): Int? =
		iterationsNav.currentIndex?.let { iterations.getOrNull(it) } ?: iterations.lastOrNull()

	private var classes: List<TwoDClassData> = emptyList()
	private var classLevel: Int = 0
	private var localExcluded: Set<Int> = job.excludedClassNums.toSet()
	private var persistInFlight = false
	private var persistAgain = false
	private var refinedMrcThreeDeeTab: SvaMrcThreeDeeTab? = null
	private var testMetricFilterMrcThreeDeeTab: SvaTestMetricFilterMrcThreeDeeTab? = null
	private var statusBar: Div? = null

	override fun init(viewport: Viewport) {
		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open").onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram").onGoToProject(project)
				navLink(job.numberedName, icon = TomographySvaRefineNode.type.iconClass)
					.onClick { go(viewport, project, job) }
			}
		}
		val layout = viewport.requireProjectJobsLayout()
		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job))
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext) {
		active = this
		val content = ctx.content
		content.addCssClass("tomo-class-selection-view")
		statusBar = ctx.bar
		val loadingElem = content.loading("Fetching analysis ...")
		val (evalParams, classInfo) = try {
			delayAtLeast(200) {
				Pair(
					loadSvaParams(job.jobId),
					Services.tomographySvaRefine.getClasses(job.jobId)
				)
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
		iterations.clear()
		iterations.addAll((1..evalParams.numIterations).toList())
		if (iterations.isNotEmpty()) {
			iterationsNav.showItem(iterations.lastIndex, true)
		}
		classLevel = evalParams.classes
		val classNums = classInfo.classes.map { it.classNum }
			.ifEmpty { job.selectedClassNums.ifEmpty { (1..evalParams.classes).toList() } }
		classes = classInfo.classes.ifEmpty {
			classNums.map { classNum -> TwoDClassData(classNum = classNum, numParticles = 0) }
		}
		gallery.metadataLabels = classInfo.metadataLabels

		gallery.onToggle = { cls -> toggleClass(cls.classNum) }
		gallery.onIncludeAll = { setExcluded(emptyList()) }
		gallery.onExcludeAll = { setExcluded(classes.map { it.classNum }) }
		gallery.onInvertSelection = {
			setExcluded(classes.map { it.classNum }.filter { it !in gallery.excludedClassNums })
		}
		gallery.onSelectRange = { classNums ->
			setExcluded((localExcluded - classNums.toSet()).toList())
		}
		gallery.onDeselectRange = { classNums ->
			setExcluded((localExcluded + classNums).toList())
		}
		gallery.onSelectOnly = { cls ->
			setExcluded(classes.map { it.classNum }.filter { it != cls.classNum })
		}

		val src = SvaTabSource(job, iterations, iterationsNav) { currentIteration() }
		content.lazyTabPanel {
			addTab("Aligned classes", "fas fa-tasks") { lazyTab ->
				lazyTab.elem.flatLazyTabPanel {
					addTab("Reconstruction", "fas fa-tv") { subTab ->
						if (iterations.size > 1) {
							subTab.elem.div(classes = setOf("nav")) {
								span("Iteration")
								add(iterationsNav)
							}
						}
						subTab.elem.add(gallery)
						subTab.onActivate = { gallery.renderTiles() }
					}
					if (classNums.isNotEmpty()) {
						addTab("3D view", "fas fa-cube") { subTab ->
							refinedMrcThreeDeeTab = SvaMrcThreeDeeTab(src, evalParams.classes, refined = true, classNums = classNums).also {
								subTab.elem.add(it)
							}
						}
						addTab("Movie view", "fas fa-film") { subTab ->
							subTab.elem.add(SvaClassesMovieTab(src, evalParams.classes, refined = true, classNums = classNums))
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

		iterationsNav.onShow = { updateGallery() }
		updateGallery()
	}

	private fun toggleClass(classNum: Int) {
		val next = localExcluded.toMutableSet()
		if (classNum in next) next.remove(classNum) else next.add(classNum)
		setExcluded(next.toList())
	}

	private fun setExcluded(excluded: List<Int>) {
		localExcluded = excluded.toSet()
		gallery.excludedClassNums = localExcluded
		refreshStatus()
		persistSelection()
	}

	private fun persistSelection() {
		if (persistInFlight) {
			persistAgain = true
			return
		}
		persistInFlight = true
		AppScope.launch {
			try {
				do {
					persistAgain = false
					commitSelection()
				} while (persistAgain)
			} catch (t: Throwable) {
				t.reportError("Failed to save class selection")
			} finally {
				persistInFlight = false
				if (persistAgain) {
					persistSelection()
				}
			}
		}
	}

	private suspend fun commitSelection() {
		if (active !== this) {
			return
		}
		Services.tomographySvaRefine.setSelection(
			job.jobId,
			localExcluded.toList().distinct().sorted()
		)
	}

	private fun refreshStatus() {
		val included = classes.count { it.classNum !in localExcluded }
		val count = if (classes.isNotEmpty()) {
			"$included of ${classes.size} classes selected"
		} else {
			"No classes available yet"
		}
		statusBar?.setJobMetaInfoLines(listOf(count))
		gallery.statusLines = listOf(count)
	}

	private fun updateGallery() {
		if (classes.isEmpty()) {
			gallery.classes = emptyList()
			return
		}
		val iter = currentIteration()
		val level = classLevel.coerceAtLeast(classes.size)
		gallery.imageUrl = { classNum, size ->
			if (iter != null) ITomography3DAVGService.refinedClassImagePath(job.jobId, iter, classNum, size) else ""
		}
		gallery.classDownload = if (iter != null) {
			{ classNum -> svaClassMrcDownload(job, iter, classNum, level, refined = true) }
		} else {
			null
		}
		gallery.classes = classes
		gallery.excludedClassNums = localExcluded
		refreshStatus()
	}

	override fun close() {
		if (active === this) {
			active = null
		}
		persistSelection()
		refinedMrcThreeDeeTab?.close()
		testMetricFilterMrcThreeDeeTab?.close()
	}
}
