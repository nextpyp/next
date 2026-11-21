package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.Identified
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.ifNonExistentUsePlaceholder
import edu.duke.bartesaghi.micromon.revalidate
import edu.duke.bartesaghi.micromon.pyp.ArgValues
import edu.duke.bartesaghi.micromon.pyp.gainFliph
import edu.duke.bartesaghi.micromon.pyp.gainFlipv
import edu.duke.bartesaghi.micromon.pyp.gainRotation
import edu.duke.bartesaghi.micromon.services.GainCheckData
import edu.duke.bartesaghi.micromon.services.ImageSize
import io.kvision.core.onEvent
import io.kvision.html.Button
import io.kvision.html.Div
import io.kvision.html.Image
import io.kvision.html.Span
import io.kvision.html.div
import io.kvision.utils.perc
import io.kvision.utils.px
import js.ResizeObserver
import js.getHTMLElement
import js.unshadow
import kotlinx.browser.document
import kotlinx.browser.window
import org.khronos.webgl.Uint8ClampedArray
import org.khronos.webgl.get
import org.w3c.dom.CanvasRenderingContext2D
import org.w3c.dom.HTMLCanvasElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLImageElement
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt


/**
 * The orientation pyp will apply to the gain reference.
 *
 * pyp applies these in a fixed order: horizontal flip, then vertical flip, then a whole
 * number of quarter turns. Anything previewing that orientation has to follow the same
 * order or it will mislead.
 */
data class GainTransform(
	val fliph: Boolean = false,
	val flipv: Boolean = false,
	/**
	 * Quarter turns, normalized to 0..3, matching pyp's `gain_rotation`.
	 *
	 * pyp rotates with `numpy.rot90`, which turns counter-clockwise once row indices are
	 * rendered downwards, so increasing this turns the image counter-clockwise on screen.
	 * pyp's own form labels the parameter "Clockwise rotation", which does not match what
	 * it does; the preview follows the behaviour rather than the label.
	 */
	val rotation: Int = 0
) {

	fun cssClasses(): Set<String> =
		buildSet {
			if (rotation != 0) {
				add("rot-$rotation")
			}
			if (fliph) {
				add("flip-h")
			}
			if (flipv) {
				add("flip-v")
			}
		}

	/** Whether the rotation exchanges width and height. */
	val swapsAspect: Boolean get() =
		rotation % 2 != 0

	val isIdentity: Boolean get() =
		!fliph && !flipv && rotation == 0

	fun rotated(delta: Int): GainTransform =
		copy(rotation = ((rotation + delta) % 4 + 4) % 4)

	fun describe(): String =
		"rotation $rotation, flip H ${fliph.mark()}, flip V ${flipv.mark()}"

	private fun Boolean.mark(): String =
		if (this) "yes" else "no"

	companion object {

		/** Every class [cssClasses] can produce, so stale ones can be cleared. */
		val allCssClasses: Set<String> =
			setOf("rot-1", "rot-2", "rot-3", "flip-h", "flip-v")
	}
}


fun ArgValues.toGainTransform(): GainTransform =
	GainTransform(
		fliph = gainFliph ?: false,
		flipv = gainFlipv ?: false,
		rotation = ((gainRotation ?: 0) % 4 + 4) % 4
	)


/** How a pair of images is arranged. */
enum class GainCheckLayout(override val id: String, val label: String) : Identified {

	SideBySide("side", "Side by side"),
	Overlay("overlay", "Overlay");

	val cssClass: String get() =
		"layout-$id"

	companion object {

		val allCssClasses: Set<String> =
			values().map { it.cssClass }.toSet()
	}
}


/**
 * Which of a superimposed pair shows, and how the two composite.
 *
 * The layers are named by position rather than by content, since both pairs in this view are
 * superimposed the same way: one image laid over another at the same size and place.
 */
enum class GainCheckLayer(override val id: String) : Identified {

	Base("base"),
	Blend("blend"),
	Difference("difference"),
	Top("top");

	val cssClass: String get() =
		"layer-$id"

	fun label(names: GainLayerNames): String =
		when (this) {
			Base -> names.baseLabel
			Blend -> "Blend"
			Difference -> "Difference"
			Top -> names.topLabel
		}

	fun tip(names: GainLayerNames): String =
		when (this) {
			Base -> "Show only the ${names.base}"
			Blend -> "Show the ${names.top} half-transparent over the ${names.base}"
			Difference -> "Subtract the images, so whatever they agree on goes black"
			Top -> "Show only the ${names.top}"
		}

	companion object {

		val allCssClasses: Set<String> =
			values().map { it.cssClass }.toSet()
	}
}


/** What a superimposed pair's two layers are, for labelling the controls. */
class GainLayerNames(
	val baseLabel: String,
	val base: String,
	val topLabel: String,
	val top: String
)


/**
 * Gain reference orientation check for an import block.
 *
 * Two pairs of images are shown. The first pairs the uncorrected frame average with the
 * untransformed gain reference, under controls that turn and flip the reference, so an orientation
 * can be judged directly. The second pairs the correction that orientation would produce, computed
 * in the browser as the controls move, with the corrected image the last run actually wrote, so it
 * is also clear whether committing to a run would change anything.
 */
class GainCheckPanels(
	/** Where the preview images are served, e.g. `/kv/jobs/<jobId>` or `/kv/sessions/<sessionId>/gainCheck` */
	imageBaseUrl: String,
	gainCheck: GainCheckData?,
	initialTransform: GainTransform = GainTransform(),
	onApply: (suspend (GainTransform) -> Boolean)? = null,
	/** Appended to every image URL, e.g. `?v=<timestamp>` so re-runs aren't served from the browser cache */
	imageQuery: String = "",
) : Div(classes = setOf("gain-check-panels")) {

	companion object {
		fun jobImageBaseUrl(jobId: String) = "/kv/jobs/$jobId"
		fun sessionImageBaseUrl(sessionId: String) = "/kv/sessions/$sessionId/gainCheck"
	}

	private val correctionPanel = GainCorrectionPanel(imageBaseUrl, imageQuery, gainCheck, initialTransform)
	private val comparePanel = GainComparePanel(imageBaseUrl, imageQuery, gainCheck, initialTransform, onApply) { transform ->
		correctionPanel.transform = transform
	}

	init {
		add(comparePanel)
		add(correctionPanel)
	}
}


