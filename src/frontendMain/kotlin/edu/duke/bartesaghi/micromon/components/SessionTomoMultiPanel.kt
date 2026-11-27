package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.pyp.TiltSeriesesData
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.toFixed
import io.kvision.html.Div
import io.kvision.html.div
import kotlin.js.Date
import kotlin.math.abs

class SessionTomoMultiPanel(
	val session: SessionData,
	val tiltSerieses: TiltSeriesesData,
	val tiltSeries: TiltSeriesData,
	val denoise: Boolean = false,
	val segmentation: Boolean = false,
	val half1Exists: Boolean = false,
	val half2Exists: Boolean = false
): Div(classes = setOf("tomo-multipanel")) {

	private var currentTiltFramesTab: Double? = null
	private var currentTiltCTFTab: Double? = null

	private val ctfMultiTiltPlot = CTFMultiTiltPlot("/kv/tomographySession/${session.sessionId}/${tiltSeries.id}/2dCtfTiltMontage${tiltSeries.sessionUrlVersion}")
	private val driftBarPlot = FrameMotionDriftPlot("/kv/tomographySession/${session.sessionId}/${tiltSeries.id}/rawTiltSeriesMontage${tiltSeries.sessionUrlVersion}")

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

	val particlesImage = TomoParticlesImage.forSession(session, tiltSerieses, tiltSeries)

	private val alignedTiltSeriesImage = PlayableSpritePanel(
		"/kv/tomographySession/${session.sessionId}/${tiltSeries.id}/alignedTiltSeriesMontage${tiltSeries.sessionUrlVersion}",
		"Aligned Tilt Series",
		Storage::spriteAlignedTiltSeriesSize,
		reserveAspectDims = tiltSeries.imageDims,
		aspectCacheKey = PanelLayoutCache.ALIGNED_TILT,
		measureDims = tiltSeries.imageDimsForMeasure()
	)

	val denoisedTomogramImage = TomoParticlesImage.forSession(session, tiltSerieses, tiltSeries, spriteUrl = "/kv/tomographySession/${session.sessionId}/${tiltSeries.id}/denoisedTomogramMontage${tiltSeries.sessionUrlVersion}", placeholderOnError = true)

	val segmentedTomogramImage = TomoParticlesImage.forSession(session, tiltSerieses, tiltSeries, spriteUrl = "/kv/tomographySession/${session.sessionId}/${tiltSeries.id}/segmentedTomogramMontage${tiltSeries.sessionUrlVersion}", placeholderOnError = true)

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

	private val recDownloadBadge = FileDownloadBadge(
		filetype = ".rec",
		url = "kv/tomographySession/${session.sessionId}/${tiltSeries.id}/rec",
		filename = "${session.sessionId}_${tiltSeries.id}.rec",
		loader = { Services.tomographySessions.recData(session.sessionId, tiltSeries.id) }
	)

	private val binAliDownloadBadge = FileDownloadBadge(
		filetype = ".ali",
		url = "kv/tomographySession/${session.sessionId}/${tiltSeries.id}/binAli",
		filename = "${tiltSeries.id}_bin.ali",
		loader = { Services.tomographySessions.binAliData(session.sessionId, tiltSeries.id) }
	)

	private val denoiseDownloadBadge = FileDownloadBadge(
		filetype = ".rec",
		url = "kv/tomographySession/${session.sessionId}/${tiltSeries.id}/den",
		filename = "${session.sessionId}_${tiltSeries.id}_den.rec",
		loader = { Services.tomographySessions.denData(session.sessionId, tiltSeries.id) }
	)

	private val segDownloadBadge = FileDownloadBadge(
		filetype = ".rec",
		url = "kv/tomographySession/${session.sessionId}/${tiltSeries.id}/seg",
		filename = "${session.sessionId}_${tiltSeries.id}_seg.rec",
		loader = { Services.tomographySessions.segData(session.sessionId, tiltSeries.id) }
	)

	private val recDownloadBadgeHalf1 = FileDownloadBadge(
		filetype = ".rec",
		url = "kv/tomographySession/${session.sessionId}/${tiltSeries.id}/recHalf1",
		filename = "${session.sessionId}_${tiltSeries.id}_half1.rec",
		loader = { Services.tomographySessions.recDataHalf1(session.sessionId, tiltSeries.id) }
	)

	private val recDownloadBadgeHalf2 = FileDownloadBadge(
		filetype = ".rec",
		url = "kv/tomographySession/${session.sessionId}/${tiltSeries.id}/recHalf2",
		filename = "${session.sessionId}_${tiltSeries.id}_half2.rec",
		loader = { Services.tomographySessions.recDataHalf2(session.sessionId, tiltSeries.id) }
	)

	private val particlesImageHalf1 = TomoParticlesImage.forSession(session, tiltSerieses, tiltSeries, spriteUrl = "/kv/tomographySession/${session.sessionId}/${tiltSeries.id}/reconstructionTiltSeriesMontageHalf1${tiltSeries.sessionUrlVersion}", placeholderOnError = true)

	private val particlesImageHalf2 = TomoParticlesImage.forSession(session, tiltSerieses, tiltSeries, spriteUrl = "/kv/tomographySession/${session.sessionId}/${tiltSeries.id}/reconstructionTiltSeriesMontageHalf2${tiltSeries.sessionUrlVersion}", placeholderOnError = true)

	/**
	 * Keeps the z-slice slider in sync across tomogram views (reconstruction, denoised,
	 * segmented, half-tomograms). Switching tabs preserves the user's chosen slice.
	 */
	private val sliceSync = SliceIndexSync()

	init {
		// Register tomogram slice views so their z-slice sliders stay in sync across tabs.
		// All views are derived from the same volume, so they share numSlices.
		sliceSync.add(particlesImage.playableSprite)
		if (half1Exists) sliceSync.add(particlesImageHalf1.playableSprite)
		if (half2Exists) sliceSync.add(particlesImageHalf2.playableSprite)
		if (denoise) sliceSync.add(denoisedTomogramImage.playableSprite)
		if (segmentation) sliceSync.add(segmentedTomogramImage.playableSprite)

		alignedTiltSeriesImage.addHeaderDownload(binAliDownloadBadge)
		particlesImage.addHeaderDownload(recDownloadBadge)
		if (half1Exists) particlesImageHalf1.addHeaderDownload(recDownloadBadgeHalf1)
		if (half2Exists) particlesImageHalf2.addHeaderDownload(recDownloadBadgeHalf2)
		if (denoise) denoisedTomogramImage.addHeaderDownload(denoiseDownloadBadge)
		if (segmentation) segmentedTomogramImage.addHeaderDownload(segDownloadBadge)
	}

	val tabs = flatLazyTabPanel {

		// DSLs make it super annoying to get to the outer scope
		val self = this@SessionTomoMultiPanel

		persistence = Storage::tomographyPreprocessingMultiPanelTabIndex

		// Same three components as the Table tab Details panel
		addTab(self.tiltSeries.id) { lazyTab ->
			lazyTab.elem.addRearrangeablePanels(
				RearrangeablePanels.TOMO_SUMMARY,
				listOf(
					"image" to SessionTiltSeriesImage(self.session, self.tiltSeries).apply {
						loadParticles()
					},
					"ctf1d" to SessionTiltSeries1DPlot(self.session, self.tiltSeries).apply {
						loadData()
					},
					"ctf2d" to SessionTiltSeries2DPlot(self.session, self.tiltSeries)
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
					"motion" to SessionTiltSeriesMotionPlot(self.session, self.tiltSeries).apply {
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
			lazyTab.elem.addRearrangeablePanelItems(
				RearrangeablePanels.TOMO_VOLUME,
				listOf(
					RearrangeablePanels.Item("tomogram", self.particlesImage, self.particlesImage.playableSprite),
					RearrangeablePanels.Item("sideview", SessionTomoSideViewImage(self.session.sessionId, self.tiltSeries.id, self.tiltSeries.sideViewDimsForMeasure()))
				)
			)
		}

		if (self.half1Exists) {
			addTab("Half 1") { lazyTab ->
				lazyTab.elem.addRearrangeablePanelItems(
					RearrangeablePanels.TOMO_VOLUME,
					listOf(
						RearrangeablePanels.Item("tomogram", self.particlesImageHalf1, self.particlesImageHalf1.playableSprite),
						RearrangeablePanels.Item("sideview", SessionTomoSideViewImage(self.session.sessionId, self.tiltSeries.id, self.tiltSeries.sideViewDimsForMeasure(), pathSuffix = "Half1"))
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
						RearrangeablePanels.Item("sideview", SessionTomoSideViewImage(self.session.sessionId, self.tiltSeries.id, self.tiltSeries.sideViewDimsForMeasure(), pathSuffix = "Half2"))
					)
				)
			}
		}

		if (self.denoise) {
			addTab("Denoised") { lazyTab ->
				lazyTab.elem.addRearrangeablePanelItems(
					RearrangeablePanels.TOMO_VOLUME,
					listOf(
						RearrangeablePanels.Item("tomogram", self.denoisedTomogramImage, self.denoisedTomogramImage.playableSprite),
						RearrangeablePanels.Item("sideview", SessionTomoSideViewDenoiseImage(self.session.sessionId, self.tiltSeries.id, self.tiltSeries.sideViewDimsForMeasure()))
					)
				)
			}
		}

		if (self.segmentation) {
			addTab("Segmentation") { lazyTab ->
				lazyTab.elem.addRearrangeablePanelItems(
					RearrangeablePanels.TOMO_VOLUME,
					listOf(
						RearrangeablePanels.Item("tomogram", self.segmentedTomogramImage, self.segmentedTomogramImage.playableSprite),
						RearrangeablePanels.Item("sideview", SessionTomoSideViewSegImage(self.session.sessionId, self.tiltSeries.id, self.tiltSeries.sideViewDimsForMeasure()))
					)
				)
			}
		}

		addLogTab("Processed on ${Date(self.tiltSeries.timestamp).toLocaleString()}") {
			Services.sessions.dataLog(self.session.sessionId, self.tiltSeries.id)
		}
	}

	suspend fun load() {

		// Retrieve data
		val metadata = Services.tomographySessions.getDriftMetadata(session.sessionId, tiltSeries.id)
			.unwrap()
		if (metadata != null) {
			val motionData = metadata.drifts.map { MotionData(it.map { xy -> xy.x }, it.map { xy -> xy.y }) }

			val initialIndexToShow = run {
				// Try to find the zero-tilt data, if possible
				val tempIndex = metadata.tilts.indexOf(0.0)
				// Otherwise, use the smallest tilt available
				if (tempIndex >= 0) tempIndex else metadata.tilts.indexOf(metadata.tilts.minByOrNull { abs(it) })
			}

			// Alignment tab
			alignedTiltSeriesImage.load(metadata.tilts.size, metadata.tilts.size / 2 - 1) { sprite ->
				// after loading finishes, add a horizontal reference line to the alignment
				sprite.div(classes = setOf("tilt-reference-line")) {
					div() // NOTE: this div is the line itself, the outer div is a container
				}
			}

			// CTF tab
			ctfMultiTiltPlot.myOnClick = { index ->
				currentTiltCTFTab = metadata.tilts[index]
				ctf1DPlot.setData(metadata.ctfProfiles[index])
				if (!ctf2dImage.showing) {
					ctf2dImage.myShow(index)
				}
				else ctf2dImage.sprite?.index = index
				ctf2dImage.setStatusText(
					"DF1 ${metadata.ctfValues[index].defocus1.toFixed(1)} A, " +
					"DF2 ${metadata.ctfValues[index].defocus2.toFixed(1)} A, " +
					"Angast ${metadata.ctfValues[index].astigmatism.toFixed(1)}\u00b0, " +
					"Score ${metadata.ctfValues[index].cc.toFixed(2)}"
				)
			}
			ctf2dImage.load(metadata.tilts.size)
			ctfMultiTiltPlot.setData(metadata)

			// Movie frames (Tilts) tab
			driftBarPlot.myOnClick = { index ->
				currentTiltFramesTab = metadata.tilts[index]
				motionPlot.setData(motionData[index])
				if (!rawTiltSeriesImage.showing) {
					rawTiltSeriesImage.myShow(index)
				}
				else rawTiltSeriesImage.sprite?.index = index
			}
			rawTiltSeriesImage.load(metadata.tilts.size)
			rawTiltSeriesImage.sprite?.let { it.div(classes = setOf("tilt-angle-line")).div().apply {
				this.setStyle("transform", "rotate(${90.0 + metadata.tiltAxisAngle}deg)")
				it.add(it.img) // Move the image element after the tilt angle line (i.e. reorder the DOM)
							   // Ideally, there would have been an insertBefore method for this...
			} }
			rawTiltSeriesImage.setStatusText("Tilt axis angle ${metadata.tiltAxisAngle.toFixed(1)}\u00b0")

			driftBarPlot.setData(metadata, motionData, null)

			// Load the data corresponding to the initial index we want to show, determined above
			ctfMultiTiltPlot.myOnClick(initialIndexToShow)
			driftBarPlot.myOnClick(initialIndexToShow)
		}

		recDownloadBadge.load()
		binAliDownloadBadge.load()
		if (half1Exists) {
			recDownloadBadgeHalf1.load()
		}
		if (half2Exists) {
			recDownloadBadgeHalf2.load()
		}
		if (denoise) {
			denoiseDownloadBadge.load()
		}
		if (segmentation) {
			segDownloadBadge.load()
		}

		// load the particles image
		particlesImage.load()
		if (half1Exists) {
			particlesImageHalf1.load()
		}
		if (half2Exists) {
			particlesImageHalf2.load()
		}
		if (denoise) {
			denoisedTomogramImage.load()
		}
		if (segmentation) {
			segmentedTomogramImage.load()
		}

		reapplyLogTabAlignment()
	}
}
