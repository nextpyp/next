package edu.duke.bartesaghi.micromon.components.refinement

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.SingleParticleHelixInimodel2dNode
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.*
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.html.*
import io.kvision.toast.Toast
import io.kvision.utils.px
import kotlin.js.Date


class MapsTab(
	val job: JobData,
	val state: IntegratedRefinementView.State,
	urlParams: UrlParams?,
	val showPerParticleScores: Boolean,
	val showRelionResolutionPlot: Boolean = false,
	val isMcoreRefine: Boolean = false,
	/** Per-class SSNR resolution and assignment confidence, instead of an FSC. */
	val showClass3dMetrics: Boolean = false
) : Div(classes = setOf("maps-tab")), PathableTab {

	data class UrlParams(
		val iteration: String,
		val classNum: String
	)

	companion object : RegisterableTab {

		const val pathFragment = "maps"

		override fun registerRoutes(register: TabRegistrar) {

			register(pathFragment) {
				null
			}

			register("$pathFragment/it($urlToken)/cl($urlToken)$") { params ->
				UrlParams(
					iteration = params[0],
					classNum = params[1]
				)
			}
		}

		fun path(iteration: Int?, classNum: Int?): String =
			pathFragment + if (iteration != null && classNum != null) {
				"/it$iteration/cl$classNum"
			} else {
				""
			}
	}

	override var onPathChange = {}
	override var isActiveTab = false

	private var class3dHistory: List<RelionClass3dIterationPoint>? = null

	private val iterationNav = state.iterationNav.clone()
	private val classRadio = ClassesRadio("Classes", false).apply {
		// Space the class picker away from Follow/iteration nav (inline style survives CSS cache).
		marginLeft = 16.px
	}
	private val contentElem = Div()


	init {

		// init the classes
		val allClasses = state.currentIteration
			?.let { state.reconstructions.withIteration(it) }
			?.classes
			?: emptyList()
		classRadio.count = allClasses.size

		// apply the URL params, if any
		if (urlParams != null) {
			applyUrlParams(urlParams)
		} else {

			// otherwise, leave the iteration alone (it's shared with other tabs),
			// but start by showing the first class (only used by this tab), if any
			classRadio.checkedClasses = allClasses.firstOrNull()
				?.let { listOf(it) }
				?: emptyList()
		}

		// build the UI
		div(classes = setOf("tabnav")) {
			add(this@MapsTab.iterationNav)
			add(this@MapsTab.classRadio)
		}
		add(contentElem)

		update()

		// wire up events to listen to any future changes
		iterationNav.onShow = {
			update()
			// only update the path if we're the active tab, to prevent races
			if (isActiveTab) {
				onPathChange()
			}
		}
		classRadio.onUpdate = {
			update()
			onPathChange()
		}
	}

	private fun applyUrlParams(params: UrlParams) {

		val iterations = state.reconstructions.iterations
			.takeIf { it.isNotEmpty() }
			?: return

		// apply the iteration
		val iteration = params.iteration
			.toIntOrNull()
			?.takeIf { it >= iterations.first() && it <= iterations.last() }
			?: return
		state.currentIteration = iteration

		// apply the class
		val classes = state.reconstructions.withIteration(iteration)
			?.classes
			?.takeIf { it.isNotEmpty() }
			?: return
		val classNum = params.classNum
			.toIntOrNull()
			?.takeIf { it >= classes.first() && it <= classes.last() }
			?: return
		classRadio.checkedClasses = listOf(classNum)
	}

	override fun path(): String {
		val iteration = state.currentIteration
		val classNum = classRadio.checkedClasses
			.firstOrNull()
		return path(iteration, classNum)
	}

	fun update() {

		// clear the previous contents
		contentElem.removeAll()

		val iteration = state.currentIteration
			?: run {
				contentElem.emptyMessage("No iteration selected")
				return
			}

		// update the classes radio
		classRadio.count = state.reconstructions.withIteration(iteration)?.classes?.size ?: 0

		val classNum = classRadio.checkedClasses
			.firstOrNull()
			?: run {
				contentElem.emptyMessage("No class selected")
				return
			}

		val reconstruction = state.reconstructions
			.withIteration(iteration)
			?.withClass(classNum)
			?: run {
				contentElem.emptyMessage("No reconstruction to show")
				return
			}

		showReconstruction(reconstruction)
	}

	fun show(reconstruction: ReconstructionData) {

		// clear the previous contents
		contentElem.removeAll()

		// update the classes radio
		classRadio.count = state.reconstructions.withIteration(reconstruction.iteration)?.classes?.size ?: 0
		classRadio.checkedClasses = listOf(reconstruction.classNum)

		showReconstruction(reconstruction)
	}

	private fun showReconstruction(reconstruction: ReconstructionData) {

		val selectionTitle =
			"Iteration ${reconstruction.iteration}, Class ${reconstruction.classNum}"

		contentElem.flatLazyTabPanel {
			persistence = Storage::mapsTabReconstructionSubTabIndex
			addTab(selectionTitle) { lazyTab ->
				this@MapsTab.addReconstructionContent(lazyTab.elem, reconstruction)
			}
			if (this@MapsTab.job.clientInfo == SingleParticleHelixInimodel2dNode) {
				addTab("Reprojections", "fas fa-images") { lazyTab ->
					lazyTab.elem.add(HelixReprojectionsPanels(this@MapsTab.job, reconstruction.iteration))
				}
			}
			addLogTab("Processed on ${Date(reconstruction.timestamp).toLocaleString()}") {
				Services.integratedRefinement.getLog(this@MapsTab.job.jobId, reconstruction.id)
			}
		}.reapplyTabLinkClasses()
	}

	private fun downloadTypes(reconstruction: ReconstructionData, lastIteration: Int?): List<MRCType> {
		if (isMcoreRefine) {
			return if (reconstruction.iteration == lastIteration) {
				listOf(MRCType.HALF1, MRCType.HALF2, MRCType.FILTSHARP, MRCType.CROP, MRCType.FULL)
			} else {
				listOf(MRCType.FILTSHARP, MRCType.CROP, MRCType.FULL)
			}
		}
		return if (reconstruction.iteration == lastIteration) {
			listOf(MRCType.HALF1, MRCType.HALF2, MRCType.CROP, MRCType.FULL)
		} else {
			listOf(MRCType.CROP, MRCType.FULL)
		}
	}

	private fun addReconstructionContent(container: Container, reconstruction: ReconstructionData) {

		// Make the downloads button
		val lastIteration = state.reconstructions.iterations
			.lastOrNull()
		container.add(MapDownloads(job, reconstruction, downloadTypes(reconstruction, lastIteration)))

		val mapImage = MapImage(job.jobId, reconstruction)
		val fsc = if (!showRelionResolutionPlot && !showClass3dMetrics) FSCPlot() else null
		val relionResolutionPlot = if (showRelionResolutionPlot) RelionCurrentResolutionPlot() else null
		val class3dAccuracy = if (showClass3dMetrics) {
			RelionClass3dMetricPlot(RelionClass3dPlotKind.AngularAccuracy, Storage.Class3dAccuracyPlotSize)
		} else {
			null
		}
		val hist = OrientationDefocusPlots()
		val distribution = if (showClass3dMetrics || job.clientInfo == SingleParticleHelixInimodel2dNode) {
			null
		} else {
			OrientationDistributionPlot().apply {
				data = OrientationDistributionPlot.Data(
					this@MapsTab.job.jobId,
					reconstruction.id,
					reconstruction.classNum,
					reconstruction.iteration
				)
			}
		}
		val plot = RefinementStatistics()

		// show the per-particle scores, if needed
		val scoresPanel = if (showPerParticleScores) {
			val panel = SizedPanel(
				"Per-Particle Scores",
				Storage.perParticleScoresSize ?: ImageSize.Medium
			)
			var exists = true
			val img = panel.image("/kv/reconstructions/${job.jobId}/${reconstruction.classNum}/${reconstruction.iteration}/images/perParticleScores")
			fun resizeImage() {
				if (exists) {
					img.setStyle("width", "100%")
					img.setStyle("max-width", "100%")
				} else {
					img.src = "img/placeholder/${panel.size}"
					img.removeStyle("width")
					img.removeStyle("max-width")
				}
			}
			resizeImage()
			panel.onResize = { size ->
				Storage.perParticleScoresSize = size
				resizeImage()
			}
			img.onEvent {
				error = {
					// if the image load fails, remember that it doesn't exist so we can do something else
					if (exists) {
						exists = false
						resizeImage()
					}
				}
			}
			panel
		} else {
			null
		}

		container.addRearrangeablePanels(
			RearrangeablePanels.REFINEMENT_MAPS,
			buildList {
				add("map" to mapImage)
				(fsc ?: relionResolutionPlot)?.let { add("resolution" to it) }
				class3dAccuracy?.let { add("accuracy" to it) }
				distribution?.let { add("distribution" to it) }
				add("orientation" to hist)
				add("statistics" to plot)
				scoresPanel?.let { add("scores" to it) }
			}
		)

		if (showClass3dMetrics) {
			applyClass3dPlots(class3dAccuracy, reconstruction)
		}

		AppScope.launch {

			val loading = loading("Loading plots ...")
			val reconstructionPlotData = try {
				Services.integratedRefinement.getReconstructionPlotsData(job.jobId, reconstruction.id)
			} catch (t: Throwable) {
				Toast.errorMessage(t, "Failed to load reconstruction plot data")
				return@launch
			} finally {
				remove(loading)
			}

			fsc?.let {
				it.data = reconstructionPlotData
				it.update()
			}
			relionResolutionPlot?.let { plot ->
				plot.currentIteration = reconstruction.iteration
				val latestReconstruction = state.reconstructions.iterations
					.lastOrNull()
					?.let { iteration ->
						state.reconstructions.withIteration(iteration)?.withClass(reconstruction.classNum)
					}
				val resolutionHistory = if (
					latestReconstruction != null &&
					latestReconstruction.id != reconstruction.id
				) {
					try {
						Services.integratedRefinement
							.getReconstructionPlotsData(job.jobId, latestReconstruction.id)
							.plots
							.relionResolutionHistory
					} catch (_: Throwable) {
						null
					}
				} else {
					null
				}
				plot.data = resolutionHistory
					?: reconstructionPlotData.plots.relionResolutionHistory
				plot.update()
			}
			hist.data = OrientationDefocusPlots.Data(
				job,
				reconstruction,
				reconstructionPlotData
			)
			hist.update()
			distribution?.particleCount = reconstructionPlotData.metadata.particlesUsed
			distribution?.update()
			plot.data = reconstructionPlotData
			plot.update()
		}
	}

	private fun applyClass3dPlots(
		accuracy: RelionClass3dMetricPlot?,
		reconstruction: ReconstructionData
	) {
		fun paint(history: List<RelionClass3dIterationPoint>) {
			for (plot in listOfNotNull(accuracy)) {
				plot.history = history
				plot.selectedClasses = listOf(reconstruction.classNum)
				plot.currentIteration = reconstruction.iteration
				plot.update()
			}
		}
		class3dHistory?.let {
			paint(it)
			return
		}
		AppScope.launch {
			val history = try {
				Services.integratedRefinement.getRelionClass3dHistory(job.jobId)
			} catch (t: Throwable) {
				Toast.errorMessage(t, "Failed to load Class3D metrics")
				emptyList()
			}
			class3dHistory = history
			paint(history)
		}
	}

	fun showClass(classNum: Int) {
		classRadio.checkedClasses = listOf(classNum)
		update()
	}
}