/**
 * The layout and layer chips both image pairs present.
 *
 * Both pairs are arranged the same way, so they offer the same two choices: how the pair sits, and,
 * while superimposed, which of the two shows.
 */
private class GainOverlayControls(
	names: GainLayerNames,
	onLayout: (GainCheckLayout) -> Unit,
	onLayer: (GainCheckLayer) -> Unit
) {

	private val layoutButtons = GainCheckLayout.values().associateWith { option ->
		Button(option.label, classes = setOf("btn-primary-chip", "gain-check-chip"))
			.apply { title = "Show the images ${option.label.lowercase()}" }
	}

	private val layerButtons = GainCheckLayer.values().associateWith { option ->
		Button(option.label(names), classes = setOf("btn-primary-chip", "gain-check-chip"))
			.apply { title = option.tip(names) }
	}

	/** Segmented group for the layout choice, to sit in a panel's control row. */
	val layoutGroup = Div(classes = setOf("gain-check-chip-group"))

	/** The layer chips, which only mean anything while the images are superimposed. */
	val layerElem = Div(classes = setOf("gain-check-layers"))

	init {

		for ((option, button) in layoutButtons) {
			layoutGroup.add(button)
			button.onClick { onLayout(option) }
		}

		for ((option, button) in layerButtons) {
			layerElem.add(button)
			button.onClick { onLayer(option) }
		}
	}

	fun update(layout: GainCheckLayout, layer: GainCheckLayer) {

		for ((option, button) in layoutButtons) {
			button.toggleActive(option == layout)
		}
		for ((option, button) in layerButtons) {
			button.toggleActive(option == layer)
		}

		layerElem.visible = layout == GainCheckLayout.Overlay
	}
}


