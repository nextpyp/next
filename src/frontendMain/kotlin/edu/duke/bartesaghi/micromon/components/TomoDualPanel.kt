package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.addBefore
import edu.duke.bartesaghi.micromon.pyp.TiltSeriesesData
import edu.duke.bartesaghi.micromon.pyp.TiltSeriesesParticlesData
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.toFixed
import io.kvision.core.Container
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.toast.Toast
import io.kvision.toast.ToastOptions
import io.kvision.toast.ToastPosition
import kotlin.js.Date
import kotlin.math.abs


/*
 * WARNING:
 *
 * SessionTomoMultiPanel is a copy of this code that does mostly the same thing,
 * but has some subtle differences.
 *
 * If you're in here fixing things, also check to see if you need to fix the same thing in SessionTomoMultiPanel!!
 *
 * TODO: maybe someday we can merge TomoDualPanel and SessionTomoDualPanel together?
 */

class TomoDualPanel(
	val project: ProjectData,
	val job: JobData,
	val tiltSerieses: TiltSeriesesData,
	val tiltSeries: TiltSeriesData,
	val showDenoised: Boolean = false,
	val showSegmented: Boolean = false,
	val showScores: Boolean = false,
	val showScoreMetrics: Boolean = true,
	val showHeatMap: Boolean = false,
	val showIsonetOutputs: Boolean = false,
	val hideSideViews: Boolean = true,
	val hideDownloadBadges: Boolean = false,
	val hideOriginalTabWhenOnlyTab: Boolean = false,
	/** Title for the first ("Original") tab. Defaults to "Original"; picking views pass the tilt-series name. */
	val originalTabTitle: String = "Original",
	val pickingControls: SingleListParticleControls? = null
): Div(classes = setOf("tomo-multipanel")) {

	val particlesImage = TomoParticlesImage.forProject(project, job, tiltSerieses, tiltSeries, pickingControls)

	val segmentedTomogramImage = TomoParticlesImage.forProject(project, job, tiltSerieses, tiltSeries, spriteUrl = "/kv/jobs/${job.jobId}/data/${tiltSeries.id}/segmentedTomogramMontage")

	val denoisedTomogramImage = TomoParticlesImage.forProject(project, job, tiltSerieses, tiltSeries, pickingControls, spriteUrl = "/kv/jobs/${job.jobId}/data/${tiltSeries.id}/denoisedTomogramMontage")

	val scoresTomogramImage = TomoParticlesImage.forProject(project, job, tiltSerieses, tiltSeries, pickingControls, panelName="Correlation Scores", spriteUrl = "/kv/jobs/${job.jobId}/data/${tiltSeries.id}/reconstructionScoreMontage")

	val heatMapTomogramImage = TomoParticlesImage.forProject(project, job, tiltSerieses, tiltSeries, panelName="Heat Map", spriteUrl = "/kv/jobs/${job.jobId}/data/${tiltSeries.id}/predOutTiltSeriesMontage")

	val isonetDenoisedTomogramImage = TomoParticlesImage.forProject(project, job, tiltSerieses, tiltSeries, panelName="Corrected", spriteUrl = "/kv/jobs/${job.jobId}/data/${tiltSeries.id}/isonetDenoisedTiltSeriesMontage")

	val isonetMaskedTomogramImage = TomoParticlesImage.forProject(project, job, tiltSerieses, tiltSeries, panelName="Mask", spriteUrl = "/kv/jobs/${job.jobId}/data/${tiltSeries.id}/isonetMaskedTiltSeriesMontage")

	/**
	 * Keeps the z-slice slider in sync across tomogram views (original, denoised,
	 * segmented, scores, heat map, isonet outputs). Switching tabs preserves the
	 * user's chosen slice. All views share the same numSlices since they're derived
	 * from the same tilt series volume.
	 */
	private val sliceSync = SliceIndexSync()

	private val recDownloadBadge = FileDownloadBadge(
		filetype = ".rec file",
		url = "kv/jobs/${job.jobId}/data/${tiltSeries.id}/rec",
		filename = "${job.jobId}_${tiltSeries.id}.rec",
		loader = { Services.jobs.recData(job.jobId, tiltSeries.id) }
	)

	private val segmentedDownloadBadge = FileDownloadBadge(
		filetype = "_seg.rec file",
		url = "kv/jobs/${job.jobId}/data/${tiltSeries.id}/seg",
		filename = "${job.jobId}_${tiltSeries.id}_seg.rec",
		loader = { Services.jobs.segData(job.jobId, tiltSeries.id) }
	)

	private val denoisedDownloadBadge = FileDownloadBadge(
		filetype = "_den.rec file",
		url = "kv/jobs/${job.jobId}/data/${tiltSeries.id}/den",
		filename = "${job.jobId}_${tiltSeries.id}_den.rec",
		loader = { Services.jobs.denData(job.jobId, tiltSeries.id) }
	)

	private val scoresDownloadBadge = FileDownloadBadge(
		filetype = "_scores.mrc file",
		url = "kv/jobs/${job.jobId}/data/${tiltSeries.id}/scr",
		filename = "${job.jobId}_${tiltSeries.id}_scores.mrc",
		loader = { Services.jobs.scrData(job.jobId, tiltSeries.id) }
	)

	private val hasNonOriginalTabs =
		showSegmented || showDenoised || showScores || showHeatMap || showIsonetOutputs
	private val showOriginalAsTab = !(hideOriginalTabWhenOnlyTab && !hasNonOriginalTabs)

	/** Panels that edit the same 3D picking list ([pickingControls]); keep markers in sync when one updates. */
	private fun pickingSyncedTomoOverlays(): List<TomoParticlesImage> = buildList {
		add(particlesImage)
		if (showDenoised) add(denoisedTomogramImage)
		if (showScores) add(scoresTomogramImage)
	}

	/**
	 * When one tomogram overlay adds/removes a particle or the list reloads,
	 * the others must refetch markers or switching tabs looks like coordinates disappeared.
	 */
	fun bindPickingParticlesSync(onParticlesChange: (() -> Unit)?) {
		if (pickingControls == null) return
		val overlays = pickingSyncedTomoOverlays()
		// One shared handler replaces per-widget installs so switching lists refreshes every overlay.
		pickingControls.onListChange = {
			AppScope.launch {
				overlays.forEach { it.loadParticles() }
				onParticlesChange?.invoke()
			}
		}
		if (overlays.size <= 1) {
			onParticlesChange?.let { cb ->
				overlays.forEach { it.onParticlesChange = cb }
			}
			return
		}
		for (overlay in overlays) {
			overlay.onParticlesChange = {
				onParticlesChange?.invoke()
				AppScope.launch {
					overlays.forEach { it.loadParticles() }
				}
				Unit
			}
		}
	}

	init {
		// Register tomogram slice views so their z-slice sliders stay in sync across tabs.
		// Only register views that will actually be loaded (matching the conditions in [load]),
		// so panels for hidden tabs don't accumulate pending indices for nothing.
		sliceSync.add(particlesImage.playableSprite)
		if (showSegmented) sliceSync.add(segmentedTomogramImage.playableSprite)
		if (showDenoised) sliceSync.add(denoisedTomogramImage.playableSprite)
		if (showScores) sliceSync.add(scoresTomogramImage.playableSprite)
		if (showHeatMap) sliceSync.add(heatMapTomogramImage.playableSprite)
		if (showIsonetOutputs) {
			sliceSync.add(isonetDenoisedTomogramImage.playableSprite)
			sliceSync.add(isonetMaskedTomogramImage.playableSprite)
		}
	}

	var tabs = if (showOriginalAsTab || hasNonOriginalTabs) flatLazyTabPanel {

		// DSLs make it super annoying to get to the outer scope
		val self = this@TomoDualPanel

		persistence = Storage::tomographyPreprocessingMultiPanelTabIndex

		if (self.showOriginalAsTab) {
			val lzOriginal = addTab(self.originalTabTitle) { lazyTab ->
				self.addOriginalContent(lazyTab.elem)
			}
			if (self.pickingControls != null) {
				lzOriginal.onActivate = {
					AppScope.launch {
						self.particlesImage.loadParticles()
					}
				}
			}
		}

		if ( self.showSegmented == true ) {
			addTab("Segmentation") { lazyTab ->
				if ( self.hideDownloadBadges == false ){
					lazyTab.elem.add(self.segmentedDownloadBadge)
				}
				lazyTab.elem.add(self.segmentedTomogramImage)
				if ( self.hideSideViews == false ){
					lazyTab.elem.add(TomoSideViewSegImage(self.job.jobId, self.tiltSeries.id, self.tiltSeries.sideViewDimsForMeasure()))
				}
			}
		}

		if ( self.showDenoised == true ) {
			val lzDenoised = addTab("Denoised") { lazyTab ->
				if ( self.hideDownloadBadges == false ){
					lazyTab.elem.add(self.denoisedDownloadBadge)
				}
				lazyTab.elem.add(self.denoisedTomogramImage)
				if ( self.hideSideViews == false ){
					lazyTab.elem.add(TomoSideViewDenoiseImage(self.job.jobId, self.tiltSeries.id, self.tiltSeries.sideViewDimsForMeasure()))
				}
			}
			if (self.pickingControls != null) {
				lzDenoised.onActivate = {
					AppScope.launch {
						self.denoisedTomogramImage.loadParticles()
					}
				}
			}
		}

		if ( self.showScores == true ) {
			val lzScores = addTab("Particle Picking Diagnostics") { lazyTab ->
					if ( self.hideDownloadBadges == false ){
						lazyTab.elem.add(self.scoresDownloadBadge)
					}
					lazyTab.elem.add(self.scoresTomogramImage)
					if ( self.showScoreMetrics == true ){
						lazyTab.elem.add(TomoPytomImages("Extraction Graph", "pytomTiltSeriesExtractionGraph", self.job.jobId, self.tiltSeries.id))
						lazyTab.elem.add(TomoPytomImages("ROC Estimation", "pytomTiltSeriesRoc", self.job.jobId, self.tiltSeries.id))
					}
				}
			if (self.pickingControls != null) {
				lzScores.onActivate = {
					AppScope.launch {
						self.scoresTomogramImage.loadParticles()
					}
				}
			}
		}

		if ( self.showHeatMap == true ) {
			addTab("Heat Map") { lazyTab ->
					lazyTab.elem.add(self.heatMapTomogramImage)
				}
		}

		if ( self.showIsonetOutputs == true ) {
			addTab("Corrected") { lazyTab ->
					lazyTab.elem.add(self.isonetDenoisedTomogramImage)
				}
			addTab("Masked") { lazyTab ->
					lazyTab.elem.add(self.isonetMaskedTomogramImage)
				}
		}

		addLogTab("Processed on ${Date(self.tiltSeries.timestamp).toLocaleString()}") {
			Services.jobs.getLog(self.job.jobId, self.tiltSeries.id)
		}

	} else null

	init {
		if (!showOriginalAsTab && !hasNonOriginalTabs) {
			tabs = flatLazyTabPanel {
				val self = this@TomoDualPanel

				persistence = Storage::tomographyPreprocessingMultiPanelTabIndex
				addTab(self.originalTabTitle) { lazyTab ->
					self.addOriginalContent(lazyTab.elem)
				}
				addLogTab("Processed on ${Date(self.tiltSeries.timestamp).toLocaleString()}") {
					Services.jobs.getLog(self.job.jobId, self.tiltSeries.id)
				}
			}
		}
	}

	private fun addOriginalContent(container: Container) {
		if (hideDownloadBadges == false) {
			container.add(recDownloadBadge)
		}
		container.add(particlesImage)
		if (hideSideViews == false) {
			container.add(TomoSideViewImage(job.jobId, tiltSeries.id, tiltSeries.sideViewDimsForMeasure()))
		}
	}

	suspend fun load() {

		recDownloadBadge.load()

		// load the particles image
		particlesImage.load()
		
		if ( showSegmented == true ) {
			segmentedTomogramImage.load()
			segmentedDownloadBadge.load()
		}

		if ( showDenoised == true ) {
			denoisedTomogramImage.load()
			denoisedDownloadBadge.load()
		}

		if ( showScores == true ) {
			scoresTomogramImage.load()
			scoresDownloadBadge.load()
		}

		if ( showHeatMap == true ) {
			heatMapTomogramImage.load()
		}

		if ( showIsonetOutputs == true ) {
			isonetDenoisedTomogramImage.load()
			isonetMaskedTomogramImage.load()
		}

		reapplyLogTabAlignment()
    }
}