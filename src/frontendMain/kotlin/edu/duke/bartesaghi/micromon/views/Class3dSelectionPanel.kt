package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.batch
import edu.duke.bartesaghi.micromon.components.BigListNav
import edu.duke.bartesaghi.micromon.components.TwoDClassGallery
import edu.duke.bartesaghi.micromon.components.forms.refreshInlineBlockFormActions
import edu.duke.bartesaghi.micromon.delayAtLeast
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.reportError
import edu.duke.bartesaghi.micromon.routing
import edu.duke.bartesaghi.micromon.services.Class3dIterationData
import edu.duke.bartesaghi.micromon.services.Class3dSelectionCatalog
import edu.duke.bartesaghi.micromon.services.Class3dSelectionState
import edu.duke.bartesaghi.micromon.services.ProjectData
import edu.duke.bartesaghi.micromon.services.TwoDClassData
import io.kvision.html.Div
import io.kvision.html.div


/**
 * Class gallery for a 3D Class Selection block. One card per class at the
 * chosen Relion iteration, with a link to that class on the upstream Maps tab.
 */
class Class3dSelectionPanel(
	private val project: ProjectData,
	private val jobId: String,
	private val mapsUrlFragment: String,
	private val loadCatalog: suspend () -> Class3dSelectionCatalog,
	private val loadSelection: suspend () -> Class3dSelectionState,
	private val saveSelection: suspend (iteration: Int, excludedClassNums: List<Int>) -> Class3dSelectionState,
	private val onState: (Class3dSelectionState) -> Unit
) {
	private val gallery = TwoDClassGallery(showPills = true)
	private val iterations = ArrayList<Class3dIterationData>()
	private var upstreamJobId: String = ""
	private var iterationIndex: Int = 0
	private var hasFinishedOutput = false
	private var finishedKey: String? = null
	private var persistInFlight = false
	private var persistAgain = false
	private var statusElem: Div? = null

	suspend fun mount(content: Div) {
		content.addCssClass("class-selection-view")
		content.addCssClass("class3d-selection-view")
		val loadingElem = content.loading("Fetching 3D classes ...")
		val (catalog, selection) = try {
			delayAtLeast(200) {
				Pair(loadCatalog(), loadSelection())
			}
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		} finally {
			content.remove(loadingElem)
		}

		upstreamJobId = catalog.upstreamJobId
		iterations.addAll(catalog.iterations)
		iterationIndex = iterations.indexOfFirst { it.iteration == selection.iteration }
			.let { if (it >= 0) it else iterations.lastIndex.coerceAtLeast(0) }
		hasFinishedOutput = selection.hasFinishedOutput
		if (selection.hasFinishedOutput && !selection.stale) {
			finishedKey = key(selection.iteration, selection.excludedClassNums)
		}
		applyState(selection)

		gallery.emptyMessage = "No 3D classes on the upstream classification yet"
		gallery.onToggle = { cls -> toggle(cls.classNum) }
		gallery.onIncludeAll = { setExcluded(emptyList()) }
		gallery.onExcludeAll = { setExcluded(currentClasses().map { it.classNum }) }
		gallery.onInvertSelection = {
			val excluded = gallery.excludedClassNums
			setExcluded(currentClasses().map { it.classNum }.filter { it !in excluded })
		}
		gallery.onSelectOnly = { cls ->
			setExcluded(currentClasses().map { it.classNum }.filter { it != cls.classNum })
		}
		gallery.onInspect = { cls -> openMap(cls.classNum) }

		content.div(classes = setOf("controls")) {
			if (iterations.size > 1) {
				val labels = ArrayList(iterations.map { "Iteration ${it.iteration}" })
				add(BigListNav(
					items = labels,
					initialIndex = iterationIndex,
					initialLive = false,
					has100 = false,
					onShow = { index ->
						if (index != iterationIndex) {
							iterationIndex = index
							gallery.excludedClassNums = emptySet()
							showIteration()
							persist()
						}
					}
				))
			}
		}
		statusElem = content.div(classes = setOf("description"))
		content.add(gallery)
		showIteration()
		gallery.excludedClassNums = selection.excludedClassNums.toSet()
		showStatus(selection)
	}

	suspend fun commit() {
		val iteration = iterations.getOrNull(iterationIndex) ?: return
		val excluded = gallery.excludedClassNums.toList().distinct().sorted()
		val state = saveSelection(iteration.iteration, excluded)
		hasFinishedOutput = state.hasFinishedOutput
		if (state.hasFinishedOutput && !state.stale) {
			finishedKey = key(state.iteration, state.excludedClassNums)
		}
		applyState(state)
		showStatus(state)
	}

	private fun showIteration() {
		val iteration = iterations.getOrNull(iterationIndex)
		if (iteration == null || iteration.classes.isEmpty()) {
			gallery.visible = false
			gallery.classes = emptyList()
			return
		}
		gallery.visible = true
		gallery.imageUrl = { classNum, size ->
			"/kv/reconstructions/$upstreamJobId/$classNum/${iteration.iteration}/images/map/${size.id}"
		}
		gallery.metadataLabels = listOf(TwoDClassData.DEFAULT_METADATA_LABEL, "rlnClassDistribution")
		gallery.classes = iteration.classes.map { cls ->
			val metadata = linkedMapOf<String, Double>()
			cls.resolutionAngstrom?.let { metadata[TwoDClassData.DEFAULT_METADATA_LABEL] = it }
			metadata["rlnClassDistribution"] = cls.particleFraction
			TwoDClassData(
				classNum = cls.classNum,
				numParticles = cls.particleCount,
				metadata = metadata
			)
		}
	}

	private fun currentClasses(): List<TwoDClassData> =
		gallery.classes

	private fun toggle(classNum: Int) {
		val next = gallery.excludedClassNums.toMutableSet()
		if (classNum in next) {
			next.remove(classNum)
		} else {
			next.add(classNum)
		}
		setExcluded(next.toList())
	}

	private fun setExcluded(excluded: List<Int>) {
		gallery.batch {
			gallery.excludedClassNums = excluded.toSet()
		}
		showStatus(localState())
		persist()
	}

	private fun localState(): Class3dSelectionState {
		val iteration = iterations.getOrNull(iterationIndex)
		val excluded = gallery.excludedClassNums
		val classes = iteration?.classes.orEmpty()
		val included = classes.count { it.classNum !in excluded }
		val particles = classes.filter { it.classNum !in excluded }.sumOf { it.particleCount.toLong() }
		val stale = when {
			!hasFinishedOutput -> true
			finishedKey == null -> true
			else -> key(iteration?.iteration ?: 0, excluded.toList()) != finishedKey
		}
		return Class3dSelectionState(
			iteration = iteration?.iteration ?: 0,
			excludedClassNums = excluded.toList().sorted(),
			includedCount = included,
			totalCount = classes.size,
			statusMessage = if (hasFinishedOutput) "Manual selection" else "Run the block to apply 3D class selection",
			stale = stale,
			hasFinishedOutput = hasFinishedOutput,
			numParticles = particles
		)
	}

	private fun persist() {
		if (persistInFlight) {
			persistAgain = true
			return
		}
		persistInFlight = true
		AppScope.launch {
			try {
				do {
					persistAgain = false
					commit()
				} while (persistAgain)
			} catch (t: Throwable) {
				t.reportError("Failed to save 3D class selection")
			} finally {
				persistInFlight = false
				if (persistAgain) {
					persist()
				}
			}
		}
	}

	private fun applyState(state: Class3dSelectionState) {
		onState(state)
		refreshInlineBlockFormActions()
	}

	private fun showStatus(state: Class3dSelectionState) {
		val particles = state.numParticles.formatWithDigitGroupsSeparator()
		statusElem?.content = when {
			state.totalCount <= 0 -> state.statusMessage
			else -> "${state.includedCount} of ${state.totalCount} classes selected ($particles particles). ${state.statusMessage ?: ""}"
		}
		applyState(state)
	}

	private fun openMap(classNum: Int) {
		val iteration = iterations.getOrNull(iterationIndex) ?: return
		if (upstreamJobId.isEmpty()) {
			return
		}
		routing.show(
			"/project/${project.owner.id}/${project.projectId}/$mapsUrlFragment/$upstreamJobId/maps/it${iteration.iteration}/cl$classNum"
		)
	}

	private fun key(iteration: Int, excluded: List<Int>): String =
		"$iteration:${excluded.distinct().sorted().joinToString(",")}"

	companion object {
		fun syncNode(node: Node?, jobId: String, state: Class3dSelectionState) {
			val target = node?.takeIf { it.jobId == jobId } ?: return
			target.baseJob.common.stale = state.stale
		}
	}
}
