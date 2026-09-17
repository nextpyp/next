package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.enabled
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.*
import io.kvision.html.Div
import io.kvision.html.Image
import io.kvision.utils.px
import io.kvision.core.onEvent
import io.kvision.core.onClick
import io.kvision.toast.Toast
import edu.duke.bartesaghi.micromon.components.LabeledToggle
import js.clickRelativeTo
import js.getHTMLElement
import org.w3c.dom.HTMLImageElement
import org.w3c.dom.events.MouseEvent
import kotlin.reflect.KMutableProperty0


/**
 * Shows an image in a resizable panel,
 * optionally with a checkbox to show the picked particles.
 */
open class ParticlesImage(
	title: String,
	sizeStorage: KMutableProperty0<ImageSize?>,
	val imageUrl: (ImageSize) -> String,
	val ownerType: OwnerType,
	val ownerId: String,
	val datumId: String,
	val imageDims: ImageDims,
	val particleControls: ParticleControls,
	val newParticleRadius: ValueA?,
	private val showParticlesCheckbox: Boolean = true,
	includeXLarge: Boolean = false,
	private val showMeasureTool: Boolean = true,
	private val showScaleBar: Boolean = true,
	/** When true, reserves the image container height via aspect-ratio before the image loads.
	 *  Set to false when the image has different dimensions than imageDims (e.g. analysis outputs). */
	private val reserveAspectRatio: Boolean = true,
	/** Optional dims used ONLY for the scale bar and measure tool (e.g. PYP `data.bin` applied).
	 *  Defaults to [imageDims]. Internal logic (particle positions, clicks, etc.) always uses [imageDims]. */
	measureDims: ImageDims? = null,
	private val aspectCacheKey: String? = PanelLayoutCache.MICROGRAPH,
) : SizedPanel(title, sizeStorage.get(), includeXLarge = includeXLarge) {

	private val scaleAndMeasureDims: ImageDims = measureDims ?: imageDims

	val scaleBar = ScaleBar(scaleAndMeasureDims)
	var measureTool: MeasureTool.ActivateButton? = null

	var onParticlesChange: (() -> Unit)? = null

	private val imageElem = Image("")
	private val imageFrame = Div(classes = setOf("sized-panel-image-frame"))
	private val imageContainerElem: Div
	private var loadingElem: Container? = null

	private var particles: MutableMap<Int,Particle2D>? = null
	private val markersByParticleId = HashMap<Int,ParticleMarker>()

	private val showParticlesCheck: LabeledToggle? =
		if (showParticlesCheckbox) {
			LabeledToggle(
				value = Storage.showParticles ?: true,
				label = "particles",
				classes = setOf("labeled-toggle", "particles-toggle"),
			)
		} else {
			null
		}

	// to avoid compiler warnings about open functions being called from constructors
	final override fun add(child: Component) = super.add(child)

	init {

		imageContainerElem = Div(classes = setOf("sized-panel-image-content")).apply {

			// position this container relatively, so the particle markers can be positioned absolutely
			position = Position.RELATIVE

			// Reserve space from known geometry (or the last decoded image in this session)
			// so the layout does not collapse while each webp decodes.
			if (this@ParticlesImage.reserveAspectRatio) {
				applyReservedAspect(PanelLayoutCache.resolve(this@ParticlesImage.aspectCacheKey, this@ParticlesImage.imageDims))
				this@ParticlesImage.loadingElem = loading("Loading image")
			}
			setStyle("width", "100%")

			add(this@ParticlesImage.imageElem)
			if (this@ParticlesImage.showScaleBar) {
				add(this@ParticlesImage.scaleBar)
			}
		}
		imageFrame.add(imageContainerElem)

		// add all the components to the panel
		add(imageFrame)
		showParticlesCheck?.let { check ->
			add(check)
			check.onEvent {
				change = {
					Storage.showParticles = check.value
					updateParticles()
				}
			}
		}
		imageContainerElem.onClick { event ->
			AppScope.launch {
				this@ParticlesImage.onImageClick(event)
			}
		}
		particleControls.onListChange = {
			AppScope.launch {

				loadParticlesAsync()
				updateParticlesCheckbox()
				updateParticles()

				// bubble events up to the view
				onParticlesChange?.invoke()
			}
		}

		// Fill the aspect-ratio box; absolute positioning avoids percentage-height collapse
		// when the container height comes only from aspect-ratio.
		if (reserveAspectRatio) {
			imageElem.setStyle("position", "absolute")
			imageElem.setStyle("top", "0")
			imageElem.setStyle("left", "0")
			imageElem.setStyle("width", "100%")
			imageElem.setStyle("height", "100%")
			imageElem.setStyle("object-fit", "contain")
			imageElem.setStyle("z-index", "1")
		} else {
			imageElem.setStyle("width", "100%")
		}
		imageElem.setStyle("display", "block")

		imageElem.onEvent {
			load = {
				loadingElem?.let { imageContainerElem.remove(it) }
				loadingElem = null
				if (reserveAspectRatio) {
					val key = aspectCacheKey
					val el = imageElem.getHTMLElement() as? HTMLImageElement
					val w = el?.naturalWidth ?: 0
					val h = el?.naturalHeight ?: 0
					if (key != null && w > 0 && h > 0) {
						imageContainerElem.applyReservedAspect(PanelLayoutCache.put(key, w, h))
					}
				}
				if (showScaleBar) {
					scaleBar.relayout()
				}
			}
			error = {
				loadingElem?.let { imageContainerElem.remove(it) }
				loadingElem = null
			}
		}

		// load the micrograph image
		imageElem.src = imageUrl(size)
		imageElem.ifNonExistentUsePlaceholder(size)

		// set the panel resize handler
		onResize = { newSize: ImageSize ->

			// save the new size
			sizeStorage.set(newSize)

			// update the image
			imageElem.src = imageUrl(newSize)
			if (showScaleBar) {
				scaleBar.relayout()
			}
		}

		if (showScaleBar) {
			scaleBar.relayout()
		}

		if (showMeasureTool) {
			installMeasureButton(imageContainerElem, scaleBar, scaleAndMeasureDims)
			this.measureTool = measureButton()
		}
	}

	fun loadParticles() {
		AppScope.launch {
			loadParticlesAsync()
			updateParticlesCheckbox()
			updateParticles()
		}
	}

	private suspend fun loadParticlesAsync() {

		val particlesList = particleControls.list
		if (particlesList == null) {
			particles = null
			return
		}

		particles = Services.particles.getParticles2D(ownerType, ownerId, particlesList.name, datumId)
			.toMap()
			.toMutableMap()
	}


	private fun Particle2D.makeMarker(particleId: Int) {

		val marker = ParticleMarker(
			onClick = {
				// do nothing, just prevent the usual click handler from happening
				// so we don't create particles on top of each other
			},
			onRightClick = {
				AppScope.launch {
					deleteParticle(particleId)
				}
			}
		)
		markersByParticleId[particleId] = marker

		imageContainerElem.add(marker)
		marker.place(
			x.toF().toNormalizedX(imageDims),
			y.toF().toNormalizedY(imageDims),
			r.toNormalizedX(imageDims),
			r.toNormalizedY(imageDims)
		)
	}

	private fun updateParticlesCheckbox() {

		val check = showParticlesCheck
			?: return

		// count the particles, if any
		val numParticles = particles?.size
		if (numParticles != null) {
			check.label = "Show ${numParticles.formatWithDigitGroupsSeparator()} particles"
			check.enabled = true
		} else {
			check.label = "No particles to show"
			check.enabled = false
		}
	}

	/**
	 * Shows the currently-selected particles, if any
	 */
	private fun updateParticles() {

		// clear any previous markers
		batch {
			markersByParticleId.values.forEach { imageContainerElem.remove(it) }
		}
		markersByParticleId.clear()

		// we're done already if we don't need to add any new markers
		if (showParticlesCheck?.value != true) {
			return
		}

		val particles = particles
			?: return

		// create the particle markers
		batch {
			for ((particleId, particle) in particles) {
				particle.makeMarker(particleId)
			}
		}

		keepScaleBarOnTop()
	}

	private fun keepScaleBarOnTop() {
		if (!showScaleBar) {
			return
		}
		// Re-append so the scale bar paints above particle markers (see .scale-bar z-index in CSS).
		imageContainerElem.add(scaleBar)
	}

	// remembered radius (in unbinned pixels) for newly-picked particles,
	// used when the picking block doesn't supply an explicit detection radius
	private var fallbackRadiusUnbinned: ValueUnbinnedF? = null

	/**
	 * Resolves the radius (in unbinned pixels) to use for a newly-picked particle.
	 * Prefers the picking block's configured detection radius, but falls back to the
	 * radius of existing particles (e.g. the auto-detected ones) so that manually-picked
	 * particles match the size of the markers already shown.
	 */
	private suspend fun resolveNewParticleRadius(): ValueUnbinnedF? {

		// use the explicit radius from the picking args, if any
		newParticleRadius?.let { return it.toUnbinned(imageDims) }

		fallbackRadiusUnbinned?.let { return it }

		// use the effective detection radius from the job's pyp parameters, if any
		// (this works even when there are no particles yet, and matches the size pyp uses for auto particles)
		try {
			Services.particles.getParticleRadiusA(ownerType, ownerId)
				.unwrap()
				?.let { ValueA(it).toUnbinned(imageDims) }
				?.let {
					fallbackRadiusUnbinned = it
					return it
				}
		} catch (t: Throwable) {
			// fall through to other sources
		}

		// borrow the radius from a particle already loaded for this image, if any
		particles?.values?.firstOrNull()?.r
			?.let {
				fallbackRadiusUnbinned = it
				return it
			}

		// otherwise borrow the radius pyp used for the auto-detected particles on this micrograph
		return try {
			Services.particles.getParticles2D(ownerType, ownerId, ParticlesList.AutoParticles, datumId)
				.toMap()
				.values
				.firstOrNull()
				?.r
				?.also { fallbackRadiusUnbinned = it }
		} catch (t: Throwable) {
			null
		}
	}

	private suspend fun onImageClick(event: MouseEvent) {

		val check = showParticlesCheck
			?: return

		if (!particleControls.canWrite) {
			return
		}
		if (particleControls.list?.source != ParticlesSource.User) {
			return
		}

		// ignore clicks in measure tool mode
		if (measureTool?.isActive == true) {
			return
		}

		val particles = particles
			?: return

		val radiusUnbinned = resolveNewParticleRadius()
			?: run {
				Toast.error(
					"This block has no particle radius configured and no existing particles to copy the size from, so the size of manually-picked particles is unknown.",
					"Can't pick particles"
				)
				return
			}
		val click = event.clickRelativeTo(imageContainerElem, true)
			?: return

		// we clicked in the particles area, turn on the particle markers
		check.value = true
		Storage.showParticles = true

		// convert mouse coords from screen space to unbinned pixels space
		val particle = Particle2D(
			x = click.x.normalizedToUnbinnedX(imageDims).toI(),
			y = click.y.flipNormalized().normalizedToUnbinnedY(imageDims).toI(),
			r = radiusUnbinned
		)

		// make a new particle and save the changes on the server
		val particleId = particleControls.addParticle2D(datumId, particle)
			?: return
		particles[particleId] = particle

		// make a new marker too
		particle.makeMarker(particleId)

		updateParticlesCheckbox()

		// bubble events up to the view
		onParticlesChange?.invoke()
	}

	private suspend fun deleteParticle(particleId: Int) {

		if (!particleControls.canWrite) {
			return
		}
		if (particleControls.list?.source != ParticlesSource.User) {
			return
		}

		val particles = particles
			?: return

		// try to remove the particle from the server
		particleControls.removeParticle(datumId, particleId)
			.takeIf { it }
			?: return

		// remove the particle locally
		particles.remove(particleId)

		// remove the marker
		markersByParticleId[particleId]
			?.let { imageContainerElem.remove(it) }

		updateParticlesCheckbox()

		// bubble events up to the view
		onParticlesChange?.invoke()
	}
}