private class GainComparePanel(
	private val imageBaseUrl: String,
	private val imageQuery: String,
	private val gainCheck: GainCheckData?,
	initialTransform: GainTransform,
	private val onApply: (suspend (GainTransform) -> Boolean)?,
	private val onTransformChange: (GainTransform) -> Unit
) : SizedPanel(
	"Gain Reference Orientation",
	Storage.gainCheckImageSize,
	// the side-by-side layout shows two images at this size, so Large would overflow
	defaultToLarge = false
) {

	private fun ImageSize.frameAverageUrl() =
		"$imageBaseUrl/frameAverageImage/$id$imageQuery"

	private fun ImageSize.gainReferenceUrl() =
		"$imageBaseUrl/gainReferenceImage/$id$imageQuery"

	/** Starts from the block's current parameters, so the user can verify what they already set. */
	private var transform = initialTransform

	private var layout = storedCompareLayout()
	private var layer = Storage.gainCheckLayer ?: GainCheckLayer.Blend

	// Aspects are needed to reserve the space each image will occupy. The sidecar dimensions are
	// pre-binning, but the previews preserve the aspect, so either source works; measuring the
	// images covers jobs that ran before the sidecar existed.
	private var movieAspect: Double? = gainCheck?.movieAspect()
	private var gainAspect: Double? = gainCheck?.gainAspect()

	private val frameImage = Image("", classes = setOf("gain-check-image", dynamicImageClassName))
	private val gainImage = Image("", classes = setOf("gain-check-image", dynamicImageClassName))
	private val frameBox = Div(classes = setOf("gain-check-box"))
	private val gainBox = Div(classes = setOf("gain-check-box"))
	private val frameItem = Div(classes = setOf("gain-check-item"))
	private val gainItem = Div(classes = setOf("gain-check-item", "item-top"))

	/** Holds both images; classes on this element decide which layout and layer are showing. */
	private val compareElem = Div(classes = setOf("gain-check-overlay"))

	private val readoutElem = Span(transform.describe(), classes = setOf("gain-check-readout"))

	/** Kept to hand because a quarter turn exchanges the gain reference's width and height. */
	private val gainCaptionElem = Div(classes = setOf("gain-check-caption"))

	private val profiles = GainProfilePlots(imageBaseUrl, imageQuery)

	private val controlBtnClasses = setOf("btn-primary-chip", "panel-control-btn")

	// FontAwesome 5 has no fa-rotate-*; fa-undo and fa-redo are its circular arrows
	private val rotateCcwButton = Button("", icon = "fas fa-undo", classes = controlBtnClasses)
		.apply { title = "Rotate counter-clockwise" }
	private val rotateCwButton = Button("", icon = "fas fa-redo", classes = controlBtnClasses)
		.apply { title = "Rotate clockwise" }
	private val flipHButton = Button("", icon = "fas fa-arrows-alt-h", classes = controlBtnClasses)
		.apply { title = "Flip horizontally" }
	private val flipVButton = Button("", icon = "fas fa-arrows-alt-v", classes = controlBtnClasses)
		.apply { title = "Flip vertically" }
	private val resetButton = Button("Reset", classes = setOf("btn-primary-chip", "gain-check-reset"))
		.apply { title = "Clear all transforms" }
	private val applyButton = Button("Apply to parameters", classes = setOf("btn-primary-chip", "gain-check-chip"))
		.apply { title = "Write these values into the block parameters" }

	private val controls = GainOverlayControls(
		GainLayerNames(
			baseLabel = "Average",
			base = "frame average",
			topLabel = "Gain ref",
			top = "gain reference"
		),
		onLayout = { option ->
			layout = option
			Storage.gainCheckLayout = option
			update()
		},
		onLayer = { option ->
			layer = option
			Storage.gainCheckLayer = option
			update()
		}
	)

	/**
	 * Panel body width; the side-by-side layout has to fit two images at the chosen size.
	 *
	 * SizedPanel's constructor calls this, which is before any field of this class exists, so it
	 * reads the stored layout rather than the field. The two never disagree: every layout change
	 * is written to storage before the width is recomputed.
	 */
	override fun panelWidthPx(): Int =
		when (storedCompareLayout()) {
			GainCheckLayout.SideBySide -> 2*size.approxWidth
			GainCheckLayout.Overlay -> size.approxWidth
		}

	private fun update() {

		// SizedPanel only refreshes the width on resize, but the layout changes it too
		width = panelWidthPx().px

		for (cssClass in GainTransform.allCssClasses) {
			gainImage.removeCssClass(cssClass)
		}
		for (cssClass in transform.cssClasses()) {
			gainImage.addCssClass(cssClass)
		}

		compareElem.applyOverlayClasses(layout, layer)
		controls.update(layout, layer)

		applyAspects()

		gainCaptionElem.content = gainCheckCaptionText(
			gainCheck?.gain,
			gainCheck?.gainDimensionsFormatted(transform.rotation)
		)

		readoutElem.content = transform.describe()
		flipHButton.toggleActive(transform.fliph)
		flipVButton.toggleActive(transform.flipv)
		resetButton.disabled = transform.isIdentity

		// the setter redraws, so the curves follow the same transform the images are showing
		profiles.transform = transform
	}

	/**
	 * Reserves the space each image needs, as a shape rather than as a number of pixels.
	 *
	 * Both the panel and the images are subject to caps that are only known once the browser has
	 * laid them out: the panel is `max-width: 96%` of whatever it sits in. Any height worked out
	 * here from the requested width would therefore be wrong whenever a cap applied, which is what
	 * left the two images at different sizes and their boxes padded. Giving each box an aspect
	 * ratio instead lets its height follow the width the browser actually settled on.
	 */
	private fun applyAspects() {

		frameBox.setAspect(movieAspect)

		// An odd rotation turns the image's bounds on their side, so its box needs the aspect
		// inverted. The image is sized relative to that box, which pre-swaps its layout box so the
		// turned image lands the right way round and still exactly fills the space reserved.
		gainBox.setAspect(gainAspect?.let { aspect ->
			if (transform.swapsAspect) {
				1.0/aspect
			} else {
				aspect
			}
		})
		gainImage.width =
			if (transform.swapsAspect) {
				(100.0*(gainAspect ?: 1.0)).perc
			} else {
				100.perc
			}
	}

	private fun set(newTransform: GainTransform) {
		transform = newTransform
		update()
		onTransformChange(newTransform)
	}

	init {

		frameImage.src = size.frameAverageUrl()
		frameImage.ifNonExistentUsePlaceholder(size)
		gainImage.src = size.gainReferenceUrl()
		gainImage.ifNonExistentUsePlaceholder(size)

		// jobs from before the sidecar existed have no dimensions, so measure the images
		measureAspect(frameImage, movieAspect) { movieAspect = it }
		measureAspect(gainImage, gainAspect) { gainAspect = it }

		div(classes = setOf("gain-check-controls")) {
			add(this@GainComparePanel.controls.layoutGroup)
			add(this@GainComparePanel.rotateCcwButton)
			add(this@GainComparePanel.rotateCwButton)
			add(this@GainComparePanel.flipHButton)
			add(this@GainComparePanel.flipVButton)
			add(this@GainComparePanel.resetButton)
		}

		add(controls.layerElem)

		// The same two elements serve both layouts, so CSS can switch between them without
		// rebuilding the DOM and making the browser re-fetch the images.
		frameBox.add(frameImage)
		gainBox.add(gainImage)
		frameItem.add(Div("Frame average (uncorrected)", classes = setOf("gain-check-label")))
		frameItem.add(frameBox)
		frameItem.addGainCheckCaption(gainCheck?.movie, gainCheck?.movieDimensionsFormatted())
		gainItem.add(Div("Gain reference (transformed)", classes = setOf("gain-check-label")))
		gainItem.add(gainBox)
		if (gainCheck?.gain != null || gainCheck?.gainDimensions != null) {
			gainItem.add(gainCaptionElem)
		}
		compareElem.add(frameItem)
		compareElem.add(gainItem)
		add(compareElem)
		add(profiles)

		div(classes = setOf("gain-check-footer")) {
			add(this@GainComparePanel.readoutElem)
			if (this@GainComparePanel.onApply != null) {
				add(this@GainComparePanel.applyButton)
			}
		}

		rotateCcwButton.onClick { set(transform.rotated(1)) }
		rotateCwButton.onClick { set(transform.rotated(-1)) }
		flipHButton.onClick { set(transform.copy(fliph = !transform.fliph)) }
		flipVButton.onClick { set(transform.copy(flipv = !transform.flipv)) }
		resetButton.onClick { set(GainTransform()) }

		onApply?.let { apply ->
			applyButton.onClick {
				val applied = transform
				applyButton.disabled = true
				AppScope.launch {
					try {
						apply(applied)
					} finally {
						applyButton.disabled = false
					}
				}
			}
		}

		onResize = { newSize ->
			Storage.gainCheckImageSize = newSize
			frameImage.src = newSize.frameAverageUrl()
			gainImage.src = newSize.gainReferenceUrl()
			profiles.loadSources(newSize)
			update()
		}

		profiles.loadSources(size)
		update()
	}

	/**
	 * Reads an image's aspect off the first load, for jobs whose sidecar doesn't carry dimensions.
	 *
	 * Measuring once is enough, since the previews keep the aspect at every size. It also has to be
	 * once: this reacts to a load by resizing the image, so measuring again on later loads would
	 * risk a render feeding itself.
	 */
	private fun measureAspect(image: Image, known: Double?, set: (Double) -> Unit) {
		if (known != null) {
			return
		}
		var measured = false
		image.onEvent {
			load = {
				if (!measured) {
					val elem = image.getHTMLElement() as? HTMLImageElement
					val w = elem?.naturalWidth ?: 0
					val h = elem?.naturalHeight ?: 0
					if (w > 0 && h > 0) {
						measured = true
						set(w.toDouble()/h.toDouble())
						update()
					}
				}
			}
		}
	}
}


/**
 * Accumulated intensity profiles along x and y, for the frame average and the transformed gain.
 *
 * Judging an orientation from the two pictures means spotting whether the same arrangement of
 * bright and dark regions sits in the same place in both, which is hard to do by eye on previews
 * that are faint and noisy and whose overall brightness differs. Adding each image up down its
 * columns and across its rows collapses that arrangement into one curve per direction, where the
 * detector's fixed pattern shows as features far larger than the noise. A flip that should not be
 * there leaves the two curves mirrored, and a missing quarter turn leaves the feature that should
 * line up in x showing in y instead.
 *
 * The gain is resampled onto the frame average's grid, exactly as the correction preview does it,
 * so that a pair of curves can be read against a common axis whatever the two images' own sizes.
 */
