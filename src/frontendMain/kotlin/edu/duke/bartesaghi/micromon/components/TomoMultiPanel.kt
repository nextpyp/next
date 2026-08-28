package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.addBefore
import edu.duke.bartesaghi.micromon.pyp.TiltSeriesesData
import edu.duke.bartesaghi.micromon.pyp.TiltSeriesesParticlesData
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.toFixed
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.toast.Toast
import io.kvision.toast.ToastOptions
import io.kvision.toast.ToastPosition
import kotlin.js.Date
import kotlin.math.abs
import kotlin.math.roundToInt


/*
 * WARNING:
 *
 * SessionTomoMultiPanel is a copy of this code that does mostly the same thing,
 * but has some subtle differences.
 *
 * If you're in here fixing things, also check to see if you need to fix the same thing in SessionTomoMultiPanel!!
 *
 * TODO: maybe someday we can merge TomoMultiPanel and SessionTomoMultiPanel together?
 */

class TomoMultiPanel(
	val project: ProjectData,
	val job: JobData,
	val tiltSerieses: TiltSeriesesData,
	val tiltSeries: TiltSeriesData,
	val pickingControls: MultiListParticleControls? = null,
	/**
	 * Blocks with a single fixed particle list (eg particle imports) have nothing to pick or
	 * choose, so they can hide the list bar while still showing the markers it feeds.
	 */
	val showPickingControls: Boolean = true,
	val tomoRecGenerateHalves: Boolean? = null,
	val half1Exists: Boolean = false,
	val half2Exists: Boolean = false
): Div(classes = setOf("tomo-multipanel")) {

	private var currentTiltFramesTab: Double? = null
	private var currentTiltCTFTab: Double? = null

	/** Called after tilt exclusions are successfully saved; parameter is tiltSeries.id. Use to refresh gallery overlay. */
	var onTiltExclusionChanged: ((String) -> Unit)? = null

	/** Called after exclusions are applied to every tilt-series. */
	var onTiltExclusionsAppliedToAll: (() -> Unit)? = null

	/** When the tilt-grid dialog closes on a different series, show that series in the Live nav. */
	var onLeaveGridAt: ((Int) -> Unit)? = null

	/** Include/exclude the current tilt-series from the raw-tilts dialog. */
	var seriesInclusion: InclusionPropagation? = null
		set(value) {
			field = value
			driftBarPlot.seriesInclusion = value?.let { inc ->
				TiltGridSeriesInclusion(
					isExcluded = { inc.isExcluded(exclusionTiltSeriesId) },
					canToggle = { inc.canToggle() },
					onToggle = { inc.toggleExcluded(exclusionTiltSeriesId) }
				)
			}
		}

	private var exclusionTiltSeriesId = tiltSeries.id
	private var tiltGridLoadJob: kotlinx.coroutines.Job? = null
	private var tiltGridNav: BigListNav? = null

	private val ctfMultiTiltPlot = CTFMultiTiltPlot("/kv/jobs/${job.jobId}/data/${tiltSeries.id}/2dCtfTiltMontage")
	private val driftBarPlot = FrameMotionDriftPlot("/kv/jobs/${job.jobId}/data/${tiltSeries.id}/rawTiltSeriesMontage")

	private val ctf1DPlot = CTF1DPlot(
		loader = {
			AvgRotData(emptyList(), emptyList(), emptyList(), emptyList(), 0.0)
		},
		titler = {
			if (currentTiltCTFTab == null) {
				"Select a point or hover over chart to view CTF data"
			} else {
				"CTF for tilt angle ${currentTiltCTFTab.toFixed(1)}\u00b0"
			}
		}
	)

	private val motionPlot = MotionPlot(
		loader = {
			MotionData(emptyList(), emptyList())
		},
		titler = {
			if (currentTiltFramesTab == null) {
				"Select a bar or hover over chart to view motion data"
			} else {
				"Motion for tilt angle ${currentTiltFramesTab.toFixed(1)}\u00b0"
			}
		}
	)

	val particlesImage = TomoParticlesImage.forProject(project, job, tiltSerieses, tiltSeries, pickingControls)
	val virionThresholds = TomoVirionThresholds(project, job, tiltSeries)

	/**
	 * Keeps the z-slice slider in sync across all tomogram views (original, denoised,
	 * segmented, half-tomograms). Switching tabs preserves the user's chosen slice.
	 * All views share the same number of z-slices since they're derived from the
	 * same volume (see TomoParticlesImage.load uses tiltSeries.imageDims.numSlices).
	 */
	private val sliceSync = SliceIndexSync()

	private val alignedTiltSeriesImage = PlayableSpritePanel(
		"/kv/jobs/${job.jobId}/data/${tiltSeries.id}/alignedTiltSeriesMontage",
		"Aligned Tilt Series",
		Storage::spriteAlignedTiltSeriesSize,
		reserveAspectDims = tiltSeries.imageDims,
		aspectCacheKey = PanelLayoutCache.ALIGNED_TILT,
		measureDims = tiltSeries.imageDimsForMeasure()
	)

	val denoisedTomogramImage = TomoParticlesImage.forProject(project, job, tiltSerieses, tiltSeries, spriteUrl = "/kv/jobs/${job.jobId}/data/${tiltSeries.id}/denoisedTomogramMontage")

	val segmentedTomogramImage = TomoParticlesImage.forProject(project, job, tiltSerieses, tiltSeries, spriteUrl = "/kv/jobs/${job.jobId}/data/${tiltSeries.id}/segmentedTomogramMontage")

	private val ctf2dImage = SpritePanel(
		ctfMultiTiltPlot.ctf2dImageSource,
		"2D CTF Profile",
		Storage::spriteCtf2dPlotSize,
		"Select a point or hover over chart to view CTF data",
		aspectCacheKey = PanelLayoutCache.CTF_2D_SPRITE
	)

	private val rawTiltSeriesImage = SpritePanel(
		driftBarPlot.rawTiltSeriesImageSource,
		"Tilted Image",
		Storage::spriteTiltSeriesMicrographSize,
		"Select a bar or hover over chart to view micrograph",
		aspectCacheKey = PanelLayoutCache.RAW_TILT,
		measureDims = tiltSeries.imageDimsForMeasure()
	)

	private val binAliDownloadBadge = FileDownloadBadge(
		filetype = ".ali",
		url = "kv/jobs/${job.jobId}/data/${tiltSeries.id}/binAli",
		filename = "${tiltSeries.id}_bin.ali",
		loader = { Services.jobs.binAliData(job.jobId, tiltSeries.id) }
	)

	private val recDownloadBadge = FileDownloadBadge(
		filetype = ".rec",
		url = "kv/jobs/${job.jobId}/data/${tiltSeries.id}/rec",
		filename = "${job.jobId}_${tiltSeries.id}.rec",
		loader = { Services.jobs.recData(job.jobId, tiltSeries.id) }
	)

	private val denoisedDownloadBadge = FileDownloadBadge(
		filetype = ".rec",
		url = "kv/jobs/${job.jobId}/data/${tiltSeries.id}/den",
		filename = "${job.jobId}_${tiltSeries.id}_den.rec",
		loader = { Services.jobs.denData(job.jobId, tiltSeries.id) }
	)

	private val segmentedDownloadBadge = FileDownloadBadge(
		filetype = ".rec",
		url = "kv/jobs/${job.jobId}/data/${tiltSeries.id}/seg",
		filename = "${job.jobId}_${tiltSeries.id}_seg.rec",
		loader = { Services.jobs.segData(job.jobId, tiltSeries.id) }
	)

	private val recDownloadBadgeHalf1 = FileDownloadBadge(
		filetype = ".rec",
		url = "kv/jobs/${job.jobId}/data/${tiltSeries.id}/recHalf1",
		filename = "${job.jobId}_${tiltSeries.id}_half1.rec",
		loader = { Services.jobs.recDataHalf1(job.jobId, tiltSeries.id) }
	)

	private val recDownloadBadgeHalf2 = FileDownloadBadge(
		filetype = ".rec",
		url = "kv/jobs/${job.jobId}/data/${tiltSeries.id}/recHalf2",
		filename = "${job.jobId}_${tiltSeries.id}_half2.rec",
		loader = { Services.jobs.recDataHalf2(job.jobId, tiltSeries.id) }
	)

	private val particlesImageHalf1 = TomoParticlesImage.forProject(project, job, tiltSerieses, tiltSeries, pickingControls, spriteUrl = "/kv/jobs/${job.jobId}/data/${tiltSeries.id}/reconstructionTiltSeriesMontageHalf1")

	private val particlesImageHalf2 = TomoParticlesImage.forProject(project, job, tiltSerieses, tiltSeries, pickingControls, spriteUrl = "/kv/jobs/${job.jobId}/data/${tiltSeries.id}/reconstructionTiltSeriesMontageHalf2")

	init {
		// Register tomogram slice views so their z-slice sliders stay in sync across tabs.
		// All views are derived from the same volume, so they share numSlices and a slice
		// index is meaningful across them.
		sliceSync.add(particlesImage.playableSprite)
		sliceSync.add(denoisedTomogramImage.playableSprite)
		sliceSync.add(segmentedTomogramImage.playableSprite)
		if (half1Exists) sliceSync.add(particlesImageHalf1.playableSprite)
		if (half2Exists) sliceSync.add(particlesImageHalf2.playableSprite)

		alignedTiltSeriesImage.addHeaderDownload(binAliDownloadBadge)
		particlesImage.addHeaderDownload(recDownloadBadge)
		denoisedTomogramImage.addHeaderDownload(denoisedDownloadBadge)
		segmentedTomogramImage.addHeaderDownload(segmentedDownloadBadge)
		if (half1Exists) particlesImageHalf1.addHeaderDownload(recDownloadBadgeHalf1)
		if (half2Exists) particlesImageHalf2.addHeaderDownload(recDownloadBadgeHalf2)

		driftBarPlot.onPrepareGrid = { ensureGridNav() }
		driftBarPlot.onGridHidden = {
			val index = tiltGridNav?.currentIndex
			val openedIndex = tiltSerieses.tiltSerieses.indexOfFirst { it.id == tiltSeries.id }
			if (index != null && index != openedIndex) {
				onLeaveGridAt?.invoke(index)
			}
		}
	}

	private fun ensureGridNav() {
		if (tiltGridNav != null) return
		val currentIndex = tiltSerieses.tiltSerieses.indexOfFirst { it.id == exclusionTiltSeriesId }
			.let { index -> if (index >= 0) index else tiltSerieses.tiltSerieses.indices.lastOrNull() }
		val nav = BigListNav(
			items = tiltSerieses.tiltSerieses,
			initialIndex = currentIndex,
			initialLive = null,
			onSearch = tiltSerieses::searchById
		) { index ->
			showTiltSeriesInGrid(index)
		}
		tiltGridNav = nav
		driftBarPlot.seriesNav = nav
	}

	private fun rawTiltImageSrc(tiltSeriesId: String) =
		"/kv/jobs/${job.jobId}/data/$tiltSeriesId/rawTiltSeriesMontage"

	private fun showTiltSeriesInGrid(index: Int) {
		val ts = tiltSerieses.tiltSerieses.getOrNull(index) ?: return
		tiltGridLoadJob?.cancel()
		tiltGridLoadJob = AppScope.launch {
			exclusionTiltSeriesId = ts.id
			val metadata = Services.jobs.getDriftMetadata(job.jobId, ts.id).unwrap()
			val tilts = metadata?.tilts ?: emptyList()
			val exclusions = Services.jobs.getTiltExclusions(job.jobId, ts.id)
			driftBarPlot.loadTilts(rawTiltImageSrc(ts.id), tilts, exclusions, ts.id)
		}
	}

	private fun saveTiltExclusions(indices: List<Int>, value: Boolean, allSeries: Boolean = false) {
		if (indices.isEmpty()) return
		val tiltSeriesId = exclusionTiltSeriesId
		AppScope.launch {
			val toastOptions = ToastOptions(positionClass = ToastPosition.BOTTOMRIGHT)
			try {
				val action = if (value) "Ignored" else "Included"
				val tiltPart = if (indices.size == 1) {
					"tilt ${indices.first()}"
				} else {
					"${indices.size} tilts"
				}
				if (allSeries) {
					val ids = tiltSerieses.tiltSerieses.map { it.id }
					Services.jobs.setTiltExclusionsForJob(job.jobId, ids, indices, value)
					onTiltExclusionsAppliedToAll?.invoke()
					Toast.success(
						message = "$action $tiltPart by image index on ${ids.size} tilt-series",
						options = toastOptions
					)
				} else {
					if (indices.size == 1) {
						Services.jobs.setTiltExclusion(job.jobId, tiltSeriesId, indices.first(), value)
					} else {
						Services.jobs.setTiltExclusions(job.jobId, tiltSeriesId, indices, value)
					}
					onTiltExclusionChanged?.invoke(tiltSeriesId)
					Toast.success(
						message = "$action $tiltPart",
						options = toastOptions
					)
				}
			} catch (err: dynamic) {
				Toast.error(
					message = err.toString(),
					options = toastOptions
				)
			}
		}
	}

	private fun saveTiltExclusionsByAngle(angle: Double, match: TiltAngleMatch, value: Boolean) {
		AppScope.launch {
			val toastOptions = ToastOptions(positionClass = ToastPosition.BOTTOMRIGHT)
			try {
				val ids = tiltSerieses.tiltSerieses.map { it.id }
				Services.jobs.setTiltExclusionsForJobByAngle(job.jobId, ids, angle, match, value)
				onTiltExclusionsAppliedToAll?.invoke()
				val action = if (value) "Ignored" else "Included"
				val tenths = (angle * 10.0).roundToInt()
				val angleLabel = if (tenths % 10 == 0) {
					"${tenths / 10}\u00b0"
				} else {
					"${tenths / 10.0}\u00b0"
				}
				val target = when (match) {
					TiltAngleMatch.Equal -> "tilt angle $angleLabel"
					TiltAngleMatch.Lower -> "tilts below $angleLabel"
					TiltAngleMatch.Higher -> "tilts above $angleLabel"
				}
				Toast.success(
					message = "$action $target on ${ids.size} tilt-series",
					options = toastOptions
				)
			} catch (err: dynamic) {
				Toast.error(
					message = err.toString(),
					options = toastOptions
				)
			}
		}
	}

	val tabs = flatLazyTabPanel {

		// DSLs make it super annoying to get to the outer scope
		val self = this@TomoMultiPanel

		persistence = Storage::tomographyPreprocessingMultiPanelTabIndex

		// Same three components as the Table tab Details panel
		addTab(self.tiltSeries.id) { lazyTab ->
			lazyTab.elem.addRearrangeablePanels(
				RearrangeablePanels.TOMO_SUMMARY,
				listOf(
					"image" to TiltSeriesImage(self.project, self.job, self.tiltSeries).apply {
						loadParticles()
					},
					"ctf1d" to TiltSeries1DPlot(self.job, self.tiltSeries).apply {
						loadData()
					},
					"ctf2d" to TiltSeries2DPlot(self.job, self.tiltSeries)
				)
			)
		}

		addTab("Tilts") { lazyTab ->
			lazyTab.elem.addRearrangeablePanels(
				RearrangeablePanels.TOMO_TILTS,
				listOf(
					"drift" to self.driftBarPlot,
					"raw" to self.rawTiltSeriesImage,
					"motion" to self.motionPlot
				)
			)
			self.driftBarPlot.replot()
			self.motionPlot.replot()
		}

		addTab("Alignment") { lazyTab ->
			lazyTab.elem.addRearrangeablePanels(
				RearrangeablePanels.TOMO_ALIGNMENT,
				listOf(
					"aligned" to self.alignedTiltSeriesImage,
					"motion" to TiltSeriesMotionPlot(self.job, self.tiltSeries).apply {
						loadData()
					}
				)
			)
		}

		addTab("CTF") { lazyTab ->
			lazyTab.elem.addRearrangeablePanels(
				RearrangeablePanels.TOMO_CTF,
				listOf(
					"multitilt" to self.ctfMultiTiltPlot,
					"ctf2d" to self.ctf2dImage,
					"ctf1d" to self.ctf1DPlot
				)
			)
			self.ctfMultiTiltPlot.replot()
		}

		addTab("Tomogram") { lazyTab ->
			if (self.showPickingControls) {
				self.pickingControls?.let { lazyTab.elem.add(it) }
			}
			lazyTab.elem.addRearrangeablePanelItems(
				RearrangeablePanels.TOMO_VOLUME,
				listOf(
					RearrangeablePanels.Item("tomogram", self.particlesImage, self.particlesImage.playableSprite),
					RearrangeablePanels.Item("sideview", TomoSideViewImage(self.job.jobId, self.tiltSeries.id, self.tiltSeries.sideViewDimsForMeasure()))
				)
			)
		}

		if (self.half1Exists) {
			addTab("Half 1") { lazyTab ->
				lazyTab.elem.addRearrangeablePanelItems(
					RearrangeablePanels.TOMO_VOLUME,
					listOf(
						RearrangeablePanels.Item("tomogram", self.particlesImageHalf1, self.particlesImageHalf1.playableSprite),
						RearrangeablePanels.Item("sideview", TomoSideViewImage(self.job.jobId, self.tiltSeries.id, self.tiltSeries.sideViewDimsForMeasure(), pathSuffix = "Half1"))
					)
				)
			}
		}
		if (self.half2Exists) {
			addTab("Half 2") { lazyTab ->
				lazyTab.elem.addRearrangeablePanelItems(
					RearrangeablePanels.TOMO_VOLUME,
					listOf(
						RearrangeablePanels.Item("tomogram", self.particlesImageHalf2, self.particlesImageHalf2.playableSprite),
						RearrangeablePanels.Item("sideview", TomoSideViewImage(self.job.jobId, self.tiltSeries.id, self.tiltSeries.sideViewDimsForMeasure(), pathSuffix = "Half2"))
					)
				)
			}
		}

		if (self.tiltSerieses.particles is TiltSeriesesParticlesData.VirusMode) {
			addTab("Segmentation") { lazyTab ->
				lazyTab.elem.add(self.virionThresholds)
				if (!self.virionThresholds.hasSelectedVirion()) {
					self.virionThresholds.selectDefaultVirion()
				}
			}
		}

		if ( self.job is TomographyPreprocessingData || self.job is TomographyDenoisingEvalData ) {
			addTab("Denoised") { lazyTab ->
				lazyTab.elem.addRearrangeablePanelItems(
					RearrangeablePanels.TOMO_VOLUME,
					listOf(
						RearrangeablePanels.Item("tomogram", self.denoisedTomogramImage, self.denoisedTomogramImage.playableSprite),
						RearrangeablePanels.Item("sideview", TomoSideViewDenoiseImage(self.job.jobId, self.tiltSeries.id, self.tiltSeries.sideViewDimsForMeasure()))
					)
				)
			}
		}

		if ( self.job is TomographyPreprocessingData || self.job is TomographySegmentationOpenData ) {
			addTab("Segmentation") { lazyTab ->
				lazyTab.elem.addRearrangeablePanelItems(
					RearrangeablePanels.TOMO_VOLUME,
					listOf(
						RearrangeablePanels.Item("tomogram", self.segmentedTomogramImage, self.segmentedTomogramImage.playableSprite),
						RearrangeablePanels.Item("sideview", TomoSideViewSegImage(self.job.jobId, self.tiltSeries.id, self.tiltSeries.sideViewDimsForMeasure()))
					)
				)
			}
		}

		addLogTab("Processed on ${Date(self.tiltSeries.timestamp).toLocaleString()}") {
			Services.jobs.getLog(self.job.jobId, self.tiltSeries.id)
		}
	}

	suspend fun load() {

		// Retrieve data
		val metadata = Services.jobs.getDriftMetadata(job.jobId, tiltSeries.id)
			.unwrap()
		if (metadata != null) {

			// Alignment tab
			alignedTiltSeriesImage.load(metadata.tilts.size, metadata.tilts.size / 2 - 1) { sprite ->
				// after loading finishes, add a horizontal reference line to the alignment
				sprite.div(classes = setOf("tilt-reference-line")) {
					div() // NOTE: this div is the line itself, the outer div is a container
				}
			}

			// CTF tab
			ctfMultiTiltPlot.myOnClick = { index ->
				currentTiltCTFTab = metadata.tilts.getOrNull(index)
				metadata.ctfProfiles.getOrNull(index)?.let { ctf1DPlot.setData(it) }
				if (!ctf2dImage.showing) {
					ctf2dImage.myShow(index)
				} else {
					ctf2dImage.sprite?.index = index
				}
				val ctfValue = metadata.ctfValues.getOrNull(index)
				ctf2dImage.setStatusText(
					"DF1 ${ctfValue?.let { it.defocus1.toFixed(1) } ?: "?"} A, " +
					"DF2 ${ctfValue?.let { it.defocus2.toFixed(1) } ?: "?"} A, " +
					"Angast ${ctfValue?.let { it.astigmatism.toFixed(1) } ?: "?"}\u00b0, " +
					"Score ${ctfValue?.let { it.cc.toFixed(2) } ?: "?"}"
				)
			}
			ctf2dImage.load(metadata.tilts.size)
			ctfMultiTiltPlot.setData(metadata)

			// reshape the point lists into a list of struct-of-arrays
			val motionData = metadata.drifts.map { points ->
				MotionData(
					x = points.map { it.x },
					y = points.map { it.y }
				)
			}

			// Movie frames (Tilts) tab
			driftBarPlot.myOnClick = { index ->
				metadata.tilts.getOrNull(index)?.let { currentTiltFramesTab = it }
				motionData.getOrNull(index)?.let { motionPlot.setData(it) }
				if (!rawTiltSeriesImage.showing) {
					rawTiltSeriesImage.myShow(index)
				} else {
					rawTiltSeriesImage.sprite?.index = index
				}
			}
			rawTiltSeriesImage.load(metadata.tilts.size)
			rawTiltSeriesImage.sprite?.let { sprite ->

				// add the tilt line before the sprite image
				val line = Div(classes = setOf("tilt-angle-line")) {
					div {
						setStyle("transform", "rotate(${90.0 + metadata.tiltAxisAngle}deg)")
					}
				}
				sprite.addBefore(line, sprite.img)
			}
			rawTiltSeriesImage.setStatusText("Tilt axis angle ${metadata.tiltAxisAngle.toFixed(1)}\u00b0")

			driftBarPlot.setData(metadata, motionData, Services.jobs.getTiltExclusions(job.jobId, tiltSeries.id), tiltSeries.id)
			driftBarPlot.onSaveTiltExclusion = { index, value ->
				saveTiltExclusions(listOf(index), value)
			}
			driftBarPlot.onSaveTiltExclusionRange = { indices, value ->
				saveTiltExclusions(indices, value)
			}
			driftBarPlot.onSaveTiltExclusionRangeAllSeries = { indices, value ->
				saveTiltExclusions(indices, value, allSeries = true)
			}
			driftBarPlot.onSaveTiltExclusionAllSeriesByAngle = { angle, match, value ->
				saveTiltExclusionsByAngle(angle, match, value)
			}

			// Try to find the zero-tilt data, if possible
			val initialIndexToShow = metadata.tilts.indexOf(0.0)
				.takeIf { it >= 0 }
				?: run {
					// otherwise, pick the smallest tilt available
					metadata.tilts.withIndex()
						.minByOrNull { (_, tilt) -> abs(tilt) }
						?.let { (i, _) -> i }
				}
			if (initialIndexToShow != null) {
				ctfMultiTiltPlot.myOnClick(initialIndexToShow)
				driftBarPlot.myOnClick(initialIndexToShow)
			}
		}

		val condition = true

		binAliDownloadBadge.load()
		recDownloadBadge.load()
		if ( condition == true ) {
			denoisedDownloadBadge.load()
			segmentedDownloadBadge.load()
		}
		if (half1Exists) {
			recDownloadBadgeHalf1.load()
		}
		if (half2Exists) {
			recDownloadBadgeHalf2.load()
		}

		// load the particles image
		particlesImage.load()
		if ( condition == true ){
			denoisedTomogramImage.load()
			segmentedTomogramImage.load()
		}
		if (half1Exists) {
			particlesImageHalf1.load()
		}
		if (half2Exists) {
			particlesImageHalf2.load()
		}

		// load thresholds for the threshold picker, if needed
		virionThresholds.load()

		reapplyLogTabAlignment()
    }
}