class MicrographImage(
	val project: ProjectData,
	val job: JobData,
	val micrograph: MicrographMetadata,
	particleControls: MultiListParticleControls,
	newParticleRadius: ValueA?
) : ParticlesImage(
	"Micrograph",
	Storage::micrographSize,
	imageUrl = { size -> micrograph.imageUrl(job, size) },
	ownerType = OwnerType.Project,
	ownerId = job.jobId,
	datumId = micrograph.id,
	micrograph.imageDims,
	particleControls,
	newParticleRadius
)


class PureMicrographImage(
	val project: ProjectData,
	val job: JobData,
	val micrograph: MicrographMetadata,
) : ParticlesImage(
	"Micrograph",
	Storage::micrographSize,
	imageUrl = { size -> micrograph.imageUrl(job, size) },
	ownerType = OwnerType.Project,
	ownerId = job.jobId,
	datumId = micrograph.id,
	micrograph.imageDims,
	NoneParticleControls(),
	null,
	showParticlesCheckbox = false,
)


/** First half micrograph (`_half1.webp`), generated when `movie_generate_halves` is enabled. */
class MicrographImageHalf1(
	val project: ProjectData,
	val job: JobData,
	val micrograph: MicrographMetadata,
) : ParticlesImage(
	"Half 1 Micrograph",
	Storage::micrographSize,
	imageUrl = { size -> micrograph.imageUrlHalf1(job, size) },
	ownerType = OwnerType.Project,
	ownerId = job.jobId,
	datumId = micrograph.id,
	micrograph.imageDims,
	NoneParticleControls(),
	null,
	showParticlesCheckbox = false,
)