private class GainProfilePlots(
	private val imageBaseUrl: String,
	private val imageQuery: String
) : Div(classes = setOf("gain-profiles")) {

	var transform: GainTransform = GainTransform()
		set(value) {
			field = value
			redraw()
		}

	private val xCanvas = document.createElement("canvas") as HTMLCanvasElement
	private val yCanvas = document.createElement("canvas") as HTMLCanvasElement

	/**
	 * The last curves measured, so they can be redrawn without reading the images again.
	 *
	 * How wide the plots are drawn is decided by the space they end up occupying, which changes
	 * when the panel is resized and is only known at all once they have been laid out. The curves
	 * themselves don't depend on any of that, so they are kept and redrawn rather than remeasured.
	 */
	private var frameProfiles: Profiles? = null
	private var gainProfiles: Profiles? = null

	private val plotResizeObserver = ResizeObserver { replot() }

	/**
	 * Where the images are rendered to be read back, rather than to be seen.
	 *
	 * Never enters the document. Reading pixels needs them on a canvas, and the gain needs its
	 * orientation applied while it gets there, which is the same composition the correction
	 * preview performs.
	 */
	private val scratch = document.createElement("canvas") as HTMLCanvasElement

	// Raw image elements rather than KVision ones, since the pixels have to be read back out.
	// They never enter the document; the browser loads them all the same, from the same URLs the
	// images above already fetched, so this costs a cache hit rather than a transfer.
	private val frameSource = document.createElement("img") as HTMLImageElement
	private val gainSource = document.createElement("img") as HTMLImageElement

	private fun plotHost(canvas: HTMLCanvasElement, label: String, hint: String): Div {
		val host = Div(classes = setOf("gain-profile-plot"))
		host.add(Div(label, classes = setOf("gain-profile-label")).apply { title = hint })
		// see the note on GainCorrectionPanel.canvasHost: snabbdom has to be kept away from a
		// canvas, or it duplicates the siblings of whatever holds it on every patch
		host.add(unshadow(canvas, setOf("gain-profile-canvas-host")))
		return host
	}

	private fun legendSwatch(name: String, cssClass: String): Div =
		Div(classes = setOf("gain-profile-legend-item")).apply {
			add(Div(classes = setOf("gain-profile-swatch", cssClass)))
			add(Span(name, classes = setOf("gain-profile-legend-name")))
		}

	init {
		add(Div(classes = setOf("gain-profile-legend")).apply {
			add(this@GainProfilePlots.legendSwatch("Frame average", "swatch-frame"))
			add(this@GainProfilePlots.legendSwatch("Gain reference", "swatch-gain"))
		})
		add(plotHost(
			xCanvas,
			"Along x",
			"Each column of the image added up, left to right"
		))
		add(plotHost(
			yCanvas,
			"Along y",
			"Each row of the image added up, top to bottom"
		))

		// Whichever preview arrives second is the one that completes the pair, and a resize
		// replaces both, so redrawing on either load covers every case.
		frameSource.onload = { redraw() }
		gainSource.onload = { redraw() }

		// A preview the block no longer has answers with an error instead of a load, and a canvas
		// holds whatever was last drawn on it, so without this the curves from a run whose files
		// have been deleted stay on screen until something else happens to repaint them.
		frameSource.addEventListener("error", { clearPlots() })
		gainSource.addEventListener("error", { clearPlots() })

		// The plots are drawn at the resolution of the space they occupy, so they have to be
		// redrawn whenever that space changes. This also covers the first draw for a panel that
		// starts out on a hidden tab, where the curves can be ready before there is anywhere to
		// put them.
		plotResizeObserver.observe(xCanvas)
		plotResizeObserver.observe(yCanvas)
	}

	/** Wipes both plots, for when there are no previews to describe. */
	private fun clearPlots() {
		frameProfiles = null
		gainProfiles = null
		for (canvas in arrayOf(xCanvas, yCanvas)) {
			val ctx = canvas.getContext("2d") as? CanvasRenderingContext2D
				?: continue
			ctx.resetTransform()
			ctx.clearRect(0.0, 0.0, canvas.width.toDouble(), canvas.height.toDouble())
		}
	}

	/** Points the plots at a size of preview, and redraws once the pixels arrive. */
	fun loadSources(size: ImageSize) {
		frameSource.src = "$imageBaseUrl/frameAverageImage/${size.id}$imageQuery"
		gainSource.src = "$imageBaseUrl/gainReferenceImage/${size.id}$imageQuery"
		// Every run writes its previews to the same URLs, and the sweep that revalidates the
		// page's images only reaches ones in the document, which these never are. Without this a
		// second run's curves would be the first run's, served from the browser's own cache.
		frameSource.revalidate()
		gainSource.revalidate()
	}

	private fun ready(image: HTMLImageElement): Boolean =
		image.complete && image.naturalWidth > 0 && image.naturalHeight > 0

	fun redraw() {

		if (!ready(frameSource) || !ready(gainSource)) {
			return
		}

		// Reading at the preview's own resolution keeps every pixel pyp wrote, and the cap keeps
		// the work bounded for the largest of them. Detail below this is noise either way, since
		// the profiles add up thousands of pixels per point.
		val w = frameSource.naturalWidth.coerceAtMost(MAX_SAMPLES)
		val h = (w.toDouble()*frameSource.naturalHeight/frameSource.naturalWidth)
			.roundToInt()
			.coerceIn(1, MAX_SAMPLES)
		scratch.width = w
		scratch.height = h

		val ctx = scratch.getContext("2d") as? CanvasRenderingContext2D
			?: return
		val wd = w.toDouble()
		val hd = h.toDouble()

		ctx.resetTransform()
		ctx.clearRect(0.0, 0.0, wd, hd)
		ctx.drawImage(frameSource, 0.0, 0.0, wd, hd)
		val frame = profiles(ctx.getImageData(0.0, 0.0, wd, hd).data, w, h)

		// The same composition the correction preview uses, so the curves describe the orientation
		// the images are showing. Canvas applies the last transform set first, matching the CSS
		// property order, and both turn positive angles clockwise, so pyp's counter-clockwise
		// quarter turns are negative here.
		ctx.resetTransform()
		ctx.clearRect(0.0, 0.0, wd, hd)
		ctx.translate(wd/2.0, hd/2.0)
		ctx.rotate(-transform.rotation*PI/2.0)
		ctx.scale(
			if (transform.fliph) -1.0 else 1.0,
			if (transform.flipv) -1.0 else 1.0
		)
		val drawWidth = if (transform.swapsAspect) hd else wd
		val drawHeight = if (transform.swapsAspect) wd else hd
		ctx.drawImage(gainSource, -drawWidth/2.0, -drawHeight/2.0, drawWidth, drawHeight)
		ctx.resetTransform()
		val gain = profiles(ctx.getImageData(0.0, 0.0, wd, hd).data, w, h)

		frameProfiles = frame
		gainProfiles = gain
		replot()
	}

	/** Draws the curves last measured, at whatever size the plots currently are. */
	private fun replot() {

		val frame = frameProfiles
			?: return
		val gain = gainProfiles
			?: return

		drawPlot(xCanvas, frame.x, gain.x)
		drawPlot(yCanvas, frame.y, gain.y)
	}

	/**
	 * Sums down the columns and across the rows, as averages over the pixels that carry data.
	 *
	 * A gain reference whose shape doesn't match the frame average leaves part of the canvas
	 * uncovered, and counting those transparent pixels as zero would bend the curve towards the
	 * edges by an amount that says nothing about either image. Averaging over what is actually
	 * covered keeps the curve comparable along its whole length.
	 */
	private fun profiles(pixels: Uint8ClampedArray, w: Int, h: Int): Profiles {

		val xTotals = DoubleArray(w)
		val xCounts = IntArray(w)
		val yTotals = DoubleArray(h)
		val yCounts = IntArray(h)

		for (row in 0 until h) {
			var i = row*w*4
			for (col in 0 until w) {
				// both previews are grey, so one channel carries the whole value
				if ((pixels[i + 3].toInt() and 0xff) > 0) {
					val value = (pixels[i].toInt() and 0xff).toDouble()
					xTotals[col] += value
					xCounts[col] += 1
					yTotals[row] += value
					yCounts[row] += 1
				}
				i += 4
			}
		}

		return Profiles(
			x = DoubleArray(w) { if (xCounts[it] > 0) xTotals[it]/xCounts[it] else Double.NaN },
			y = DoubleArray(h) { if (yCounts[it] > 0) yTotals[it]/yCounts[it] else Double.NaN }
		)
	}

	private class Profiles(val x: DoubleArray, val y: DoubleArray)

	/**
	 * Draws both curves over one axis, each spread over the full height of the plot.
	 *
	 * The two images carry unrelated levels - one is a picture, the other a set of multipliers -
	 * so a shared vertical scale would flatten one of them into a line. Giving each curve its own
	 * scale keeps this a comparison of where the features are, which is what settles orientation.
	 *
	 * These are lines rather than pictures, so how sharp they look is set by the resolution of the
	 * canvas and not by how many samples a curve has. The pixel buffer is therefore sized to the
	 * space the canvas occupies, in the display's own pixels, and the drawing is scaled to match so
	 * that widths and insets stay the sizes they read as. Sizing the buffer to the sample count
	 * instead left the browser stretching a few hundred pixels across the whole panel and over the
	 * pixel ratio on top of that, which is what made the curves fuzzy.
	 */
	private fun drawPlot(canvas: HTMLCanvasElement, frame: DoubleArray, gain: DoubleArray) {

		// Both are nothing until the plot has been laid out, which is the case while it sits on a
		// tab that hasn't been shown. The resize observer draws it when it gets a size.
		val w = canvas.clientWidth
			.takeIf { it > 0 }
			?.toDouble()
			?: return
		val h = canvas.clientHeight
			.takeIf { it > 0 }
			?.toDouble()
			?: return

		val pixelRatio = window.devicePixelRatio
			.takeIf { it > 0.0 }
			?: 1.0

		canvas.width = (w*pixelRatio).roundToInt()
		canvas.height = (h*pixelRatio).roundToInt()

		val ctx = canvas.getContext("2d") as? CanvasRenderingContext2D
			?: return

		// resizing the buffer already clears it, and drops any transform with it
		ctx.scale(pixelRatio, pixelRatio)

		// a line at mid height, to read the curves against, on a half-pixel so it stays a hairline
		ctx.strokeStyle = GRID_COLOR
		ctx.lineWidth = 1.0
		ctx.beginPath()
		ctx.moveTo(0.0, floor(h/2.0) + 0.5)
		ctx.lineTo(w, floor(h/2.0) + 0.5)
		ctx.stroke()

		// the gain goes down first, so the frame average stays legible where they cross
		strokeCurve(ctx, gain, w, h, GAIN_COLOR)
		strokeCurve(ctx, frame, w, h, FRAME_COLOR)
	}

	private fun strokeCurve(
		ctx: CanvasRenderingContext2D,
		values: DoubleArray,
		w: Double,
		h: Double,
		color: String
	) {

		var low = Double.MAX_VALUE
		var high = -Double.MAX_VALUE
		for (value in values) {
			if (!value.isNaN()) {
				low = minOf(low, value)
				high = maxOf(high, value)
			}
		}
		if (high <= low) {
			return
		}

		// inset so the extremes are drawn as lines rather than clipped against the edges
		val top = INSET
		val span = h - 2*INSET
		val step = if (values.size > 1) w/(values.size - 1) else w

		ctx.strokeStyle = color
		ctx.lineWidth = 1.5
		ctx.beginPath()
		var started = false
		for ((index, value) in values.withIndex()) {
			if (value.isNaN()) {
				started = false
				continue
			}
			val x = index*step
			val y = top + span*(1.0 - (value - low)/(high - low))
			if (started) {
				ctx.lineTo(x, y)
			} else {
				ctx.moveTo(x, y)
				started = true
			}
		}
		ctx.stroke()
	}

	companion object {
		/** Cap on the samples read per direction, so the largest previews stay cheap to profile. */
		private const val MAX_SAMPLES = 1024
		/** Room left above and below the curves, in the pixels the plot is laid out in. */
		private const val INSET = 3.0
		private const val FRAME_COLOR = "#2563eb"
		private const val GAIN_COLOR = "#ea7317"
		private const val GRID_COLOR = "#dfe3ea"
	}
}


