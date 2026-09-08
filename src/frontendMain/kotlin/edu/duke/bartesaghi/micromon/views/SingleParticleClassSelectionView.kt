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
import kotlin.js.Date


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
						.sortedBy { it.created },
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
		applySelection(selection)

		gallery.onToggle = { cls -> toggleClass(cls.classNum) }
		gallery.onIncludeAll = { setExcluded(emptyList()) }
		gallery.onExcludeAll = {
			val all = currentClasses().map { it.classNum }
			setExcluded(all)
		}
		gallery.onInvertSelection = {
			val all = currentClasses().map { it.classNum }
			val excluded = gallery.excludedClassNums
			setExcluded(all.filter { it !in excluded })
		}
		gallery.onRestoreAuto = { restoreAuto() }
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
			setExcluded(currentClasses().map { it.classNum }.filter { it != cls.classNum })
		}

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

	private fun currentClasses(): List<TwoDClassData> {
		val twoDClasses = currentTwoDClasses() ?: return emptyList()
		return twoDClasses.classes
	}

	private fun currentTwoDClasses(): TwoDClassesData? {
		if (list.isEmpty()) return null
		val index = nav?.currentIndex ?: list.indices.last
		return list.getOrNull(index)
	}

	private fun applySelection(state: ClassSelectionState) {
		hasFinishedOutput = state.hasFinishedOutput
		if (state.hasFinishedOutput && !state.stale) {
			finishedExcluded = state.excludedClassNums.toSet()
		}
		lastStatusMessage = state.statusMessage
		lastServerParticles = state.numParticles
		applyLocalSelection(
			excluded = state.excludedClassNums,
			statusMessage = state.statusMessage,
			serverParticles = state.numParticles
		)
	}

	private fun applyLocalSelection(
		excluded: List<Int>,
		statusMessage: String? = null,
		serverParticles: Long? = null
	) {
		val excludedSet = excluded.toSet()
		gallery.excludedClassNums = excludedSet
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

	private fun localParticles(excluded: Set<Int>, stale: Boolean, serverParticles: Long?): Long {
		if (hasFinishedOutput && !stale) {
			val fromServer = serverParticles ?: lastServerParticles
			if (fromServer > 0L) {
				return fromServer
			}
		}
		return currentClasses()
			.filter { it.classNum !in excluded }
			.fold(0L) { acc, cls -> acc + cls.numParticles }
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
			"Iteration ${index + 1} at ${Date(twoDClasses.created).toLocaleString()}"
		} else {
			""
		}
		gallery.imageUrl = { classNum, size -> twoDClasses.classImageUrlJob(classNum, size) }
		gallery.metadataLabels = twoDClasses.metadataLabels
		gallery.classes = twoDClasses.classes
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

	private fun setExcluded(excluded: List<Int>) {
		lastStatusMessage = localStatus(
			included = currentClasses().count { it.classNum !in excluded },
			total = currentClasses().size
		)
		applyLocalSelection(excluded.distinct().sorted(), lastStatusMessage)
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
		val state = Services.singleParticleClassSelection.setSelection(job.jobId, excluded)
		hasFinishedOutput = state.hasFinishedOutput
		if (state.hasFinishedOutput && !state.stale) {
			finishedExcluded = state.excludedClassNums.toSet()
		}
		lastStatusMessage = state.statusMessage
		lastServerParticles = state.numParticles
		if (state.excludedClassNums.toSet() != gallery.excludedClassNums) {
			applyLocalSelection(state.excludedClassNums, state.statusMessage, state.numParticles)
		}
	}

	override fun close() {
		if (active === this) {
			active = null
		}
	}
}