/** Second half micrograph (`_half2.webp`), generated when `movie_generate_halves` is enabled. */
class MicrographImageHalf2(
	val project: ProjectData,
	val job: JobData,
	val micrograph: MicrographMetadata,
) : ParticlesImage(
	"Half 2 Micrograph",
	Storage::micrographSize,
	imageUrl = { size -> micrograph.imageUrlHalf2(job, size) },
	ownerType = OwnerType.Project,
	ownerId = job.jobId,
	datumId = micrograph.id,
	micrograph.imageDims,
	NoneParticleControls(),
	null,
	showParticlesCheckbox = false,
)


/** Denoised micrograph (`_den.webp`) produced by a Denoising job. */
class DenoisedMicrographImage(
	val project: ProjectData,
	val job: JobData,
	val micrograph: MicrographMetadata,
) : ParticlesImage(
	"Denoised Micrograph",
	Storage::micrographSize,
	imageUrl = { size -> micrograph.denoisedUrl(job, size) },
	ownerType = OwnerType.Project,
	ownerId = job.jobId,
	datumId = micrograph.id,
	micrograph.imageDims,
	NoneParticleControls(),
	null,
	showParticlesCheckbox = false,
)


/** Segmented micrograph produced by a Segmentation job (the job's own segmented output). */
class SegmentedMicrographImage(
	val project: ProjectData,
	val job: JobData,
	val micrograph: MicrographMetadata,
) : ParticlesImage(
	"Segmented Micrograph",
	Storage::micrographSize,
	imageUrl = { size -> micrograph.segmentedImageUrl(job, size) },
	ownerType = OwnerType.Project,
	ownerId = job.jobId,
	datumId = micrograph.id,
	micrograph.imageDims,
	NoneParticleControls(),
	null,
	showParticlesCheckbox = false,
)


