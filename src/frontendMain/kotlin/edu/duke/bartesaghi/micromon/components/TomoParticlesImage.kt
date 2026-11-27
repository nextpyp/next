package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.batch
import edu.duke.bartesaghi.micromon.components.forms.enabled
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.*
import edu.duke.bartesaghi.micromon.components.LabeledToggle
import io.kvision.html.Div
import js.clickRelativeTo
import org.w3c.dom.events.MouseEvent
import kotlin.reflect.KMutableProperty0


/**
 * Shows the Tilt Series Images and a checkbox to show/hide particles.
 * Provides functionality to add/delete markers.
 */
class TomoParticlesImage(
	val tiltSerieses: TiltSeriesesData,
	val tiltSeries: TiltSeriesData,
	val particleControls: ParticleControls?,
	val editable: Boolean,
	val spriteUrl: String,
	val ownerType: OwnerType,
	val ownerId: String,
	val panelName: String = "Tomogram Slices",
	val placeholderOnError: Boolean = false
) : Div(classes = setOf("tomo-sized-panel")) {

	companion object {

		fun forProject(
			project: ProjectData,
			job: JobData,
			tiltSerieses: TiltSeriesesData,
			tiltSeries: TiltSeriesData,
			particleControls: ParticleControls? = null,
			panelName: String = "Tomogram Slices",
			spriteUrl: String = "/kv/jobs/${job.jobId}/data/${tiltSeries.id}/reconstructionTiltSeriesMontage"
		) =
			TomoParticlesImage(
				tiltSerieses,
				tiltSeries,
				particleControls,
				editable = project.canWrite(),
				spriteUrl = spriteUrl,
				ownerType = OwnerType.Project,
				ownerId = job.jobId,
				panelName = panelName
			)

		fun forSession(
			session: SessionData,
			tiltSerieses: TiltSeriesesData,
			tiltSeries: TiltSeriesData,
			spriteUrl: String = "/kv/tomographySession/${session.sessionId}/${tiltSeries.id}/reconstructionTiltSeriesMontage${tiltSeries.sessionUrlVersion}",
			placeholderOnError: Boolean = false
		) =
			TomoParticlesImage(
				tiltSerieses,
				tiltSeries,
				if (tiltSerieses.particles is TiltSeriesesParticlesData.VirusMode) {
					ShowListParticleControls(ParticlesList.autoVirions(session.sessionId))
				} else {
					ShowListParticleControls(ParticlesList.autoParticles2D(session.sessionId))
				},
				editable = false,
				spriteUrl = spriteUrl,
				ownerType = OwnerType.Session,
				ownerId = session.sessionId,
				placeholderOnError = placeholderOnError
			)
	}

	var onParticlesChange: (() -> Unit)? = null

	private class ParticlesInfo(
		val list: ParticlesList,
		val color: Color,
		val checkbox: ParticlesToggle,
		val editable: Boolean,
		/** particles are in unbinned coordinates */
		val particles: MutableMap<Int,Particle3D>,
		val newParticleRadius: ValueA?
	) {
		val markersByParticleId = HashMap<Int,ParticleMarker>()
	}
	private val particlesInfos = ArrayList<ParticlesInfo>()
	private val particlesInfosToCleanup = ArrayList<ParticlesInfo>()

	private inner class ParticlesToggle(
		val namePlural: String,
		val storage: KMutableProperty0<Boolean?>,
	) : LabeledToggle(classes = setOf("labeled-toggle", "particles-toggle")) {

		init {
			value = storage.get() ?: true
			onEvent {
				change = {
					storage.set(value)
					this@TomoParticlesImage.updateParticles()
				}
			}
			update(null)
		}

		fun update(info: ParticlesInfo?) {
			if (info != null) {
				val typeName = when (info.list.source) {
					ParticlesSource.Pyp -> "auto"
					ParticlesSource.User -> "picked"
				}
				label = "Show ${info.particles.size.formatWithDigitGroupsSeparator()} $typeName $namePlural"
				enabled = true
			} else {
				label = "No $namePlural to show"
				enabled = false
			}
		}
	}

	private val showVirionsCheck = ParticlesToggle("virions", Storage::showVirions)
	private val showSpikesCheck = ParticlesToggle("spikes", Storage::showSpikes)
	private val showParticlesCheck = ParticlesToggle("particles", Storage::showParticles)

	private val scaleBar = ScaleBar(tiltSeries.imageDimsForMeasure())
	private var measureTool: MeasureTool.ActivateButton? = null

    /**
     * Public so other components can wire it into a [SliceIndexSync] (e.g., to keep
     * the slice slider in sync between tabs showing different views — original,
     * denoised, half-tomograms, segmented — of the same tomogram).
     */
    val playableSprite = PlayableSpritePanel(
        spriteUrl,
        panelName,
        Storage::spriteReconstructionTiltSeriesSize,
        onIndexChange = {
            updateParticles()
        },
        onImageSizeChange = {
			updateParticles()
			scaleBar.relayout()
		},
		placeholderOnError = placeholderOnError,
        reserveAspectDims = tiltSeries.imageDims,
        aspectCacheKey = PanelLayoutCache.TOMOGRAM_SLICES,
        // keep any ?query (eg, a session URL version) after the Mid suffix
        previewSrc = spriteUrl.substringBefore('?') + "Mid" + spriteUrl.substring(spriteUrl.substringBefore('?').length)
    ).apply {
        onPreviewReady = {
            // Show the bar on the mid-frame still; the movie load callback moves it onto the sprite.
            imageArea.add(this@TomoParticlesImage.scaleBar)
            this@TomoParticlesImage.scaleBar.relayout()
        }
    }

	fun addHeaderDownload(badge: FileDownloadBadge) {
		playableSprite.addHeaderDownload(badge)
	}

    init {

		// listen to events from the picking controls
		particleControls?.onListChange = {
			AppScope.launch {

				loadParticlesAsync()
				updateParticlesCheckboxes()
				updateParticles()

				// bubble events up to the view
				onParticlesChange?.invoke()
			}
		}

        add(playableSprite)

		playableSprite.installMeasureButton(
			playableSprite.imageArea,
			scaleBar,
			tiltSeries.imageDimsForMeasure(),
		)
		measureTool = playableSprite.measureButton()

		// add the checkboxes inside the sized panel frame, like single-particle blocks
		if (particleControls != null) {
			val particles = tiltSerieses.particles
			if (particles is TiltSeriesesParticlesData.VirusMode) {
				playableSprite.add(showVirionsCheck)
				if (particles.spikes != null) {
					playableSprite.add(showSpikesCheck)
				}
			} else {
				playableSprite.add(showParticlesCheck)
			}
		}

        // Keyboard focus lives on the inner card: this wrapper is `display: contents`.
        playableSprite.onEvent {
            keydown = e@{ event ->
                val controls = playableSprite.playable ?: return@e
                when (event.key) {
                    "ArrowLeft" -> controls.currentIndex -= 1
                    "ArrowRight" -> controls.currentIndex += 1
                    "ArrowUp" -> controls.currentIndex = controls.indexRange.last
                    "ArrowDown" -> controls.currentIndex = controls.indexRange.first
                    else -> return@e
                }

                // try to prevent the default browser behavior that scrolls the page up and down
                // TODO: this doesn't seem to be working?? the page still scrolls on up,down key presses
                event.stopPropagation()
                event.preventDefault()
            }
        }

        // give the div a tab index, so it can accept keyboard focus
        playableSprite.tabindex = 5 // chosen by fair die roll, guaranteed to be random
    }

    fun load() {

		// load the tomogram slices, start in the middle
		val numSlices = tiltSeries.imageDims.numSlices
		if (numSlices <= 0) {
			playableSprite.imageArea.removeAll()
			playableSprite.imageArea.errorMessage("Tomogram dimensions are unavailable")
			return
		}
		playableSprite.load(numSlices, numSlices/2 - 1) { sprite ->

			sprite.add(scaleBar)
			scaleBar.relayout()
			measureTool?.retarget(sprite, tiltSeries.imageDimsForMeasure())

			// attach the click handler to the sprite image
			sprite.onClick { event ->
				AppScope.launch {
					this@TomoParticlesImage.onSpriteClick(sprite, event)
				}
			}

			AppScope.launch {
				loadParticlesAsync()
				updateParticlesCheckboxes()
				updateParticles()
			}
		}
    }

	fun loadParticles() {
		AppScope.launch {
			loadParticlesAsync()
			updateParticlesCheckboxes()
			updateParticles()
		}
	}

	private suspend fun loadParticlesAsync() {

		// move the current infos to the cleanup area
		particlesInfosToCleanup.addAll(particlesInfos)
		particlesInfos.clear()

		suspend fun getParticles(name: String) =
			Services.particles.getParticles3D(ownerType, ownerId, name, tiltSeries.id)
				.toMap()
				.toMutableMap()

		suspend fun TiltSeriesesParticlesData.Data.addInfo(
			checkbox: ParticlesToggle,
			editable: Boolean,
			overrideList: ParticlesList? = null
		) {

			val list = overrideList ?: this.list
				?: return

			particlesInfos.add(ParticlesInfo(
				list = list,
				color = when (list.type) {
					ParticlesType.Virions3D -> Colors.blue
					else -> Colors.green
				},
				checkbox = checkbox,
				editable = editable,
				particles = getParticles(list.name),
				newParticleRadius = this.radius
			))
		}

		when (val particles = tiltSerieses.particles) {

			null -> {
				// the block itself has no main particles list,
				// but the user may have created a manual list,
				// so show that here
				TiltSeriesesParticlesData.Data(
					list = ParticlesList.manualParticles3D(ownerId),
					radius = tiltSerieses.finishedValues?.tomoSpkRadOrDefault
						?: run {
							console.warn("No particle radius defined in pyp arg values, using arbitrary value")
							ValueA(100.0)
						}
				).addInfo(
					checkbox = showParticlesCheck,
					editable = true,
					overrideList = particleControls?.list
				)
			}

			is TiltSeriesesParticlesData.VirusMode -> {

				// in virus mode, the picked particles are virions
				particles.virions.addInfo(
					checkbox = showVirionsCheck,
					editable = true,
					overrideList = particleControls?.list
				)

				// if there are any auto particles, show those too as spikes, but don't allow editing
				particles.spikes?.addInfo(
					checkbox = showSpikesCheck,
					editable = false
				)
			}

			// in regular mode, use the picked particles, if any
			is TiltSeriesesParticlesData.Data -> {
				particles.addInfo(
					checkbox = showParticlesCheck,
					editable = true,
					overrideList = particleControls?.list
				)
			}
		}
	}

	/**
	 * Slice the particle sphere at the z-coordinate of the tomogram slice to get the reduced radius,
	 * or null if the sphere doesn't intersect the slice.
	 */
	private fun Particle3D.sliceRadius(zSlice: ValueUnbinnedI): ValueUnbinnedF? {
		val dz = (z - zSlice).abs().toF()
		val square = r*r - dz*dz
		if (square < ValueUnbinnedF(0.0)) {
			return null
		}
		return square.sqrt()
	}

	private fun placeParticle(marker: ParticleMarker, particle: Particle3D, sliceRadius: ValueUnbinnedF) {
		val dims = tiltSeries.imageDims
		marker.place(
			particle.x.toF().toNormalizedX(dims),
			particle.y.toF().toNormalizedY(dims),
			sliceRadius.toNormalizedX(dims),
			sliceRadius.toNormalizedY(dims)
		)
	}

	/**
	 * Shows the marker for the particle at the given slice, reusing an existing marker if there is one.
	 * Returns true if a new marker widget was created.
	 */
	private fun ParticlesInfo.makeMarker(particleId: Int, particle: Particle3D, zSlice: ValueUnbinnedI): Boolean {

		val sliceRadius = particle.sliceRadius(zSlice)
			?: return false

		// reuse the existing marker, if any: just resize it for this slice
		// (only if it's still attached to the current sprite, which can be recreated on resize)
		markersByParticleId[particleId]?.let { existing ->
			if (existing.parent === playableSprite.sprite) {
				placeParticle(existing, particle, sliceRadius)
				return false
			}
			(existing.parent as? io.kvision.core.Container)?.remove(existing)
			markersByParticleId.remove(particleId)
		}

		val marker = ParticleMarker(
			onClick = {
				// do nothing, just prevent the usual click handler from happening
				// so we don't create particles on top of each other
			},
			onRightClick = {
				AppScope.launch {
					deleteParticle(particleId)
				}
			},
			color = color
		)
		markersByParticleId[particleId] = marker

		playableSprite.sprite?.add(marker)
		placeParticle(marker, particle, sliceRadius)
		return true
	}

	/**
	 * Syncs this info's markers with the given slice: hides markers for particles that left the slice,
	 * resizes the ones still in it, and creates markers for particles that entered it.
	 * Returns true if any new marker widgets were created.
	 */
	private fun ParticlesInfo.updateMarkersInRange(sprite: SpriteImage, zSlice: ValueUnbinnedI): Boolean {

		// remove markers whose particles no longer intersect this slice
		val iter = markersByParticleId.entries.iterator()
		while (iter.hasNext()) {
			val (particleId, marker) = iter.next()
			val particle = particles[particleId]
			if (particle == null || particle.sliceRadius(zSlice) == null) {
				sprite.remove(marker)
				iter.remove()
			}
		}

		// make or update markers for all coords within the z-range of the slice
		var created = false
		for ((particleId, particle) in particles) {
			if (makeMarker(particleId, particle, zSlice)) {
				created = true
			}
		}
		return created
	}

	private fun ParticlesInfo.removeAllMarkers(sprite: SpriteImage) {
		markersByParticleId.values.forEach { sprite.remove(it) }
		markersByParticleId.clear()
	}

	private fun updateParticlesCheckboxes() {

		if (tiltSerieses.particles is TiltSeriesesParticlesData.VirusMode) {

			val virionsInfo = particlesInfos
				.find { it.list.type == ParticlesType.Virions3D }
			val spikesInfo = particlesInfos
				.find { it.list.type == ParticlesType.Particles3D }

			showVirionsCheck.update(virionsInfo)
			showSpikesCheck.update(spikesInfo)
			showParticlesCheck.update(null)

		} else {

			val particlesInfo = particlesInfos
				.firstOrNull()

			showVirionsCheck.update(null)
			showSpikesCheck.update(null)
			showParticlesCheck.update(particlesInfo)
		}
	}

	private fun updateParticles() {

		val sprite = playableSprite.sprite
			?: return

		// get the z-coordinate of the current slice, in unbinned voxels
		val zSlice = sprite.index.sliceToUnbinnedZ(tiltSeries.imageDims)

		// Update markers incrementally in a single render pass: rebuilding every marker
		// on each slice change makes scrubbing through the tomogram jumpy.
		batch {

			for (info in particlesInfosToCleanup) {
				info.removeAllMarkers(sprite)
			}
			particlesInfosToCleanup.clear()

			var created = false
			for (info in particlesInfos) {
				if (info.checkbox.value) {
					if (info.updateMarkersInRange(sprite, zSlice)) {
						created = true
					}
				} else {
					info.removeAllMarkers(sprite)
				}
			}

			// Keep the scale bar above markers in the corner overlay stack.
			// Only re-append it when the stack changed, since moving it forces a re-render.
			if (created || scaleBar.parent != sprite) {
				sprite.add(scaleBar)
			}
		}
	}

	private suspend fun onSpriteClick(sprite: SpriteImage, event: MouseEvent) {

		// make sure we can edit
		if (!editable) {
			return
		}
		val particlesInfo = particlesInfos
			.firstOrNull { it.editable }
			?: return

		// ignore clicks in measure tool mode
		if (measureTool?.isActive == true) {
			return
		}

		if (particleControls?.list?.source != ParticlesSource.User) {
			return
		}

		val click = event.clickRelativeTo(sprite, true)
			?: return

		// we clicked in the particles area, turn on the particle markers
		particlesInfo.checkbox.value = true

		// choose a radius for the new particle
		val radius = particlesInfo.newParticleRadius
			?: return

		val particle = Particle3D(
			x = click.x
				.normalizedToUnbinnedX(tiltSeries.imageDims)
				.toI(),
			y = click.y
				.flipNormalized()
				.normalizedToUnbinnedY(tiltSeries.imageDims)
				.toI(),
			z = sprite.index
				.sliceToUnbinnedZ(tiltSeries.imageDims),
			r = radius
				.toUnbinned(tiltSeries.imageDims)
		)

		// make a new particle and save the changes on the server
		val particleId = particleControls.addParticle3D(tiltSeries.id, particle)
			?: return
		particlesInfo.particles[particleId] = particle

		// make a new marker too
		val zSlice = sprite.index.sliceToUnbinnedZ(tiltSeries.imageDims)
		particlesInfo.makeMarker(particleId, particle, zSlice)

		particlesInfo.checkbox.update(particlesInfo)

		// bubble events up to the view
		onParticlesChange?.invoke()
	}

	private suspend fun deleteParticle(particleId: Int) {

		// make sure we can edit
		if (!editable) {
			return
		}
		val particlesInfo = particlesInfos
			.firstOrNull { it.editable }
			?: return

		if (particleControls?.list?.source != ParticlesSource.User) {
			return
		}

		// try to remove the particle from the server
		particleControls.removeParticle(tiltSeries.id, particleId)
			.takeIf { it }
			?: return

		// remove the particle locally
		particlesInfo.particles.remove(particleId)

		// remove the marker
		particlesInfo.markersByParticleId.remove(particleId)
			?.let { playableSprite.sprite?.remove(it) }

		particlesInfo.checkbox.update(particlesInfo)

		// bubble events up to the view
		onParticlesChange?.invoke()
	}
}

private object Colors {
	val green = Color.hex(0x00ff00)
	val blue = Color.hex(0x0000ff)
}
