package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
import edu.duke.bartesaghi.micromon.components.forms.refreshInlineBlockFormActions
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographyClassSelectionNode
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.*
import io.kvision.navbar.navLink


class TomographyClassSelectionView(
	override val project: ProjectData,
	val job: TomographyClassSelectionData
) : View, HasProjectJobsPanel {

	companion object : Routed {

		private var active: TomographyClassSelectionView? = null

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
			routing.registerParamsList(
				"^/project/($urlToken)/($urlToken)/${TomographyClassSelectionNode.urlFragment}/($urlToken)$"
			) { params ->
				val userId = params[0]
				val projectId = params[1]
				val jobId = params[2]
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = TomographyClassSelectionNode.getJob(jobId)
						viewport.setView(TomographyClassSelectionView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographyClassSelectionData): String =
			"/project/${project.owner.id}/${project.projectId}/${TomographyClassSelectionNode.urlFragment}/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographyClassSelectionData) {
			routing.show(path(project, job))
			viewport.setView(TomographyClassSelectionView(project, job))
		}

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: JobData) {
			flushActive()
			val data = job as? TomographyClassSelectionData
				?: TomographyClassSelectionNode.getJob(job.jobId)
			TomographyClassSelectionView(project, data).mountBlockContent(ctx, project, data)
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "class-selection-view", "tomo-class-selection-view"))

	private var classesInfo: TomographyClassSelectionClasses? = null
	private val descriptionElem = Div(classes = setOf("description"))
	private val summaryElem = Div(classes = setOf("particle-only-summary"))
	private val gallery = TwoDClassGallery(
		showPills = true,
		metadataFallbackLabel = "3-fold symmetry score"
	)
	private val iterations = ArrayList<Int>()
	private val iterationsNav = BigListNav(
		iterations,
		initialIndex = 0,
		initialLive = null,
		has100 = false
	)

	private var statusBar: Div? = null
	private var blockNode: Node? = null
	private var latestJob = job
	private var hasFinishedOutput = false
	private var finishedExcluded: Set<Int>? = null
	private var persistInFlight = false
	private var persistAgain = false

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

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyClassSelectionData) {
		val content = ctx.content
		content.addCssClass("class-selection-view")
		content.addCssClass("tomo-class-selection-view")
		statusBar = ctx.bar
		blockNode = ctx.node
		active = this

		val loadingElem = content.loading("Fetching class selection ...")
		val (info, selection) = try {
			Pair(
				Services.tomographyClassSelection.getClasses(job.jobId),
				Services.tomographyClassSelection.getSelection(job.jobId)
			)
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		} finally {
			content.remove(loadingElem)
		}

		classesInfo = info
		iterations.clear()
		iterations.addAll(info.galleryIterations())
		if (iterations.isNotEmpty()) {
			iterationsNav.showItem(iterations.lastIndex, true)
		}

		applySelection(selection)

		gallery.onToggle = { cls -> toggleClass(cls.classNum) }
		gallery.onIncludeAll = { setExcluded(emptyList()) }
		gallery.onExcludeAll = {
			setExcluded(info.classes.map { it.classNum })
		}
		gallery.onInvertSelection = {
			val all = info.classes.map { it.classNum }
			val excluded = gallery.excludedClassNums
			setExcluded(all.filter { it !in excluded })
		}
		gallery.onSelectRange = { classNums ->
			val next = gallery.excludedClassNums.toMutableSet()
			next.removeAll(classNums.toSet())
			setExcluded(next.toList())
		}
		gallery.onDeselectRange = { classNums ->
			val next = gallery.excludedClassNums.toMutableSet()
			next.addAll(classNums)
			setExcluded(next.toList())
		}
		gallery.onSelectOnly = { cls ->
			setExcluded(info.classes.map { it.classNum }.filter { it != cls.classNum })
		}

		content.div(classes = setOf("controls")) {
			if (iterations.size > 1) {
				span("Iteration")
				add(iterationsNav)
			}
			add(descriptionElem)
		}
		content.add(summaryElem)
		content.add(gallery)

		iterationsNav.onShow = { updateGallery() }
		updateGallery()
		applyLocalSelection(selection.excludedClassNums)
		AppScope.launch {
			try {
				applyClassMetadata(Services.tomographyClassSelection.getClassMetadata(job.jobId))
			} catch (_: Throwable) {
				// Occupancies and images are enough to use the block; metadata can stay blank.
			}
		}
	}

	private fun currentIteration(): Int? =
		iterationsNav.currentIndex?.let { iterations.getOrNull(it) }
			?: iterations.lastOrNull()

	private fun applySelection(state: ClassSelectionState) {
		hasFinishedOutput = state.hasFinishedOutput
		if (state.hasFinishedOutput && !state.stale) {
			finishedExcluded = state.excludedClassNums.toSet()
		}
		applyLocalSelection(state.excludedClassNums)
	}

	private fun applyLocalSelection(excluded: List<Int>) {
		val excludedSet = excluded.toSet()
		gallery.excludedClassNums = excludedSet
		val info = classesInfo
		val total = info?.classes?.size ?: 0
		val included = info?.classes?.count { it.classNum !in excludedSet } ?: 0
		val stale = localStale(excludedSet)
		val particles = localParticles(excludedSet, stale)
		val state = ClassSelectionState(
			excludedClassNums = excluded.distinct().sorted(),
			selectionSource = ClassSelectionSource.MANUAL,
			includedCount = included,
			totalCount = total,
			statusMessage = localStatus(included, total),
			stale = stale,
			hasFinishedOutput = hasFinishedOutput,
			numParticles = particles
		)
		val lines = statusLines(state)
		statusBar?.setJobMetaInfoLines(lines)
		gallery.statusLines = if (lines.size <= 1) {
			lines
		} else {
			listOf(lines.joinToString(" — "))
		}
		summaryElem.content = if (state.totalCount <= 0) {
			state.statusMessage
		} else {
			null
		}
		summaryElem.visible = state.totalCount <= 0
		syncRunnableState(state)
		syncDiagram(excluded, particles, stale)
	}

	private fun localStale(excluded: Set<Int>): Boolean {
		val finished = finishedExcluded ?: return hasFinishedOutput
		return excluded != finished
	}

	private fun localParticles(excluded: Set<Int>, stale: Boolean): Long {
		if (hasFinishedOutput && !stale) {
			return latestJob.numParticles
		}
		return classesInfo?.classes
			?.filter { it.classNum !in excluded }
			?.fold(0L) { acc, cls -> acc + cls.numParticles }
			?: 0L
	}

	private fun localStatus(included: Int, total: Int): String? {
		if (total <= 0) {
			return "No classes found on the upstream Sub-tomogram averaging block"
		}
		if (!hasFinishedOutput) {
			return "Select classes, then run the block to write the particle subset"
		}
		return "$included of $total classes selected"
	}

	private fun syncDiagram(excluded: List<Int>, particles: Long, stale: Boolean) {
		val info = classesInfo ?: return
		val excludedSet = excluded.toSet()
		val selected = info.classes.map { it.classNum }.filter { it !in excludedSet }
		val iter = (info.numIterations).coerceAtLeast(1)
		val urls = selected.take(4).map { classNum ->
			ITomography3DAVGService.classImagePath(info.upstreamJobId, iter, classNum, ImageSize.Small)
		}
		latestJob.common.stale = stale
		latestJob = latestJob.copy(
			excludedClassNums = excluded.distinct().sorted(),
			numParticles = particles,
			selectedClassNums = selected,
			galleryImageURLs = urls
		)
		val node = listOfNotNull(blockNode, BlockArgsForm.currentNode)
			.firstOrNull { it.jobId == job.jobId }
			?: return
		node.baseJob = latestJob
	}

	private fun applyClassMetadata(meta: TomographyClassSelectionClasses) {
		if (meta.classes.isEmpty()) return
		val byNum = meta.classes.associateBy { it.classNum }
		val current = classesInfo ?: return
		classesInfo = current.copy(
			classes = current.classes.map { cls ->
				val extra = byNum[cls.classNum] ?: return@map cls
				cls.copy(
					numParticles = if (cls.numParticles > 0) cls.numParticles else extra.numParticles,
					metadata = extra.metadata
				)
			},
			metadataLabels = meta.metadataLabels.ifEmpty { current.metadataLabels }
		)
		updateGallery()
	}

	private fun statusLines(state: ClassSelectionState): List<String> {
		if (state.totalCount <= 0) {
			return listOfNotNull(state.statusMessage)
		}
		val particles = state.numParticles.formatWithDigitGroupsSeparator()
		val count = "${state.includedCount} of ${state.totalCount} classes selected ($particles particle(s))"
		return listOfNotNull(state.statusMessage, count)
	}

	private fun syncRunnableState(state: ClassSelectionState) {
		job.common.stale = state.stale
		val node = listOfNotNull(
			blockNode,
			BlockArgsForm.currentNode,
		).firstOrNull { it.jobId == job.jobId }
		if (node != null) {
			blockNode = node
			node.baseJob.common.stale = state.stale
			if (BlockArgsForm.currentNode?.jobId == job.jobId) {
				BlockArgsForm.currentNode = node
			}
		}
		refreshInlineBlockFormActions()
	}

	private fun updateGallery() {
		val info = classesInfo
		if (info == null || info.classes.isEmpty()) {
			gallery.visible = false
			descriptionElem.content = "No classes available. Run Sub-tomogram averaging with classification first."
			return
		}

		gallery.visible = true
		val iter = currentIteration()
		descriptionElem.content = if (iter != null && iterations.size > 1) {
			"Iteration $iter"
		} else {
			null
		}
		val upstreamJobId = info.upstreamJobId
		gallery.imageUrl = { classNum, size ->
			if (iter != null) {
				ITomography3DAVGService.classImagePath(upstreamJobId, iter, classNum, size)
			} else {
				""
			}
		}
		gallery.metadataLabels = info.metadataLabels
		gallery.classes = info.classes
	}

	private fun toggleClass(classNum: Int) {
		val next = gallery.excludedClassNums.toMutableSet()
		if (classNum in next) {
			next.remove(classNum)
		} else {
			next.add(classNum)
		}
		setExcluded(next.toList())
	}

	private fun setExcluded(excluded: List<Int>) {
		applyLocalSelection(excluded.distinct().sorted())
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
		val excluded = gallery.excludedClassNums.toList().distinct().sorted()
		val state = Services.tomographyClassSelection.setSelection(job.jobId, excluded)
		hasFinishedOutput = state.hasFinishedOutput
		if (state.hasFinishedOutput && !state.stale) {
			finishedExcluded = state.excludedClassNums.toSet()
		}
	}

	override fun close() {
		if (active === this) {
			active = null
		}
	}
}