/** Original (pre-denoising) micrograph read from the upstream producer job's workspace. */
class OriginalMicrographImage(
	val upstreamJobId: String,
	val micrograph: MicrographMetadata,
) : ParticlesImage(
	"Original Micrograph",
	Storage::micrographSize,
	imageUrl = { size -> micrograph.imageUrl(upstreamJobId, size) },
	ownerType = OwnerType.Project,
	ownerId = upstreamJobId,
	datumId = micrograph.id,
	micrograph.imageDims,
	NoneParticleControls(),
	null,
	showParticlesCheckbox = false,
)


class MicrographAmyloidImage(
	val job: JobData,
	val micrograph: MicrographMetadata,
) : ParticlesImage(
	"Fiber analysis",
	Storage::preprocessingFiberAnalysisSize,
	imageUrl = { size -> micrograph.amyloidImageUrl(job, size) },
	ownerType = OwnerType.Project,
	ownerId = job.jobId,
	datumId = micrograph.id,
	micrograph.imageDims,
	NoneParticleControls(),
	null,
	showParticlesCheckbox = false,
	includeXLarge = true,
	showMeasureTool = false,
	showScaleBar = false,
	reserveAspectRatio = false,
)


class TiltSeriesDenoisedImage(
	val project: ProjectData,
	val job: JobData,
	val tiltSeries: TiltSeriesData,
) : ParticlesImage(
	"Tilt Series",
	Storage::tiltSeriesSize,
	imageUrl = { size -> tiltSeries.denoisedUrl(job, size) },
	ownerType = OwnerType.Project,
	ownerId = job.jobId,
	datumId = tiltSeries.id,
	imageDims = tiltSeries.imageDims,
	particleControls = NoneParticleControls(),
	newParticleRadius = null,
	measureDims = tiltSeries.imageDimsForMeasure(),
	aspectCacheKey = PanelLayoutCache.TILT_SERIES_THUMB
)

