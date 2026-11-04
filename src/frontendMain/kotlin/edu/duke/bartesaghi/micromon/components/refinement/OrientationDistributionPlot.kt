package edu.duke.bartesaghi.micromon.components.refinement

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.FileDownloadBadge
import edu.duke.bartesaghi.micromon.components.SizedPanel
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.Button
import io.kvision.html.Div
import io.kvision.html.div
import js.ResizeObserver
import js.UnshadowedWidget
import js.getHTMLElement
import js.micromonbild.MicromonBild
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.await
import kotlinx.html.div
import kotlinx.html.dom.create
import org.w3c.dom.HTMLElement
import org.w3c.fetch.*
import kotlin.math.abs
import kotlin.math.roundToInt


/**
 * Interactive view of the orientation-distribution .bild file, with the ChimeraX download.
 */
open class OrientationDistributionPlot : SizedPanel("3D Orientation Distribution", Storage.OrientationDistributionSize) {

	data class Data(
		val jobId: String,
		val reconstructionId: String,
		val classNum: Int,
		val iteration: Int
	)
	var data: Data? = null
	/** Particles in this reconstruction. Rod length is a fraction of this total. */
	var particleCount: Double? = null
		set(value) {
			field = value
			refreshColorbar()
		}

	private val bildLink = FileDownloadBadge(".bild")
	private var axesVisible = true
	private val axesButton = Button(
		"Hide axes",
		classes = setOf("btn-primary-chip", "reconstruction-bild-axes")
	).apply {
		disabled = true
		title = "Hide reference axes"
	}.onClick {
		setAxesVisible(!axesVisible)
	}
	private var colorbarVisible = true
	private val colorbarButton = Button(
		"Hide colorbar",
		classes = setOf("btn-primary-chip", "reconstruction-bild-colorbar-toggle")
	).apply {
		disabled = true
		title = "Hide the particle color scale"
	}.onClick {
		setColorbarVisible(!colorbarVisible)
	}
	private val resetButton = Button(
		"Reset",
		icon = "fas fa-undo",
		classes = setOf("btn-primary-chip", "reconstruction-bild-reset")
	).apply {
		disabled = true
		title = "Reset the 3D view"
	}.onClick {
		bildViewer?.reset()
	}
	private val bildStatus = Div(classes = setOf("empty", "reconstruction-bild-status")).apply {
		visible = false
	}
	private val bildHost = UnshadowedWidget(setOf("reconstruction-bild-view"))
	/** Screen-space legend. Red is more particles, blue is fewer. Lives on the canvas host so it stays out of KVision's DOM. */
	private val colorbar: HTMLElement = document.create.div(classes = "reconstruction-bild-colorbar") {
		title = "Red means more particles, blue means fewer"
		div(classes = "reconstruction-bild-colorbar-caption") { +"Particles" }
		div(classes = "reconstruction-bild-colorbar-tick is-max") { +"More" }
		div(classes = "reconstruction-bild-colorbar-ramp")
		div(classes = "reconstruction-bild-colorbar-tick is-min") { +"Fewer" }
	}
	private val bildControls = Div(classes = setOf("reconstruction-bild-controls")).apply {
		visible = false
		add(this@OrientationDistributionPlot.axesButton)
		add(this@OrientationDistributionPlot.colorbarButton)
		add(this@OrientationDistributionPlot.resetButton)
	}
	private var resizeObserver: ResizeObserver? = null
	/** True when the last update skipped the canvas because the host had no width. */
	private var awaitingVisibleLayout = false
	private var updateScheduled = false
	private var bildViewer: MicromonBild.Viewer? = null
	private var bildCacheKey: String? = null
	private var bildCacheText: String? = null
	private var bildFetchUrl: String? = null
	private var bildSettledKey: String? = null
	private var bildHasMesh = false
	private var bildLoadGeneration = 0

	init {

		bildHost.elem.style.display = "none"
		bildHost.elem.appendChild(colorbar)
		applyColorbar()
		addHeaderDownload(bildLink)

		div {
			add(this@OrientationDistributionPlot.bildStatus)
			add(this@OrientationDistributionPlot.bildHost)
			add(this@OrientationDistributionPlot.bildControls)
		}

		onResize = { newSize: ImageSize ->
			Storage.OrientationDistributionSize = newSize
			update()
		}

		addAfterInsertHook {
			installVisibilityRefit()
			if (awaitingVisibleLayout || data != null) {
				scheduleUpdate()
			}
		}

		addAfterDestroyHook {
			resizeObserver?.disconnect()
			resizeObserver = null
			// Reordering removes the panel and fires this hook, then inserts it again.
			// Drop the WebGL viewer, but keep the cached file so the next update can redraw it.
			bildLoadGeneration++
			bildFetchUrl = null
			disposeBildViewer()
		}

		update()
	}