/**
 * The correction the chosen orientation would produce, paired with the one the last run wrote.
 *
 * pyp corrects a frame by multiplying it with the gain reference, so doing the same to the two
 * previews shows whether an orientation actually cancels the detector's fixed pattern instead of
 * stamping a rotated copy of it onto the data. That prediction is computed here as the orientation
 * controls move, while the other image is whatever the last run produced, so superimposing the two
 * also shows whether running again would change anything. The prediction is a preview rather than a
 * measurement: the previews are 8-bit and binned, and the gain values are reconstructed from the
 * range the preview was stretched over, so fine structure is approximate even though the geometry
 * is exact.
 */
private class GainCorrectionPanel(
	private val imageBaseUrl: String,
	private val imageQuery: String,
	private val gainCheck: GainCheckData?,
	initialTransform: GainTransform
) : SizedPanel(
	"Gain Correction",
	Storage.gainCheckCorrectionSize,
	defaultToLarge = false
) {

	var transform: GainTransform = initialTransform
		set(value) {
			field = value
			update()
		}

	private var layout = storedCorrectionLayout()
	private var layer = Storage.gainCheckCorrectionLayer ?: GainCheckLayer.Blend

	/** Whether small gain deviations are stretched so the pattern can be seen at all. */
	private var exaggerate = false

	/** Set when a preview can't be fetched, so the panel says so rather than staying empty. */
	private var loadFailure: String? = null

	private fun ImageSize.gainCorrectedUrl() =
		"$imageBaseUrl/gainCorrectedImage/$id$imageQuery"

	private val canvasElem = document.createElement("canvas") as HTMLCanvasElement

	// Snabbdom reconciles the children of every element it renders, and a raw canvas it knows
	// nothing about throws that off, duplicating siblings on each patch until the page collapses.
	// An unshadowed node is one snabbdom leaves alone, which is what lets a canvas live here.
	private val canvasHost = unshadow(canvasElem, setOf("gain-check-canvas-host"))

	private val correctedImage = Image("", classes = setOf("gain-check-image", dynamicImageClassName))
	private val predictedBox = Div(classes = setOf("gain-check-box"))
	private val correctedBox = Div(classes = setOf("gain-check-box"))
	private val predictedItem = Div(classes = setOf("gain-check-item"))
	private val correctedItem = Div(classes = setOf("gain-check-item", "item-top"))

	/** Holds both images; classes on this element decide which layout and layer are showing. */
	private val overlayElem = Div(classes = setOf("gain-check-overlay"))

	private val messageElem = Div(classes = setOf("gain-check-message"))
		.apply { visible = false }

	private val exaggerateButton = Button("Exaggerate", classes = setOf("btn-primary-chip", "gain-check-chip"))
		.apply { title = "Stretch the gain's variation about its own average so the pattern shows" }

	private val controls = GainOverlayControls(
		GainLayerNames(
			baseLabel = "Predicted",
			base = "predicted correction",
			topLabel = "Corrected",
			top = "corrected image from the last run"
		),
		onLayout = { option ->
			layout = option
			Storage.gainCheckCorrectionLayout = option
			update()
		},
		onLayer = { option ->
			layer = option
			Storage.gainCheckCorrectionLayer = option
			update()
		}
	)

	// Raw image elements rather than KVision ones, since the pixels have to be read back out.
	// They never enter the document; the browser loads them all the same.
	private val frameSource = document.createElement("img") as HTMLImageElement
	private val gainSource = document.createElement("img") as HTMLImageElement

	/** See the note on GainComparePanel.panelWidthPx: this runs before any field here exists. */
	override fun panelWidthPx(): Int =
		when (storedCorrectionLayout()) {
			GainCheckLayout.SideBySide -> 2*size.approxWidth
			GainCheckLayout.Overlay -> size.approxWidth
		}

	/**
	 * Resolution to render the canvas at. CSS scales it to whatever width the box turns out to be,
	 * so this only decides how much detail there is to scale, not how much room it takes.
	 */
	private fun canvasWidthPx(): Int =
		size.approxWidth - 2*CONTENT_PADDING

	private fun update() {

		// SizedPanel only refreshes the width on resize, but the layout changes it too
		width = panelWidthPx().px

		overlayElem.applyOverlayClasses(layout, layer)
		controls.update(layout, layer)

		// A gain reference that doesn't cover the data can't be applied at all, and multiplying
		// the previews anyway would invent a picture of a correction that can't happen.
		val problem = loadFailure
			?: gainCheck?.geometryProblem(transform.rotation)
		messageElem.content = problem ?: ""
		messageElem.visible = problem != null

		// The canvas is hidden through the DOM rather than through KVision, so that showing or
		// hiding it never asks KVision to re-render the node that holds it. Its host goes with it,
		// or it would keep reserving the whole width of the box and squeeze out the message.
		val canvasDisplay = if (problem == null) "" else "none"
		canvasElem.style.display = canvasDisplay
		(canvasElem.parentElement as? HTMLElement)?.style?.display = canvasDisplay

		exaggerateButton.toggleActive(exaggerate)

		applyAspects()

		if (problem == null) {
			redraw()
		}
	}

	/**
	 * Both images take their shape from the movie they are both derived from, so one aspect ratio
	 * sizes them both. See the note on GainComparePanel.applyAspects for why this is a shape rather
	 * than a height.
	 */
	private fun applyAspects() {
		val aspect = frameAspect()
		predictedBox.setAspect(aspect)
		correctedBox.setAspect(aspect)
	}

	private fun frameAspect(): Double? =
		if (frameSource.complete && frameSource.naturalWidth > 0 && frameSource.naturalHeight > 0) {
			frameSource.naturalWidth.toDouble()/frameSource.naturalHeight.toDouble()
		} else {
			gainCheck?.movieAspect()
		}

	private fun reportLoadFailure(what: String) {
		loadFailure = "The $what preview didn't load, so the correction can't be predicted here."
		update()
	}

	private fun redraw() {

		if (!frameSource.complete || frameSource.naturalWidth <= 0) {
			return
		}
		if (!gainSource.complete || gainSource.naturalWidth <= 0) {
			return
		}

		val width = canvasWidthPx()
		val height = (width.toDouble()*frameSource.naturalHeight/frameSource.naturalWidth)
			.roundToInt()
			.coerceAtLeast(1)
		canvasElem.width = width
		canvasElem.height = height

		val ctx = canvasElem.getContext("2d") as? CanvasRenderingContext2D
			?: return
		val w = width.toDouble()
		val h = height.toDouble()

		// the frame average fills the canvas, and is the geometry everything else matches
		ctx.resetTransform()
		ctx.clearRect(0.0, 0.0, w, h)
		ctx.drawImage(frameSource, 0.0, 0.0, w, h)
		val frameData = ctx.getImageData(0.0, 0.0, w, h)

		// The gain reference goes through the same composition as the CSS preview, and is scaled
		// to the frame average's box so the two correspond pixel for pixel. Canvas applies the
		// last transform set first, matching the CSS property order, and both turn positive
		// angles clockwise, so pyp's counter-clockwise quarter turns are negative here.
		ctx.resetTransform()
		ctx.clearRect(0.0, 0.0, w, h)
		ctx.translate(w/2.0, h/2.0)
		ctx.rotate(-transform.rotation*PI/2.0)
		ctx.scale(
			if (transform.fliph) -1.0 else 1.0,
			if (transform.flipv) -1.0 else 1.0
		)
		val drawWidth = if (transform.swapsAspect) h else w
		val drawHeight = if (transform.swapsAspect) w else h
		ctx.drawImage(gainSource, -drawWidth/2.0, -drawHeight/2.0, drawWidth, drawHeight)
		ctx.resetTransform()
		val gainData = ctx.getImageData(0.0, 0.0, w, h)

		val frame = frameData.data
		val gain = gainData.data
		val multipliers = gainMultipliers(gain)
		val stretch = greyStretch(frame, gain, multipliers)

		// Kotlin types the accessors for this array as signed bytes, but the array itself is
		// clamped, so a level above 127 arrives as a negative number and clamps to black rather
		// than wrapping. Writing through the JS index keeps the levels as the numbers they are.
		val out = frame.asDynamic()

		var i = 0
		while (i < frame.length) {
			// both previews are grey, so one channel carries the whole value
			val product = (frame[i].toInt() and 0xff)*multipliers[gain[i].toInt() and 0xff]
			val level = stretch.level(product)
			out[i] = level
			out[i + 1] = level
			out[i + 2] = level
			out[i + 3] = 255
			i += 4
		}

		ctx.putImageData(frameData, 0.0, 0.0)
	}

	/**
	 * Works out how to spread the multiplied values back over the full range of greys.
	 *
	 * pyp stretches the corrected image it writes, so without the same treatment the prediction
	 * would sit wherever the arithmetic happened to leave it. A gain reference averages below one,
	 * which is enough on its own to leave the prediction darker than the image it is meant to be
	 * compared against, and exaggerating makes it darker still.
	 */
	private fun greyStretch(
		frame: Uint8ClampedArray,
		gain: Uint8ClampedArray,
		multipliers: DoubleArray
	): GreyStretch {

		// A product can only fall between the extremes of the two inputs, and one of those inputs
		// is a grey level, so the range can be had from the multipliers alone rather than from a
		// pass over the image. Zero is always reachable, and bounds the side the multipliers don't.
		var lowest = 0.0
		var highest = 0.0
		for (multiplier in multipliers) {
			lowest = minOf(lowest, 255.0*multiplier)
			highest = maxOf(highest, 255.0*multiplier)
		}
		if (highest <= lowest) {
			return GreyStretch(0.0, 1.0)
		}

		val counts = IntArray(HISTOGRAM_BINS)
		val binsPerUnit = (HISTOGRAM_BINS - 1)/(highest - lowest)
		var total = 0
		var i = 0
		while (i < frame.length) {
			val product = (frame[i].toInt() and 0xff)*multipliers[gain[i].toInt() and 0xff]
			val bin = ((product - lowest)*binsPerUnit)
				.roundToInt()
				.coerceIn(0, HISTOGRAM_BINS - 1)
			counts[bin] += 1
			total += 1
			i += 4
		}

		fun valueAt(fraction: Double): Double {
			val target = (total*fraction).roundToInt()
			var seen = 0
			for (bin in counts.indices) {
				seen += counts[bin]
				if (seen >= target) {
					return lowest + bin/binsPerUnit
				}
			}
			return highest
		}

		// the same proportions imagemagick clips off each end for the image pyp writes
		val low = valueAt(LOW_CLIP)
		val high = valueAt(1.0 - HIGH_CLIP)
		if (high <= low) {
			return GreyStretch(lowest, 255.0/(highest - lowest))
		}

		return GreyStretch(low, 255.0/(high - low))
	}

	/** A linear map from a multiplied value onto one of the 256 greys. */
	private class GreyStretch(private val low: Double, private val scale: Double) {

		fun level(value: Double): Int =
			((value - low)*scale)
				.roundToInt()
				.coerceIn(0, 255)
	}

	/**
	 * The multiplier each of the 256 grey levels in the gain preview stands for.
	 *
	 * The stretch range pyp recorded gives the true multipliers. Without it the levels carry only
	 * relative information, so they are centred on their own average and given the spread of a
	 * typical gain reference: the pattern is then right even though its strength is nominal.
	 */
	private fun gainMultipliers(gain: Uint8ClampedArray): DoubleArray {

		val levels = levelStats(gain)
		var scale = trueScale() ?: nominalScale(levels)

		if (exaggerate) {
			// Deviations are stretched about the gain's own average rather than about 1, and by
			// however much it takes to reach a visible spread. A fixed factor can't do this job:
			// gain references run from a fraction of a percent to tens of percent, so a factor big
			// enough to reveal the first drives most of the second straight past black.
			val spread = scale.slope*levels.deviation
			if (spread > 0.0) {
				val factor = (EXAGGERATED_SPREAD/spread).coerceIn(1.0, MAX_EXAGGERATION)
				scale = scale.stretchedAbout(scale.multiplier(levels.mean), factor)
			}
		}

		// only 256 levels exist, so the multipliers are worked out once instead of per pixel
		return DoubleArray(256) { scale.multiplier(it.toDouble()) }
	}

	/** The multipliers pyp recorded for this preview, if it recorded any. */
	private fun trueScale(): GainScale? {

		val low = gainCheck?.gainDisplayLow
			?: return null
		val high = gainCheck.gainDisplayHigh
			?: return null
		if (high <= low) {
			return null
		}

		return GainScale(offset = low, slope = (high - low)/255.0)
	}

	/** Multipliers centred on 1 with a typical gain reference's spread, when the real one is lost. */
	private fun nominalScale(levels: LevelStats): GainScale {

		if (levels.deviation <= 0.0) {
			return GainScale(offset = 1.0, slope = 0.0)
		}

		val slope = NOMINAL_SPREAD/levels.deviation
		return GainScale(offset = 1.0 - slope*levels.mean, slope = slope)
	}

	private fun levelStats(gain: Uint8ClampedArray): LevelStats {

		var total = 0.0
		var count = 0
		var i = 0
		while (i < gain.length) {
			total += gain[i].toInt() and 0xff
			count += 1
			i += 4
		}
		if (count <= 0) {
			return LevelStats(0.0, 0.0)
		}

		val mean = total/count
		var squares = 0.0
		i = 0
		while (i < gain.length) {
			val deviation = (gain[i].toInt() and 0xff) - mean
			squares += deviation*deviation
			i += 4
		}

		return LevelStats(mean, sqrt(squares/count))
	}

	/** Where the gain preview's grey levels sit, in levels rather than multipliers. */
	private class LevelStats(val mean: Double, val deviation: Double)

	/** The straight-line map from a grey level in the gain preview to a multiplier. */
	private class GainScale(private val offset: Double, val slope: Double) {

		fun multiplier(level: Double): Double =
			offset + slope*level

		/** The same map with everything's distance from [about] multiplied by [factor]. */
		fun stretchedAbout(about: Double, factor: Double): GainScale =
			GainScale(
				offset = about*(1.0 - factor) + offset*factor,
				slope = slope*factor
			)
	}

	private fun loadSources() {
		loadFailure = null
		frameSource.src = "$imageBaseUrl/frameAverageImage/${size.id}$imageQuery"
		gainSource.src = "$imageBaseUrl/gainReferenceImage/${size.id}$imageQuery"
		// These never enter the document, so the revalidation sweep the block view runs over its
		// dynamic images can't reach them, and the prediction would go on being drawn from previews
		// the block no longer has. Revalidating re-fires the load, which redraws the canvas.
		frameSource.revalidate()
		gainSource.revalidate()
	}

	init {

		correctedImage.src = size.gainCorrectedUrl()
		correctedImage.ifNonExistentUsePlaceholder(size)

		div(classes = setOf("gain-check-controls")) {
			add(this@GainCorrectionPanel.controls.layoutGroup)
			add(this@GainCorrectionPanel.exaggerateButton)
		}

		add(controls.layerElem)

		// the message stands in for the prediction it explains the absence of, rather than sitting
		// above the panel pushing both images down
		predictedBox.add(canvasHost)
		predictedBox.add(messageElem)
		predictedItem.add(Div("Predicted correction", classes = setOf("gain-check-label")))
		predictedItem.add(predictedBox)
		correctedBox.add(correctedImage)
		correctedItem.add(Div("Gain corrected (last run)", classes = setOf("gain-check-label")))
		correctedItem.add(correctedBox)
		overlayElem.add(predictedItem)
		overlayElem.add(correctedItem)
		add(overlayElem)

		exaggerateButton.onClick {
			exaggerate = !exaggerate
			update()
		}

		frameSource.onload = { update() }
		gainSource.onload = { update() }
		frameSource.addEventListener("error", { reportLoadFailure("frame average") })
		gainSource.addEventListener("error", { reportLoadFailure("gain reference") })

		onResize = { newSize ->
			Storage.gainCheckCorrectionSize = newSize
			correctedImage.src = newSize.gainCorrectedUrl()
			loadSources()
			update()
		}

		loadSources()
		update()
	}

	companion object {
		private const val CONTENT_PADDING = 16
		/** The spread a gain reference usually has, for previews that can't say what theirs is. */
		private const val NOMINAL_SPREAD = 0.02
		/** What the exaggerated view aims for: plain to see without driving much of it to black. */
		private const val EXAGGERATED_SPREAD = 0.12
		/** A ceiling on the stretch, so a nearly uniform gain reference doesn't become noise. */
		private const val MAX_EXAGGERATION = 50.0
		/** Bins used to find the clipping points, finer than the 256 greys they end up choosing. */
		private const val HISTOGRAM_BINS = 1024
		/** What imagemagick clips off the dark end for the corrected image pyp writes. */
		private const val LOW_CLIP = 0.01
		/** And off the bright end. */
		private const val HIGH_CLIP = 0.02
	}
}