class TiltSeriesSegmentedImage(
	val project: ProjectData,
	val job: JobData,
	val tiltSeries: TiltSeriesData,
) : ParticlesImage(
	"Tilt Series",
	Storage::tiltSeriesSize,
	imageUrl = { size -> tiltSeries.segmentedUrl(job, size) },
	ownerType = OwnerType.Project,
	ownerId = job.jobId,
	datumId = tiltSeries.id,
	imageDims = tiltSeries.imageDims,
	particleControls = NoneParticleControls(),
	newParticleRadius = null,
	measureDims = tiltSeries.imageDimsForMeasure(),
	aspectCacheKey = PanelLayoutCache.TILT_SERIES_THUMB
)

// TiltSeriesImage: optional [denoisedThumbnailSourceJobId] reads denoised slice webp from that job's workspace (e.g. upstream Denoising eval).
class TiltSeriesImage(
	val project: ProjectData,
	val job: JobData,
	val tiltSeries: TiltSeriesData,
	val denoisedThumbnailSourceJobId: String? = null,
) : ParticlesImage(
	"Tilt Series",
	Storage::tiltSeriesSize,
	imageUrl = { size ->
		denoisedThumbnailSourceJobId?.let { jid -> tiltSeries.denoisedUrl(jid, size) }
			?: tiltSeries.imageUrl(job, size)
	},
	ownerType = OwnerType.Project,
	ownerId = job.jobId,
	datumId = tiltSeries.id,
	imageDims = tiltSeries.imageDims,
	particleControls = NoneParticleControls(),
	newParticleRadius = null,
	showParticlesCheckbox = false,
	measureDims = tiltSeries.imageDimsForMeasure(),
	aspectCacheKey = PanelLayoutCache.TILT_SERIES_THUMB
)


class SessionMicrographImage(
	val session: SessionData,
	val micrograph: MicrographMetadata,
) : ParticlesImage(
	"Micrograph",
	Storage::micrographSize,
	imageUrl = { size -> micrograph.imageUrl(session, size) },
	ownerType = OwnerType.Session,
	ownerId = session.sessionId,
	datumId = micrograph.id,
	micrograph.imageDims,
	ShowListParticleControls(ParticlesList.autoParticles2D(session.sessionId)),
	null
)


class SessionTiltSeriesImage(
	val session: SessionData,
	val tiltSeries: TiltSeriesData,
) : ParticlesImage(
	"Tilt Series",
	Storage::tiltSeriesSize,
	imageUrl = { size -> tiltSeries.imageUrl(session, size) },
	ownerType = OwnerType.Session,
	ownerId = session.sessionId,
	datumId = tiltSeries.id,
	imageDims = tiltSeries.imageDims,
	particleControls = NoneParticleControls(),
	newParticleRadius = null,
	showParticlesCheckbox = false,
	measureDims = tiltSeries.imageDimsForMeasure(),
	aspectCacheKey = PanelLayoutCache.TILT_SERIES_THUMB
)


class ParticleMarker(
	onClick: (() -> Unit)? = null,
	onRightClick: (() -> Unit)? = null,
	color: Color = Color.hex(0x00ff00)
) : Div(
	// Sadly, KVision doesn't seem to support the border-radius style,
	// so we'll have to use a CSS class to set it.
	// The downside is we have to use the same border-radius for all
	// the markers, regardless of the marker's actual size.
	// luckily, we can just set the radius to a huge number
	// and it will still look for any maker.
	classes = setOf("circular", "particle-marker")
) {

	init {
		display = Display.INLINEBLOCK
		position = Position.ABSOLUTE
		border = Border(
			// keep the outline readable even when the image is scaled up to fill the panel
			width = 3.px,
			style = BorderStyle.SOLID,
			color = color
		)

		// wire up events
		if (onClick != null) {
			onClick {
				it.stopPropagation()
				onClick()
			}
		}
		if (onRightClick != null) {
			onEvent {
				contextmenu = { event ->
					event.preventDefault()
					onRightClick()
				}
			}
		}
	}

	/**
	 * Places the marker on the given element at the specified position.
	 * x, y, radiusx, and radiusy are given in normalized coordinates, with the y axis pointing up.
	 * The marker will be placed such that the center lies on the given coordinates.
	 * Since the coordinates are normalized, the radius must be given in x and y components.
	 */
	fun place(x: Double, y: Double, radiusx: Double, radiusy: Double) {

		// place the marker at the upper left corner of the particle bounding box
		this.left = (x - radiusx).normalizedToPercent()
		this.top = (y.flipNormalized() - radiusy).normalizedToPercent()

		// set the size to be twice the radius
		this.width = (radiusx*2).normalizedToPercent()
		this.height = (radiusy*2).normalizedToPercent()
	}
}