	private fun installVisibilityRefit() {
		val host = getHTMLElement() ?: return
		resizeObserver?.disconnect()
		resizeObserver = ResizeObserver { entries ->
			val width = entries.firstOrNull()?.contentRect?.width ?: return@ResizeObserver
			if (width <= 0.0) {
				awaitingVisibleLayout = true
				return@ResizeObserver
			}
			if (awaitingVisibleLayout) {
				awaitingVisibleLayout = false
				scheduleUpdate()
			}
		}.also { it.observe(host) }
	}

	private fun scheduleUpdate() {
		if (updateScheduled) return
		updateScheduled = true
		window.requestAnimationFrame {
			updateScheduled = false
			update()
		}
	}

	fun update() {

		bildLink.showEmpty()

		val data = data
			?: run {
				hideBild()
				return
			}

		val bildUrl = "kv/reconstructions/${data.jobId}/${data.classNum}/${data.iteration}/bild"
		bildLink.url = bildUrl
		bildLink.filename = "${data.jobId}_${data.classNum}_${data.iteration}.bild"
		bildLink.loader = { Services.integratedRefinement.getBildData(data.jobId, data.reconstructionId) }
		bildLink.load()

		val hostWidth = getHTMLElement()?.clientWidth ?: 0
		if (hostWidth <= 0) {
			if (bildCacheKey != null && bildCacheKey != bildUrl) {
				hideBild()
			}
			awaitingVisibleLayout = true
			return
		}

		syncBild(bildUrl)
	}

	/**
	 * The projections/slices image is a 3-by-2 montage, and the resolution chart
	 * uses [defaultPlotHeight]. The card is only as wide as a 3:2 frame of that height,
	 * instead of the full image-size width.
	 */
	override fun panelWidthPx(): Int =
		viewportHeight() * 3 / 2 + 2 * CONTENT_PADDING

	private fun viewportHeight(): Int = defaultPlotHeight()

	private fun syncBild(url: String) {
		if (bildCacheKey == url && bildCacheText != null) {
			presentCachedBild(url)
			return
		}
		if (bildFetchUrl == url) return

		bildFetchUrl = url
		bildCacheKey = url
		bildCacheText = null
		bildSettledKey = null
		bildHasMesh = false
		val generation = ++bildLoadGeneration
		showBildLoading()

		AppScope.launch {
			try {
				val response = window.fetch(url).await()
				if (generation != bildLoadGeneration) return@launch
				if (response.status != 200.toShort()) {
					bildCacheText = ""
					bildSettledKey = url
					showBildUnavailable()
					return@launch
				}
				val text = response.text().await()
				if (generation != bildLoadGeneration) return@launch
				bildCacheText = text
				presentCachedBild(url)
			} catch (ex: dynamic) {
				if (generation != bildLoadGeneration) return@launch
				bildCacheText = ""
				bildSettledKey = url
				showBildUnavailable()
			} finally {
				if (generation == bildLoadGeneration) {
					bildFetchUrl = null
				}
			}
		}
	}

	private fun presentCachedBild(url: String) {
		// Moving the panel detaches it and disposes the WebGL viewer. The file is still cached.
		if (bildSettledKey == url && bildHasMesh && bildViewer != null) {
			layoutBild()
			return
		}

		val text = bildCacheText
		if (text.isNullOrEmpty()) {
			bildSettledKey = url
			bildHasMesh = false
			showBildUnavailable()
			return
		}

		val height = viewportHeight()
		val width = measureViewportWidth(height)
		if (width <= 0) {
			awaitingVisibleLayout = true
			return
		}

		val count = try {
			val viewer = ensureViewer()
			viewer.resize(width, height)
			viewer.setAxesVisible(axesVisible)
			viewer.load(text)
		} catch (ex: dynamic) {
			bildSettledKey = url
			bildHasMesh = false
			showBildUnavailable()
			return
		}
		bildSettledKey = url
		if (count <= 0) {
			bildHasMesh = false
			showBildUnavailable()
			return
		}

		bildHasMesh = true
		setBildControlsEnabled(true)
		bildStatus.content = ""
		bildStatus.visible = false
		refreshColorbar()
		layoutBild()
	}