private fun storedCompareLayout(): GainCheckLayout =
	Storage.gainCheckLayout ?: GainCheckLayout.SideBySide

private fun storedCorrectionLayout(): GainCheckLayout =
	Storage.gainCheckCorrectionLayout ?: GainCheckLayout.SideBySide


/**
 * Reserves space for an image by shape, so the height follows whatever width the browser gives it.
 *
 * A null aspect clears the reservation, for previews whose shape isn't known yet.
 */
private fun Div.setAspect(aspect: Double?) {
	setStyle("aspect-ratio", aspect?.toString() ?: "")
}


/** Applies the layout and layer choices to the element holding a superimposed pair. */
private fun Div.applyOverlayClasses(layout: GainCheckLayout, layer: GainCheckLayer) {

	for (cssClass in GainCheckLayout.allCssClasses) {
		removeCssClass(cssClass)
	}
	addCssClass(layout.cssClass)

	for (cssClass in GainCheckLayer.allCssClasses) {
		removeCssClass(cssClass)
	}
	addCssClass(layer.cssClass)
}


private fun Button.toggleActive(active: Boolean) {
	if (active) {
		addCssClass("active")
	} else {
		removeCssClass("active")
	}
}


private fun GainCheckData.movieAspect(): Double? =
	movieDimensions.toAspect()

private fun GainCheckData.gainAspect(): Double? =
	gainDimensions.toAspect()

private fun List<Int>?.toAspect(): Double? =
	this?.takeIf { it.size == 2 && it[0] > 0 && it[1] > 0 }
		?.let { (w, h) -> w.toDouble()/h.toDouble() }


/** Names the file a preview came from, since pyp picks the previewed movie at random. */
private fun Div.addGainCheckCaption(name: String?, dimensions: String?) {
	val text = gainCheckCaptionText(name, dimensions)
		?: return
	add(Div(text, classes = setOf("gain-check-caption")))
}

private fun gainCheckCaptionText(name: String?, dimensions: String?): String? =
	listOfNotNull(name, dimensions)
		.takeIf { it.isNotEmpty() }
		?.joinToString(" \u00b7 ")
