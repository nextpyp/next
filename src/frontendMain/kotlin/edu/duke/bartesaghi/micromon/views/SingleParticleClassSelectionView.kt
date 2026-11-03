package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
import edu.duke.bartesaghi.micromon.components.forms.refreshInlineBlockFormActions
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.diagram.nodes.SingleParticleClassSelectionNode
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.*
import io.kvision.navbar.navLink


private val class2dIterationOrder =
	compareBy<TwoDClassesData> { Class2dSplitIds.iterationNumber(it.twoDClassesId) ?: Int.MIN_VALUE }
		.thenBy { it.created }


class SingleParticleClassSelectionView(
	override val project: ProjectData,
	val job: SingleParticleClassSelectionData
) : View, HasProjectJobsPanel {

	companion object : Routed {

		private var active: SingleParticleClassSelectionView? = null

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
				"^/project/($urlToken)/($urlToken)/${SingleParticleClassSelectionNode.urlFragment}/($urlToken)$"
			) { params ->
				val userId = params[0]
				val projectId = params[1]
				val jobId = params[2]
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = SingleParticleClassSelectionNode.getJob(jobId)
						viewport.setView(SingleParticleClassSelectionView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: SingleParticleClassSelectionData): String =
			"/project/${project.owner.id}/${project.projectId}/${SingleParticleClassSelectionNode.urlFragment}/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: SingleParticleClassSelectionData) {
			routing.show(path(project, job))
			viewport.setView(SingleParticleClassSelectionView(project, job))
		}

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: JobData) {
			flushActive()
			val data = job as? SingleParticleClassSelectionData
				?: SingleParticleClassSelectionNode.getJob(job.jobId)
			SingleParticleClassSelectionView(project, data).mountBlockContent(ctx, project, data)
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "class-selection-view"))

	private val list = ArrayList<TwoDClassesData>()
	private val descriptionElem = Div(classes = setOf("description"))
	private val summaryElem = Div(classes = setOf("particle-only-summary"))
	private val gallery = TwoDClassGallery(showPills = true)
	private val splitGalleries = linkedMapOf<Int, TwoDClassGallery>()
	private var activeSplit: Int? = null
	private var splitIndexes: List<Int> = emptyList()
	private var excludedBySplit: Map<Int, List<Int>> = emptyMap()

	private var nav: BigListNav? = null
	private var statusBar: Div? = null
	private var blockNode: Node? = null
	private var hasFinishedOutput = false
	private var finishedExcluded: Set<Int>? = null
	private var persistInFlight = false
	private var persistAgain = false
	private var lastStatusMessage: String? = null
	private var lastServerParticles: Long = 0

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

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: SingleParticleClassSelectionData) {
		val content = ctx.content
		content.addCssClass("class-selection-view")
		statusBar = ctx.bar
		blockNode = ctx.node
		active = this

		val loadingElem = content.loading("Fetching class selection ...")
		val (twoDClasses, selection) = try {
			delayAtLeast(200) {
				Pair(
					Services.singleParticleClassSelection.getTwoDClasses(job.jobId)
						.sortedWith(class2dIterationOrder),
					Services.singleParticleClassSelection.getSelection(job.jobId)
				)
			}
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		} finally {
			content.remove(loadingElem)
		}

		list.addAll(twoDClasses)
		splitIndexes = selection.splitIndexes
		applySelection(selection)

		if (splitIndexes.size > 1) {
			content.lazyTabPanel {
				for (split in splitIndexes) {
					val splitList = twoDClasses.filter { it.resolvedSplitIndex() == split }.sortedWith(class2dIterationOrder)
					val splitGallery = TwoDClassGallery(showPills = true)
					bindGallery(splitGallery, split, { splitList.lastOrNull()?.classes.orEmpty() })
					splitGalleries[split] = splitGallery
					addTab("Split $split", "fas fa-th-large") { lazyTab ->
						activeSplit = split
						lazyTab.elem.addCssClass("classes-tab")
						if (splitList.size > 1) {
							lazyTab.elem.div(classes = setOf("controls")) {
								add(BigListNav(
									items = ArrayList(splitList),
									initialIndex = splitList.indices.lastOrNull(),
									initialLive = false,
									has100 = false,
									onShow = { index ->
										val current = splitList.getOrNull(index)
										showSplitGallery(splitGallery, current)
									}
								))
							}
						}
						lazyTab.elem.add(splitGallery)
						showSplitGallery(splitGallery, splitList.lastOrNull())
						applyLocalSelection(excludedForSplit(split), lastStatusMessage, lastServerParticles)
					}
				}
			}
			content.add(summaryElem)
			return
		}

		bindGallery(gallery, null) { currentClasses() }

		content.div(classes = setOf("controls")) {
			if (list.size > 1) {
				val nav = BigListNav(
					items = list,
					initialIndex = list.indices.lastOrNull(),
					initialLive = false,
					has100 = false,
					onShow = { updateGallery() }
				)
				this@SingleParticleClassSelectionView.nav = nav
				add(nav)
			}
			add(descriptionElem)
		}
		content.add(summaryElem)
		content.add(gallery)

		updateGallery()
	}

	private fun bindGallery(target: TwoDClassGallery, split: Int?, classes: () -> List<TwoDClassData>) {
		target.onToggle = { cls -> toggleClass(cls.classNum, split) }
		target.onIncludeAll = { setExcluded(emptyList(), split) }
		target.onExcludeAll = { setExcluded(classes().map { it.classNum }, split) }
		target.onInvertSelection = {
			val excluded = target.excludedClassNums
			setExcluded(classes().map { it.classNum }.filter { it !in excluded }, split)
		}
		target.onRestoreAuto = { restoreAuto() }
		target.onSelectRange = { classNums ->
			val next = target.excludedClassNums.toMutableSet()
			next.removeAll(classNums.toSet())
			setExcluded(next.toList(), split)
		}
		target.onDeselectRange = { classNums ->
			val next = target.excludedClassNums.toMutableSet()
			next.addAll(classNums)
			setExcluded(next.toList(), split)
		}
		target.onSelectOnly = { cls ->
			setExcluded(classes().map { it.classNum }.filter { it != cls.classNum }, split)
		}
	}

	private fun showSplitGallery(target: TwoDClassGallery, twoDClasses: TwoDClassesData?) {
		if (twoDClasses == null || twoDClasses.classes.isEmpty()) {
			target.visible = false
			return
		}
		target.visible = true
		target.imageUrl = { classNum, size -> twoDClasses.classImageUrlJob(classNum, size) }
		target.metadataLabels = twoDClasses.metadataLabels
		target.classes = twoDClasses.classes
	}

	private fun excludedForSplit(split: Int): List<Int> =
		ClassSelectionSplits.excludedForSplit(excludedBySplit, gallery.excludedClassNums.toList(), split)

	private fun activeGallery(): TwoDClassGallery =
		activeSplit?.let { splitGalleries[it] } ?: gallery

	private fun currentClasses(): List<TwoDClassData> {
		val twoDClasses = currentTwoDClasses() ?: return emptyList()
		return twoDClasses.classes
	}

	private fun currentTwoDClasses(): TwoDClassesData? {
		val split = activeSplit
		if (split != null) {
			return list.filter { it.resolvedSplitIndex() == split }.maxWithOrNull(class2dIterationOrder)
		}
		if (list.isEmpty()) return null
		val index = nav?.currentIndex ?: list.indices.last
		return list.getOrNull(index)
	}

	private fun applySelection(state: ClassSelectionState) = activeGallery().batch {
		hasFinishedOutput = state.hasFinishedOutput
		splitIndexes = state.splitIndexes.ifEmpty { splitIndexes }
		excludedBySplit = state.excludedBySplit
		if (state.hasFinishedOutput && !state.stale) {
			finishedExcluded = state.excludedClassNums.toSet()
		}
		lastStatusMessage = state.statusMessage
		lastServerParticles = state.numParticles
		if (splitIndexes.size > 1) {
			for ((split, splitGallery) in splitGalleries) {
				splitGallery.excludedClassNums = excludedForSplit(split).toSet()
			}
		}
		applyLocalSelection(
			excluded = if (splitIndexes.size > 1) {
				excludedForSplit(activeSplit ?: splitIndexes.first())
			} else {
				state.excludedClassNums
			},
			statusMessage = state.statusMessage,
			serverParticles = state.numParticles
		)
	}

	private fun applyLocalSelection(
		excluded: List<Int>,
		statusMessage: String? = null,
		serverParticles: Long? = null
	) = activeGallery().batch {
		val excludedSet = excluded.toSet()
		activeGallery().excludedClassNums = excludedSet
		val classes = currentClasses()
		val total = classes.size
		val included = classes.count { it.classNum !in excludedSet }
		val stale = localStale(excludedSet)
		val particles = localParticles(excludedSet, stale, serverParticles)
		val state = ClassSelectionState(
			excludedClassNums = excluded.distinct().sorted(),
			selectionSource = ClassSelectionSource.MANUAL,
			includedCount = included,
			totalCount = total,
			statusMessage = statusMessage ?: lastStatusMessage ?: localStatus(included, total),
			stale = stale,
			hasFinishedOutput = hasFinishedOutput,
			numParticles = particles
		)
		showStatus(state)
		syncRunnableState(state)
	}

	private fun showStatus(state: ClassSelectionState) {
		val lines = statusLines(state)
		statusBar?.setJobMetaInfoLines(lines)
		gallery.statusLines = if (lines.size <= 1) {
			lines
		} else {
			listOf(lines.joinToString(" — "))
		}
		summaryElem.content = if (state.totalCount <= 0 || !state.hasFinishedOutput) {
			state.statusMessage
		} else {
			null
		}
		summaryElem.visible = state.totalCount <= 0 || !state.hasFinishedOutput
	}

	private fun localStale(excluded: Set<Int>): Boolean {
		val finished = finishedExcluded ?: return hasFinishedOutput
		return excluded != finished
	}

	/** Occupancy of the iteration the selection job writes, not the one on screen. */
	private fun finalClasses(): List<TwoDClassData> {
		val split = activeSplit
		val items = if (split != null) {
			list.filter { it.resolvedSplitIndex() == split }
		} else {
			list
		}
		return items.maxWithOrNull(class2dIterationOrder)?.classes ?: currentClasses()
	}

	private fun localParticles(excluded: Set<Int>, stale: Boolean, serverParticles: Long?): Long {
		val fromClasses = finalClasses()
			.filter { it.classNum !in excluded }
			.fold(0L) { acc, cls -> acc + cls.numParticles }
		if (fromClasses > 0L) {
			return fromClasses
		}
		if (hasFinishedOutput && !stale) {
			val fromServer = serverParticles ?: lastServerParticles
			if (fromServer > 0L) {
				return fromServer
			}
		}
		return fromClasses
	}

	private fun localStatus(@Suppress("UNUSED_PARAMETER") included: Int, total: Int): String? {
		if (!hasFinishedOutput) {
			return "Run the block to apply class selection"
		}
		if (total <= 0) {
			return "Manual selection saved. Run the block to write the particle subset."
		}
		return "Manual selection"
	}

	private fun statusLines(state: ClassSelectionState): List<String> {
		if (!state.hasFinishedOutput) {
			return listOfNotNull(state.statusMessage)
		}
		if (state.totalCount <= 0) {
			return listOfNotNull(state.statusMessage)
		}
		val method = state.statusMessage ?: "Class selection"
		val particles = state.numParticles.formatWithDigitGroupsSeparator()
		val count = "${state.includedCount} of ${state.totalCount} classes selected ($particles segment(s))"
		return listOf(method, count)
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
		val twoDClasses = currentTwoDClasses()
		if (twoDClasses == null || twoDClasses.classes.isEmpty()) {
			gallery.visible = false
			descriptionElem.content = if (list.isEmpty()) {
				"No 2D class averages available. Particle-only selection does not show a class grid."
			} else {
				""
			}
			return
		}

		gallery.visible = true
		val index = nav?.currentIndex ?: list.indices.last
		descriptionElem.content = if (list.size > 1) {
			val shown = "Iteration ${index + 1} of ${list.size}"
			if (index == list.lastIndex) {
				shown
			} else {
				"$shown. Selected particle count is from the final iteration."
			}
		} else {
			""
		}
		gallery.imageUrl = { classNum, size -> twoDClasses.classImageUrlJob(classNum, size) }
		gallery.metadataLabels = twoDClasses.metadataLabels
		gallery.classes = twoDClasses.classes
	}

	private fun toggleClass(classNum: Int, split: Int? = activeSplit) {
		val target = split?.let { splitGalleries[it] } ?: gallery
		val next = target.excludedClassNums.toMutableSet()
		if (classNum in next) {
			next.remove(classNum)
		} else {
			next.add(classNum)
		}
		setExcluded(next.toList(), split)
	}

	private fun restoreAuto() {
		AppScope.launch {
			try {
				val state = Services.singleParticleClassSelection.restoreSelection(job.jobId)
				applySelection(state)
			} catch (t: Throwable) {
				t.reportError("Failed to restore automatic class selection")
			}
		}
	}

	private fun setExcluded(excluded: List<Int>, split: Int? = activeSplit) {
		val targetSplit = split ?: 1
		activeGallery().batch {
			if (splitIndexes.size > 1) {
				val (next, _) = ClassSelectionSplits.withSplit(excludedBySplit, excluded, targetSplit, excluded)
				excludedBySplit = next
				splitGalleries[targetSplit]?.excludedClassNums = excluded.toSet()
			}
			val classes = currentClasses()
			lastStatusMessage = localStatus(
				included = classes.count { it.classNum !in excluded },
				total = classes.size
			)
			applyLocalSelection(excluded.distinct().sorted(), lastStatusMessage)
		}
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
		val split = activeSplit
		val target = activeGallery()
		val excluded = target.excludedClassNums.toList().distinct().sorted()
		val state = if (split != null && splitIndexes.size > 1) {
			Services.singleParticleClassSelection.setSelectionForSplit(job.jobId, split, excluded)
		} else {
			Services.singleParticleClassSelection.setSelection(job.jobId, excluded)
		}
		hasFinishedOutput = state.hasFinishedOutput
		excludedBySplit = state.excludedBySplit
		if (state.hasFinishedOutput && !state.stale) {
			finishedExcluded = state.excludedClassNums.toSet()
		}
		lastStatusMessage = state.statusMessage
		lastServerParticles = state.numParticles
		if (split != null && splitIndexes.size > 1) {
			val server = ClassSelectionSplits.excludedForSplit(state.excludedBySplit, state.excludedClassNums, split).toSet()
			if (server != target.excludedClassNums) {
				applyLocalSelection(server.toList(), state.statusMessage, state.numParticles)
			}
		} else if (state.excludedClassNums.toSet() != target.excludedClassNums) {
			applyLocalSelection(state.excludedClassNums, state.statusMessage, state.numParticles)
		}
	}

	override fun close() {
		if (active === this) {
			active = null
		}
	}
}