	private fun measureViewportWidth(height: Int): Int {
		setBildHostVisible(true)
		bildHost.elem.style.height = "${height}px"
		val measured = bildHost.elem.clientWidth
		if (measured > 0) return measured
		return getHTMLElement()?.clientWidth ?: 0
	}

	private fun layoutBild() {
		val viewer = bildViewer ?: return
		val height = viewportHeight()
		val width = measureViewportWidth(height)
		if (width <= 0) return
		viewer.resize(width, height)
		window.requestAnimationFrame {
			if (bildViewer !== viewer) return@requestAnimationFrame
			val widthNow = bildHost.elem.clientWidth
			if (widthNow > 0) viewer.resize(widthNow, height)
		}
	}

	private fun ensureViewer(): MicromonBild.Viewer {
		bildViewer?.let { return it }
		val viewer = MicromonBild.Viewer()
		viewer.init(bildHost.elem)
		bildViewer = viewer
		return viewer
	}

	private fun showBildLoading() {
		disposeBildViewer()
		setBildControlsEnabled(false)
		setBildHostVisible(false)
		bildStatus.content = "Loading 3D distribution…"
		bildStatus.visible = true
	}

	private fun showBildUnavailable() {
		disposeBildViewer()
		bildHasMesh = false
		setBildControlsEnabled(false)
		setBildHostVisible(false)
		bildStatus.content = BILD_UNAVAILABLE
		bildStatus.visible = true
	}

	private fun hideBild() {
		bildLoadGeneration++
		bildFetchUrl = null
		bildCacheKey = null
		bildCacheText = null
		bildSettledKey = null
		bildHasMesh = false
		setBildControlsEnabled(false)
		disposeBildViewer()
		setBildHostVisible(false)
		bildStatus.content = ""
		bildStatus.visible = false
	}

	private fun setAxesVisible(show: Boolean) {
		axesVisible = show
		axesButton.text = if (show) "Hide axes" else "Show axes"
		axesButton.title = if (show) "Hide reference axes" else "Show reference axes"
		bildViewer?.setAxesVisible(show)
	}

	private fun setColorbarVisible(show: Boolean) {
		colorbarVisible = show
		colorbarButton.text = if (show) "Hide colorbar" else "Show colorbar"
		colorbarButton.title = if (show) "Hide the particle color scale" else "Show the particle color scale"
		applyColorbar()
	}

	private fun applyColorbar() {
		colorbar.style.display = if (colorbarVisible) "flex" else "none"
	}

	private fun refreshColorbar() {
		val count = particleCount
		val range = bildViewer?.occupancyRange()
		if (count == null || count <= 0.0 || range == null) {
			setColorbarTick("is-max", "More")
			setColorbarTick("is-min", "Fewer")
			colorbar.title = "Red means more particles, blue means fewer"
			return
		}
		val most = (range.max * count).coerceAtLeast(0.0)
		val least = (range.min * count).coerceAtLeast(0.0)
		setColorbarTick("is-max", formatParticleCount(most, least))
		setColorbarTick("is-min", formatParticleCount(least, most))
		colorbar.title = "Particles in one orientation"
	}

	/** Integers, unless rounding would hide a real gap between the two ends. */
	private fun formatParticleCount(value: Double, other: Double): String {
		val asInt = value.roundToInt().coerceAtLeast(0)
		val otherInt = other.roundToInt().coerceAtLeast(0)
		if (asInt == otherInt && abs(value - other) >= 0.05) {
			val tenths = (value * 10).roundToInt() / 10.0
			return tenths.toString()
		}
		return asInt.formatWithDigitGroupsSeparator()
	}

	private fun setColorbarTick(marker: String, label: String) {
		val tick = colorbar.querySelector(".reconstruction-bild-colorbar-tick.$marker") as? HTMLElement
		tick?.textContent = label
	}

	private fun setBildControlsEnabled(enabled: Boolean) {
		axesButton.disabled = !enabled
		colorbarButton.disabled = !enabled
		resetButton.disabled = !enabled
		bildControls.visible = enabled
	}

	private fun setBildHostVisible(show: Boolean) {
		bildHost.elem.style.display = if (show) "block" else "none"
	}

	private fun disposeBildViewer() {
		bildViewer?.dispose()
		bildViewer = null
	}

	companion object {
		/** Horizontal padding on each side of a sized-panel body. */
		private const val CONTENT_PADDING = 16
		private const val BILD_UNAVAILABLE = "3D distribution not available"
	}
}
