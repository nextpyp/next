package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
import edu.duke.bartesaghi.micromon.components.forms.refreshInlineBlockFormActions
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographySvaClassifyNode
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.html.span
import io.kvision.navbar.navLink


class TomographySvaClassifyView(
	override val project: ProjectData,
	val job: TomographySvaClassifyData
) : View, HasProjectJobsPanel {

	companion object : Routed {

		private var active: TomographySvaClassifyView? = null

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

		/** Reload per-class particle counts on the open gallery. */
		fun refreshParticles() {
			val view = active ?: return
			AppScope.launch {
				try {
					view.applyOccupancies(Services.tomographySvaClassify.getClasses(view.job.jobId))
				} catch (_: Throwable) {
				}
			}
		}

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/${TomographySvaClassifyNode.urlFragment}/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographySvaClassify.get(jobId)
						viewport.setView(TomographySvaClassifyView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographySvaClassifyData) =
			"/project/${project.owner.id}/${project.projectId}/${TomographySvaClassifyNode.urlFragment}/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographySvaClassifyData) {
			routing.show(path(project, job))
			viewport.setView(TomographySvaClassifyView(project, job))
		}

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: JobData) {
			flushActive()
			val data = job as? TomographySvaClassifyData
				?: Services.tomographySvaClassify.get(job.jobId)
			TomographySvaClassifyView(project, data).mountBlockContent(ctx)
		}
	}

	override val routed = Companion
	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "tomo-class-selection-view"))

	private var classesInfo: TomographyClassSelectionClasses? = null
	private val gallery = TwoDClassGallery(
		showPills = true,
		showReference = true,
		metadataFallbackLabel = "3-fold symmetry score"
	)
	private val iterations = ArrayList<Int>()
	private val iterationsNav = BigListNav(iterations, initialIndex = 0, initialLive = null, has100 = false)
	private fun currentIteration(): Int? =
		iterationsNav.currentIndex?.let { iterations.getOrNull(it) } ?: iterations.lastOrNull()

	private var statusBar: Div? = null
	private var blockNode: Node? = null
	private var latestJob = job
	private var localExcluded: Set<Int> = job.excludedClassNums.toSet()
	private var localReference: Int? = job.referenceClassNum
	private var persistInFlight = false
	private var persistAgain = false
	private var mrcThreeDeeTab: SvaMrcThreeDeeTab? = null
	private var testMetricFilterMrcThreeDeeTab: SvaTestMetricFilterMrcThreeDeeTab? = null

	override fun init(viewport: Viewport) {
		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open").onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram").onGoToProject(project)
				navLink(job.numberedName, icon = TomographySvaClassifyNode.type.iconClass)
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
		content.addCssClass("tomo-class-selection-view")
		statusBar = ctx.bar
		blockNode = ctx.node
		active = this

		val loadingElem = content.loading("Fetching classification ...")
		val (info, selection, evalParams) = try {
			Triple(
				Services.tomographySvaClassify.getClasses(job.jobId),
				Services.tomographySvaClassify.getSelection(job.jobId),
				loadSvaParams(job.jobId)
			)
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		} finally {
			content.remove(loadingElem)
		}

		classesInfo = info
		iterations.clear()
		val blockIters = info.galleryIterations().ifEmpty {
			evalParams?.numIterations?.takeIf { it > 0 }?.let { listOf(it) }.orEmpty()
		}
		iterations.addAll(blockIters)
		if (iterations.isNotEmpty()) {
			iterationsNav.showItem(iterations.lastIndex, true)
		}

		applySelection(selection)

		gallery.onToggle = { cls -> toggleClass(cls.classNum) }
		gallery.onSetReference = { cls -> setReference(cls.classNum) }
		gallery.onIncludeAll = { setExcluded(emptyList()) }
		gallery.onExcludeAll = { setExcluded(info.classes.map { it.classNum }) }
		gallery.onInvertSelection = {
			val all = info.classes.map { it.classNum }
			setExcluded(all.filter { it !in gallery.excludedClassNums })
		}
		gallery.onSelectRange = { classNums ->
			setExcluded((gallery.excludedClassNums - classNums.toSet()).toList())
		}
		gallery.onDeselectRange = { classNums ->
			setExcluded((gallery.excludedClassNums + classNums).toList())
		}
		gallery.onSelectOnly = { cls ->
			setExcluded(info.classes.map { it.classNum }.filter { it != cls.classNum })
		}

		val src = SvaTabSource(job, iterations, iterationsNav) { currentIteration() }
		val numClasses = evalParams?.classes ?: info.numClasses

		content.lazyTabPanel {
			addTab("Classification", "fas fa-th") { lazyTab ->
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
					if (numClasses > 0) {
						addTab("3D view", "fas fa-cube") { subTab ->
							mrcThreeDeeTab = SvaMrcThreeDeeTab(src, numClasses).also {
								subTab.elem.add(it)
							}
						}
						addTab("Movie view", "fas fa-film") { subTab ->
							subTab.elem.add(SvaClassesMovieTab(src, numClasses))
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
		AppScope.launch {
			try {
				applyClassMetadata(Services.tomographySvaClassify.getClassMetadata(job.jobId))
			} catch (_: Throwable) {
			}
		}
	}

	private fun applySelection(state: SvaClassSelectionState) {
		localExcluded = state.excludedClassNums.toSet()
		localReference = state.referenceClassNum
		gallery.excludedClassNums = localExcluded
		gallery.referenceClassNum = localReference
		refreshStatus(state)
		syncDiagram()
	}

	private fun refreshStatus(state: SvaClassSelectionState = currentState()) {
		val ref = state.referenceClassNum?.let { "Reference class $it" }
		val particles = selectedParticleCount()
		val haveCounts = classesInfo?.classes?.any { it.numParticles > 0 } == true
		val count = if (state.totalCount > 0) {
			if (haveCounts) {
				"${state.includedCount} of ${state.totalCount} classes selected (${particles.formatWithDigitGroupsSeparator()} particle(s))"
			} else {
				"${state.includedCount} of ${state.totalCount} classes selected"
			}
		} else {
			"No classes available yet"
		}
		val lines = listOfNotNull(count, ref)
		statusBar?.setJobMetaInfoLines(lines)
		gallery.statusLines = listOf(lines.joinToString(" — "))
	}

	private fun selectedParticleCount(): Long =
		classesInfo?.classes
			?.filter { it.classNum !in localExcluded }
			?.sumOf { it.numParticles.toLong() }
			?: 0L

	private fun currentState(): SvaClassSelectionState {
		val info = classesInfo
		val total = info?.classes?.size ?: 0
		val included = info?.classes?.count { it.classNum !in localExcluded } ?: 0
		return SvaClassSelectionState(
			excludedClassNums = localExcluded.toList().sorted(),
			referenceClassNum = resolvedReference(),
			includedCount = included,
			totalCount = total
		)
	}

	private fun resolvedReference(): Int? {
		val included = classesInfo?.classes?.map { it.classNum }?.filter { it !in localExcluded }.orEmpty()
		if (included.isEmpty()) return null
		return localReference?.takeIf { it in included } ?: included.minOrNull()
	}

	private fun toggleClass(classNum: Int) {
		val next = localExcluded.toMutableSet()
		if (classNum in next) next.remove(classNum) else next.add(classNum)
		setExcluded(next.toList())
	}

	private fun setExcluded(excluded: List<Int>) {
		localExcluded = excluded.toSet()
		if (localReference in localExcluded) {
			localReference = resolvedReference()
		}
		gallery.excludedClassNums = localExcluded
		gallery.referenceClassNum = resolvedReference()
		refreshStatus()
		syncDiagram()
		syncRunnableState()
		persistSelection()
	}

	private fun setReference(classNum: Int) {
		if (classNum in localExcluded) return
		localReference = classNum
		gallery.referenceClassNum = classNum
		refreshStatus()
		syncDiagram()
		persistSelection()
	}

	private fun updateGallery() {
		val info = classesInfo
		if (info == null || info.classes.isEmpty()) {
			gallery.classes = emptyList()
			return
		}
		val iter = currentIteration()
		val numClasses = info.numClasses
		gallery.imageUrl = { classNum, size ->
			if (iter != null) ITomography3DAVGService.classImagePath(info.upstreamJobId, iter, classNum, size) else ""
		}
		gallery.classDownload = if (iter != null) {
			{ classNum -> svaClassMrcDownload(job, iter, classNum, numClasses, refined = false) }
		} else {
			null
		}
		gallery.metadataLabels = info.metadataLabels
		gallery.classes = info.classes
		gallery.excludedClassNums = localExcluded
		gallery.referenceClassNum = resolvedReference()
	}

	private fun applyClassMetadata(meta: TomographyClassSelectionClasses) {
		applyOccupancies(meta)
	}

	private fun applyOccupancies(info: TomographyClassSelectionClasses) {
		if (info.classes.isEmpty()) return
		if (iterations.isEmpty()) {
			val iters = info.galleryIterations().ifEmpty {
				listOf(info.displayIteration).filter { it > 0 }
			}
			iterations.addAll(iters)
			if (iterations.isNotEmpty()) {
				iterationsNav.showItem(iterations.lastIndex, true)
			}
		}
		val current = classesInfo
		classesInfo = if (current == null || current.classes.isEmpty()) {
			info
		} else {
			val byNum = info.classes.associateBy { it.classNum }
			current.copy(
				classes = current.classes.map { cls ->
					val extra = byNum[cls.classNum] ?: return@map cls
					cls.copy(
						numParticles = if (extra.numParticles > 0) extra.numParticles else cls.numParticles,
						metadata = extra.metadata.ifEmpty { cls.metadata }
					)
				},
				metadataLabels = info.metadataLabels.ifEmpty { current.metadataLabels }
			)
		}
		updateGallery()
		refreshStatus()
		syncDiagram()
	}

	private fun syncDiagram() {
		val info = classesInfo ?: return
		val selected = info.classes.map { it.classNum }.filter { it !in localExcluded }
		latestJob = latestJob.copy(
			excludedClassNums = localExcluded.toList().sorted(),
			referenceClassNum = resolvedReference(),
			selectedClassNums = selected,
			numParticles = selectedParticleCount()
		)
		val node = listOfNotNull(blockNode, BlockArgsForm.currentNode)
			.firstOrNull { it.jobId == job.jobId }
			?: return
		node.baseJob = latestJob
	}

	private fun syncRunnableState() {
		val node = listOfNotNull(blockNode, BlockArgsForm.currentNode)
			.firstOrNull { it.jobId == job.jobId }
			?: return
		blockNode = node
		if (BlockArgsForm.currentNode?.jobId == job.jobId) {
			BlockArgsForm.currentNode = node
		}
		refreshInlineBlockFormActions()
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
		val state = Services.tomographySvaClassify.setSelection(
			job.jobId,
			localExcluded.toList().distinct().sorted(),
			resolvedReference()
		)
		latestJob = latestJob.copy(
			excludedClassNums = state.excludedClassNums,
			referenceClassNum = state.referenceClassNum,
			selectedClassNums = classesInfo?.classes
				?.map { it.classNum }
				?.filter { it !in state.excludedClassNums.toSet() }
				?: latestJob.selectedClassNums,
			numParticles = selectedParticleCount()
		)
		val node = listOfNotNull(blockNode, BlockArgsForm.currentNode)
			.firstOrNull { it.jobId == job.jobId }
		if (node != null) {
			node.baseJob = latestJob
		}
	}

	override fun close() {
		if (active === this) {
			active = null
		}
		persistSelection()
		mrcThreeDeeTab?.close()
		testMetricFilterMrcThreeDeeTab?.close()
	}
}
