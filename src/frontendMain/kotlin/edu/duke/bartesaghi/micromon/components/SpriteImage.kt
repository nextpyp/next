package edu.duke.bartesaghi.micromon.components


import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.pyp.ImageDims
import edu.duke.bartesaghi.micromon.pyp.MontageSizes
import edu.duke.bartesaghi.micromon.services.ImageSize
import io.kvision.core.*
import io.kvision.html.*
import io.kvision.utils.perc
import js.UnshadowedWidget
import js.getHTMLElement
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.html.dom.create
import kotlinx.html.js.input
import kotlinx.html.js.option
import kotlinx.html.js.select
import org.w3c.dom.HTMLImageElement
import org.w3c.dom.HTMLInputElement
import kotlin.reflect.KMutableProperty0


private const val DEFAULT_FRAME_LENGTH = 100 // ms per frame (larger = slower)
private val SPEEDS = listOf(4.0, 2.0, 1.0, 0.5, 0.25)
private const val SPRITE_MOVIE_LOADING_LABEL = "Loading movie"
private const val SPRITE_IMAGE_LOADING_LABEL = "Loading image"
private const val SPRITE_CUE_ON_IMAGE_CLASS = "on-image"

private fun Container.movieLoadingCue(): Div =
	div(classes = setOf("sprite-download-cue")) {
		span(SPRITE_MOVIE_LOADING_LABEL, classes = setOf("loading-label"))
	}

private fun Container.placeMovieCueOnImage(cue: Container) {
	cue.addCssClass(SPRITE_CUE_ON_IMAGE_CLASS)
	if (cue.parent != this) {
		(cue.parent as? Container)?.remove(cue)
		add(cue)
	}
}


class SpriteImage(
    imageSrc: String,
    val length: Int,
	initialIndex: Int = 0,
	private val aspectCacheKey: String? = null
) : Div(classes = setOf("controllable-sprite")) {

	// we can't know the montage sizes until the image loads, so leave null for now
	var montage: MontageSizes? = null
		private set

	/** Called once after tile size is known and the sprite is positioned. */
	var onMontageReady: () -> Unit = {}

	/** Called if the montage image fails to load. */
	var onLoadError: () -> Unit = {}

    val img = image(imageSrc)

	private var montageReadyNotified = false

	init {

		// Hide until moveImage() positions the montage to the intended tile (avoids flashing slice 0).
		display = Display.NONE

		aspectCacheKey?.let { key ->
			PanelLayoutCache.get(key)?.let { setStyle("aspect-ratio", it.css) }
		}

		img.onEvent {
			load = {
				applyMontageFromImage()
			}
			error = {
				onLoadError()
			}
		}
	}

	private fun applyMontageFromImage() {

		val sprite = this@SpriteImage
		val imgElem = sprite.img.getHTMLElement() as? HTMLImageElement
			?: return
		if (imgElem.naturalWidth <= 0 || imgElem.naturalHeight <= 0) {
			return
		}

		if (sprite.montage == null) {
			val montage = MontageSizes.fromSquaredMontageImage(imgElem.naturalWidth, imgElem.naturalHeight, sprite.length)
			sprite.montage = montage

			val tileW = montage.tileWidth
			val tileH = montage.tileHeight
			if (tileW > 0 && tileH > 0) {
				val aspect = sprite.aspectCacheKey?.let { PanelLayoutCache.put(it, tileW, tileH) }
					?: PanelLayoutCache.Aspect(tileW, tileH)

				sprite.setStyle("aspect-ratio", aspect.css)
				(sprite.parent as? Widget)?.apply {
					applyReservedAspect(aspect)
					rememberSpriteBoxHeight(sprite.aspectCacheKey)
				}
			}
		}

		// resize the image to match the container's tile grid
		val montage = sprite.montage ?: return
		sprite.img.width = (montage.tilesX*100).perc
		sprite.img.height = (montage.tilesY*100).perc

		// update to show the current sprite index
		sprite.moveImage()

		if (!sprite.montageReadyNotified) {
			sprite.montageReadyNotified = true
			sprite.onMontageReady()
		}
	}

	/** zero-based index into the (linearized) montage, in row-major order */
	var index: Int = initialIndex
		set(value) {
			field = value
			moveImage()
		}

	var x: Int = 0
		private set
	var y: Int = 0
		private set

    private fun moveImage() {
		val montage = montage
			?: return
        if (index >= this.length) {
            console.error("Attempted to move to image @ index ${index}, but only ${this.length} image(s) is/are present.")
            return
        }
        x = index % montage.tilesX
        y = index / montage.tilesX
		// Move the montage with a transform rather than left/top: transforms are
		// composited on the GPU, while left/top force layout + repaint of the
		// (very large) montage image on every frame, which makes scrubbing jumpy.
		// Translate percentages are relative to the img itself, which spans
		// tilesX x tilesY tiles.
		val tx = -x*100.0/montage.tilesX
		val ty = -y*100.0/montage.tilesY
		val transform = "translate($tx%, $ty%)"
		val imgElem = img.getHTMLElement()
		if (imgElem != null) {
			// write straight to the DOM to skip a KVision re-render per frame
			imgElem.style.transform = transform
		} else {
			img.setStyle("transform", transform)
		}
		if (display != Display.BLOCK) {
			display = Display.BLOCK
		}
    }
}


/**
 * Playable sprite control bar (play/pause, loop, boomerang, speed, slider).
 *
 * The sprite image is added to [imageParent]; this div (the controls bar) is added to [controlsParent].
 * Keeping image and controls in separate DOM parents prevents the controls from shifting
 * vertically when the image area changes height after the montage decodes.
 */
class PlayableSprite(
        imageParent: Container,
        controlsParent: Container,
        private val sprite: SpriteImage,
        loopByDefault: Boolean = true,
        boomerangByDefault: Boolean = true,
        autoplay: Boolean = false,
        var onIndexChange: (Int?) -> Unit
) : Div() {

    /**
     * Reflects the play/pause button's UI state.
     *
     * - `true` + [interval] != null: this sprite is the actual playback driver.
     * - `true` + [interval] == null: UI-only "playing" state, set externally via
     *   [setPlayingUi]; another panel is the actual driver and broadcasting indices here.
     * - `false`: paused.
     */
    var playing: Boolean = autoplay
        private set
    private var interval: Int? = null
    private var looping = loopByDefault
    private var boomerang = boomerangByDefault
    private var playingInReverse = false
    private var frameLength = DEFAULT_FRAME_LENGTH
    private var userInterruptedPlaying = false
    private var pendingSliderFrame: Int? = null

    /**
     * Fires after [play] or [pause] actually flips the playing state.
     * Note: [setPlayingUi] does NOT fire this — that path is reserved for follower
     * panels mirroring a leader's state (see [SliceIndexSync]).
     */
    var onPlayStateChange: (Boolean) -> Unit = {}

    private val playPauseButton: Span
    private val currentFrameLabel: Label
    private val slider: HTMLInputElement

    init {

		// Image goes into its own parent (reserved-aspect wrapper); controls (this div) go separately.
		imageParent.add(sprite)
        controlsParent.add(this)

        val controlsContainer = div(classes = setOf("sprite-controls-container"))
        controlsContainer.label("Image")
        currentFrameLabel = controlsContainer.label("${sprite.index + 1}", classes = setOf("current-frame-label"))
        controlsContainer.label("\u00a0of\u00a0${sprite.length}", classes = setOf("count-label"))
        playPauseButton = controlsContainer.span(classes = setOf("fas", "fa-play")).apply {
            onClick {
                val ps = this@PlayableSprite
                if (ps.playing) ps.pause() else ps.play(/* immediately = */ true)
            }
        }

        slider = document.create.input().apply {
            val ps = this@PlayableSprite
            value = (sprite.index + 1).toString()
            step = "1"
            min = "1"
            max = sprite.length.toString()
            type = "range"
            className = "tomo-gif-slider"

            addEventListener("input", {
				// Coalesce drag events to one update per animation frame: listeners
				// (e.g. particle overlays) can rebuild many DOM nodes per index change,
				// and running that for every input event makes the thumb lag.
				if (ps.pendingSliderFrame == null) {
					ps.pendingSliderFrame = window.requestAnimationFrame {
						ps.pendingSliderFrame = null
						navigate(currentIndex)
					}
				}
            })
            addEventListener("mousedown", {
                if (ps.playing) {
                    ps.pause()
                    ps.userInterruptedPlaying = true
                }
            })
            addEventListener("mouseup", {
                if (ps.userInterruptedPlaying) {
                    if (ps.sprite.index != ps.sprite.length - 1 || ps.looping) {
                        ps.play(/* immediately = */ false)
                    }
                    ps.userInterruptedPlaying = false
                }
            })

            val widget = UnshadowedWidget(classes = setOf("flex-grow"))
            widget.elem.appendChild(this)
            controlsContainer.add(widget)
        }

        controlsContainer.span(
            classes = setOf("fas", "fa-retweet", "sprite-checkbox") + if(loopByDefault) setOf("checked") else setOf()
        ).apply {
            title = "loop"
            onClick {
                val ps = this@PlayableSprite
                ps.looping = !ps.looping
                if (ps.looping) this.addCssClass("checked") else this.removeCssClass("checked")
            }
        }

        controlsContainer.span(
            classes = setOf("fas", "fa-exchange-alt", "sprite-checkbox") + if(boomerangByDefault) setOf("checked") else setOf()
        ).apply {
            title = "boomerang"
            onClick {
                val ps = this@PlayableSprite
                ps.boomerang = !ps.boomerang
                if (ps.boomerang) {
                    this.addCssClass("checked")
                } else {
                    this.removeCssClass("checked")
                    ps.playingInReverse = false
                }
            }
        }

        val speedSelector = document.create.select(classes = "speed-selector").apply {
            value = DEFAULT_FRAME_LENGTH.toString()
            title = "change speed"
            addEventListener("change", {
                val ps = this@PlayableSprite
                val wasPlaying = ps.playing
                if (wasPlaying) ps.pause()
                ps.frameLength = this.value.toInt()
                if (wasPlaying) ps.play(/* immediately = */ false)
            })
            val widget = UnshadowedWidget(classes = setOf("speed-slot"))
            widget.elem.appendChild(this)
            controlsContainer.add(widget)
        }

        val createOption: (String, String) -> Unit = { s1, s2 ->
            speedSelector.appendChild(
                document.create.option(content = s2).apply {
                    value = s1
                    selected = (s1 == DEFAULT_FRAME_LENGTH.toString())
                }
            )
        }

        SPEEDS.map { createOption(/* value = */ (DEFAULT_FRAME_LENGTH / it).toString(), /* label = */ it.toString() + "x\u00a0") }

        if (autoplay) play(false)
    }

    private fun nextFrame() {
        var newIndex = if (playingInReverse) sprite.index - 1 else sprite.index + 1
        if (newIndex >= sprite.length) {
            if (!boomerang) {
                // Either jump to the start, or stop altogether
                if (looping) {
                    newIndex = 0
                } else {
                    pause()
                    return
                }
            } else {
                playingInReverse = true
                newIndex = sprite.index - 1
            }
        }
        if (newIndex == -1) {
            // Can only happen if we were playing in reverse
            playingInReverse = false
            if (looping) {
                newIndex = 1
            } else {
                pause()
                return
            }
        }
        sprite.index = newIndex
        slider.value = (newIndex + 1).toString()
        currentFrameLabel.content = (newIndex + 1).toString()
        onIndexChange(newIndex)
    }

    /**
     * Starts the playback interval on this sprite. Idempotent: a no-op if an
     * interval is already running.
     *
     * Fires [onPlayStateChange] whenever the interval actually starts. This includes
     * the "follower → leader" upgrade case: the panel's `playing` flag was already
     * `true` (UI-only, set by [setPlayingUi]) but no interval was running, and now it is.
     * The receiving sync needs to know about this so it can update its leader bookkeeping.
     */
    fun play(immediately: Boolean = true) {
        if (interval != null) return
        playPauseButton.removeCssClass("fa-play")
        playPauseButton.addCssClass("fa-pause")
        playing = true

        if (sprite.index == sprite.length - 1) {
            // Deal with pressing "Play" at the end of the line
            if (!boomerang) {
                sprite.index = -1
            }
        }

        if (immediately) nextFrame()
        interval = window.setInterval({ nextFrame() }, frameLength)

        onPlayStateChange(true)
    }

    /**
     * Stops the playback interval (if any) and switches the UI to the paused state.
     * Fires [onPlayStateChange] iff the panel was previously in the "playing" state
     * (real or UI-only); calling pause on an already-paused sprite is a silent no-op.
     */
    fun pause() {
        val wasPlaying = playing
        playPauseButton.addCssClass("fa-play")
        playPauseButton.removeCssClass("fa-pause")
        playing = false
        interval?.let { window.clearInterval(it) }
        interval = null

        if (wasPlaying) onPlayStateChange(false)
    }

    /**
     * Mirrors a remote panel's playing state on this sprite's UI WITHOUT starting or
     * stopping the playback interval and WITHOUT firing [onPlayStateChange].
     *
     * Used by [SliceIndexSync] so all tabs' play/pause buttons reflect the same state
     * while only the leader actually drives playback (avoids multiple intervals racing
     * each other and doubling the effective playback rate).
     */
    fun setPlayingUi(uiPlaying: Boolean) {
        if (uiPlaying) {
            playPauseButton.removeCssClass("fa-play")
            playPauseButton.addCssClass("fa-pause")
        } else {
            playPauseButton.addCssClass("fa-play")
            playPauseButton.removeCssClass("fa-pause")
        }
        playing = uiPlaying
    }

	/**
	 * zero-based index
	 */
	var currentIndex: Int
		get() {
			return slider.value.toInt() - 1
		}
		set(value) {

			// clamp the value
			val index = if (value < 0) {
				0
			} else if (value >= sprite.length) {
				sprite.length - 1
			} else {
				value
			}

			slider.value = "${index + 1}"
			navigate(index)
		}

	val indexRange: IntRange get() =
		0 until sprite.length

	private fun navigate(index: Int) {

		sprite.index = index
		currentFrameLabel.content = "${index + 1}"

		// emit a 0-based index to match the rest of the API (sprite.index, currentIndex, nextFrame)
		onIndexChange(index)
	}
}


internal fun SizedPanel.measureButton(): MeasureTool.ActivateButton? =
    measureSlot.getChildren()
        .firstOrNull { MeasureTool.isButton(it) }
        as? MeasureTool.ActivateButton

/** Put the ruler in the header slot once. Panels without a scale bar or dims keep an empty slot. */
internal fun SizedPanel.installMeasureButton(container: Div, scaleBar: ScaleBar?, dims: ImageDims?) {
    val bar = scaleBar ?: return
    val measureDims = dims ?: return
    if (measureButton() != null) {
        return
    }
    measureSlot.add(MeasureTool.ActivateButton(container, measureDims, MeasureTool.showIn(bar)))
}

/** Put the bar on [host] now. The host is a positioned tile (preview or sprite) so the bar sizes correctly. */
private fun attachScaleBarTo(host: Container, scaleBar: ScaleBar?) {
    val bar = scaleBar ?: return
    if (bar.parent != host) {
        host.add(bar)
    }
    bar.relayout()
}

private fun SizedPanel.attachMeasureAndScaleBar(sprite: SpriteImage, scaleBar: ScaleBar?, dims: ImageDims?) {
    val measureDims = dims ?: return
    attachScaleBarTo(sprite, scaleBar)
    val button = measureButton()
    if (button != null) {
        button.retarget(sprite, measureDims)
    } else {
        installMeasureButton(sprite, scaleBar, measureDims)
    }
}

class SpritePanel (
    private val imageSrc: String,
    title: String,
    private val sizeStorage: KMutableProperty0<ImageSize?>,
    private val onReadyText: String,
    private val reserveAspectDims: ImageDims? = null,
    private val aspectCacheKey: String? = null,
    private val measureDims: ImageDims? = null
): SizedPanel(title, sizeStorage.get() ?: ImageSize.Medium) {

    var sprite: SpriteImage? = null
    private val imageArea: Div
    private val captionArea: Div
    val container: Div get() = imageArea
    private var statusText = ""
    private var statusDiv: Div? = null
    var onReadyTextDiv: Container? = null
    var showing = false
    var loaded = false
    private val scaleBar = measureDims?.let { ScaleBar(it) }

    init {
        captionArea = Div(classes = setOf("sized-panel-caption"))
        onReadyTextDiv = captionArea.div(onReadyText)
        val imageFrame = Div(classes = setOf("sized-panel-image-frame"))
        imageArea = Div(classes = setOf("sprite-image-area")).apply {
            applyReservedSpriteBox(this@SpritePanel.aspectCacheKey, this@SpritePanel.reserveAspectDims)
            loading(SPRITE_IMAGE_LOADING_LABEL)
        }
        imageFrame.add(imageArea)
        add(captionArea)
        add(imageFrame)
        installMeasureButton(imageArea, scaleBar, measureDims)
        onResize = { newSize: ImageSize ->
            sizeStorage.set(newSize)
            imageArea.clearReservedSpriteMinHeight()
            scaleBar?.relayout()
        }
    }

    private fun applyReservedAspectToArea() {
        imageArea.applyReservedSpriteBox(aspectCacheKey, reserveAspectDims)
    }

    /**
     * This function is necessary because the percentage of the image to display is dependent on the number
     * of images, which is unknown until the number of tilts has been determined.
     */
    fun load(length: Int, index: Int = 0) {
        val mySprite = SpriteImage(imageSrc, length, index, aspectCacheKey = aspectCacheKey)
        imageArea.removeAll()
        applyReservedAspectToArea()
        val loadingElem = imageArea.loading(SPRITE_IMAGE_LOADING_LABEL)
        var errorMessage: Container? = null
        mySprite.onMontageReady = {
            if (loadingElem.parent != null) {
                imageArea.remove(loadingElem)
            }
            val eMsg = errorMessage
            if (eMsg != null) imageArea.remove(eMsg)
            imageArea.rememberSpriteBoxHeight(aspectCacheKey)
            loaded = true
            attachMeasureAndScaleBar(mySprite, scaleBar, measureDims)
        }
        mySprite.onLoadError = {
            if (loadingElem.parent != null) {
                imageArea.remove(loadingElem)
            }
            val eMsg = errorMessage
            if (eMsg != null) imageArea.remove(eMsg)
            errorMessage = imageArea.errorMessage("Failed to load image")
        }
        statusDiv?.let { captionArea.remove(it) }
        val myStatus = captionArea.div(statusText, classes = setOf("opaque-background"))
        myStatus.display = Display.NONE
        imageArea.add(mySprite)
        mySprite.display = Display.NONE
        statusDiv = myStatus
        sprite = mySprite
    }

    fun myShow(index: Int) {
        val mySprite = sprite ?: return
        val myStatus = statusDiv
        val textDiv = onReadyTextDiv
        mySprite.index = index
        mySprite.display = Display.BLOCK
        myStatus?.display = Display.BLOCK
        if (textDiv != null) captionArea.remove(textDiv)
        onReadyTextDiv = null
        showing = true
    }

    fun setStatusText(s: String) {
        val myStatus = statusDiv
        if (myStatus != null) {
            myStatus.content = s
        } else {
            statusText = s
        }
    }
}

class PlayableSpritePanel (
    private val imageSrc: String,
    title: String,
    private val sizeStorage: KMutableProperty0<ImageSize?>,
    private val loopByDefault: Boolean = true,
    private val boomerangByDefault: Boolean = true,
    private val autoplay: Boolean = false,
    var onIndexChange: (Int?) -> Unit = {},
    var onImageSizeChange: (ImageSize) -> Unit = {},
    private val placeholderOnError: Boolean = false,
    private val reserveAspectDims: ImageDims? = null,
    private val aspectCacheKey: String? = null,
    private val measureDims: ImageDims? = null,
    private val previewSrc: String? = null
): SizedPanel(title, sizeStorage.get() ?: ImageSize.Medium) {

    var sprite: SpriteImage? = null
    var playable: PlayableSprite? = null
    private val scaleBar = measureDims?.let { ScaleBar(it) }

    /**
     * Fires once the mid-frame preview is on screen, while the full montage may still
     * be downloading. Used to overlay things that only need the still image, e.g. the scale bar.
     */
    var onPreviewReady: () -> Unit = {}

    /**
     * Index to apply to the playable sprite once it's been created by [load].
     * Used so that callers can set a desired index before the panel is loaded
     * (e.g., via [SliceIndexSync] when this panel lives in a tab that hasn't
     * been rendered yet).
     */
    private var pendingIndex: Int? = null

    /**
     * UI playing state to apply to the playable sprite once it's been created by [load].
     * Mirrors [pendingIndex] for play/pause UI.
     */
    private var pendingPlayingUi: Boolean? = null

    /** Currently shown 0-based sprite index, or null if the playable sprite hasn't been created yet. */
    val currentIndex: Int? get() = playable?.currentIndex

    /**
     * Sets the currently shown 0-based sprite index.
     * If the playable sprite hasn't been created yet (i.e., [load] hasn't been called),
     * the value is stored as pending and applied after [load].
     */
    fun setCurrentIndex(index: Int) {
        val p = playable
        if (p != null) {
            p.currentIndex = index
        } else {
            pendingIndex = index
        }
    }

    /**
     * Fires after the underlying playable sprite's play/pause state changes (real transitions only,
     * not UI-only updates from [setPlayingUi]). Reassign this freely; calls are forwarded through
     * to the playable sprite via a stable lambda set up in [load].
     */
    var onPlayStateChange: (Boolean) -> Unit = {}

    /** True iff the playable sprite is in the "playing" UI state (driver or follower). */
    val playing: Boolean get() = playable?.playing ?: false

    /** Starts playback on this panel. No-op if [load] hasn't been called yet. */
    fun play(immediately: Boolean = true) {
        playable?.play(immediately)
    }

    /** Pauses playback on this panel. No-op if [load] hasn't been called yet. */
    fun pause() {
        playable?.pause()
    }

    /**
     * Updates only the play/pause UI state; doesn't start or stop the playback interval.
     * Used by [SliceIndexSync] to mirror the leader's state on follower panels.
     * If [load] hasn't run yet, the value is stored as pending and applied after [load].
     */
    fun setPlayingUi(uiPlaying: Boolean) {
        val p = playable
        if (p != null) {
            p.setPlayingUi(uiPlaying)
        } else {
            pendingPlayingUi = uiPlaying
        }
    }

    /**
     * Direct sized-panel child that receives the standard panel body padding.
     * Wraps [imageArea] so montage sprites inset like other panel images.
     */
    val imageFrame: Div

    /**
     * Holds the sprite montage and reserves aspect-ratio before decode.
     * Aspect comes from [PanelLayoutCache] (after the first image in the session)
     * or [reserveAspectDims], so the controls bar below never shifts on navigation.
     */
    val imageArea: Div

    /** Controls bar div (play/pause, slider, etc.) — always below [imageFrame] in the DOM. */
    val controlsArea: Div

    /** Alias kept for callers that add scale bars / particle markers to the image area. */
    val container: Div get() = imageArea

    private var placeholderElem: Component? = null

    init {
        imageFrame = Div(classes = setOf("sized-panel-image-frame"))
        imageArea = Div(classes = setOf("sprite-image-area")).apply {
            applyReservedSpriteBox(this@PlayableSpritePanel.aspectCacheKey, this@PlayableSpritePanel.reserveAspectDims)
            this.movieLoadingCue()
        }
        imageFrame.add(imageArea)
        controlsArea = Div(classes = setOf("sprite-controls-area"))
        // Placeholder row so the panel height includes the slider before load().
        controlsArea.div(classes = setOf("sprite-controls-container"))
        add(imageFrame)
        add(controlsArea)
        installMeasureButton(imageArea, scaleBar, measureDims)
        onResize = { newSize: ImageSize ->
            sizeStorage.set(newSize)
            imageArea.clearReservedSpriteMinHeight()
            onImageSizeChange(newSize)
            scaleBar?.relayout()
        }
    }

    /**
     * This function is necessary because the percentage of the image to display is dependent on the number
     * of images, which is unknown until the number of tilts has been determined.
     */
    fun load(
		length: Int,
		index: Int,
		onDone: (sprite: SpriteImage) -> Unit = { _ -> }
	) {
        placeholderElem = null
        val mySprite = SpriteImage(imageSrc, length, index, aspectCacheKey = aspectCacheKey)

        // Clear only the image area; the controls bar is persistent.
        imageArea.removeAll()
        // Re-apply the reserved aspect so the image area holds its size while the new montage loads.
        imageArea.applyReservedSpriteBox(aspectCacheKey, reserveAspectDims)

        var previewElem: Widget? = null
        var downloadCue: Container? = null
        var overlaysActive = true
        var errorMessage: Container? = null

        fun removeCue() {
            downloadCue?.let { cue ->
                (cue.parent as? Container)?.remove(cue)
            }
            downloadCue = null
        }

        fun clearOverlays(keepPreview: Boolean = false) {
            if (!overlaysActive) return
            overlaysActive = false
            removeCue()
            if (!keepPreview) {
                previewElem?.let { if (it.parent != null) imageArea.remove(it) }
                previewElem = null
            }
        }

        val midSrc = previewSrc
        // Black cue on the empty (white) canvas until a mid-frame is actually on screen.
        downloadCue = imageArea.movieLoadingCue()
        if (midSrc != null) {
            // Class lives on a wrapper so the preview is always a positioned tile,
            // even if KVision puts extra classes on the <img> itself.
            val previewBox = imageArea.div(classes = setOf("sprite-preview"))
            val preview = previewBox.image(midSrc)
            previewElem = previewBox
            var previewNotified = false
            fun notifyPreviewReady() {
                if (previewNotified || !overlaysActive) return
                previewNotified = true
                downloadCue?.let { previewBox.placeMovieCueOnImage(it) }
                previewBox.addCssClass("ready")
                // The still is enough to size the bar; don't wait for the montage.
                attachScaleBarTo(imageArea, scaleBar)
                this@PlayableSpritePanel.onPreviewReady()
            }
            preview.onEvent {
                load = { notifyPreviewReady() }
                error = {
                    if (overlaysActive && previewBox.parent != null) {
                        imageArea.remove(previewBox)
                        if (previewElem === previewBox) previewElem = null
                    }
                }
            }
            fun checkPreviewAlreadyLoaded() {
                val el = preview.getHTMLElement() as? HTMLImageElement
                if (el != null && el.complete && el.naturalWidth > 0) {
                    notifyPreviewReady()
                }
            }
            checkPreviewAlreadyLoaded()
            window.setTimeout({ checkPreviewAlreadyLoaded() }, 0)
        }

        mySprite.onMontageReady = {
			// NOTE: the HTML load event apparently gets called every time the <img> element enters the DOM,
			// (even after changing tabs containing the image) because the snabbdom shadow dom is a stupid idea
			// and does incredibly non-intuitive stuff that we have to work around all the time! Arg.
			// So only run the post-image-load code once after the image actually loads,
			// not every time the shadow DOM sneezes.
			if (overlaysActive) {
				clearOverlays()
				errorMessage?.let { imageArea.remove(it) }
				imageArea.rememberSpriteBoxHeight(aspectCacheKey)
				attachMeasureAndScaleBar(mySprite, scaleBar, measureDims)
				onDone(mySprite)
			}
        }
        mySprite.onLoadError = err@ {
            val hadPreview = previewElem?.parent != null
            clearOverlays(keepPreview = hadPreview)
            errorMessage?.let { imageArea.remove(it) }
            if (hadPreview) return@err
            if (placeholderOnError) {
                // Only add placeholder once; error can re-fire when tab is re-shown
                if (placeholderElem != null) return@err
                val placeholderSize = sizeStorage.get()?.id ?: ImageSize.Medium.id
                val placeholder = image("/img/placeholder/$placeholderSize", classes = setOf("full-width-image"))
                imageArea.add(placeholder)
                placeholderElem = placeholder
            } else {
                errorMessage = imageArea.errorMessage("Failed to load image")
            }
        }
        sprite = mySprite

		// Apply any pending index before the sprite enters the DOM so the first paint is correct.
		pendingIndex?.let { idx ->
			pendingIndex = null
			mySprite.index = idx
		}

        // Rebuild the controls bar for each new sprite (PlayableSprite holds a fixed sprite ref).
        // Because controlsArea is a sibling of imageArea (not a child), it sits at a stable DOM
        // position below the reserved image area and does not shift when the montage decodes.
        controlsArea.removeAll()
        val newPlayable = PlayableSprite(
            imageParent = imageArea,
            controlsParent = controlsArea,
            sprite = mySprite,
            loopByDefault = loopByDefault,
            boomerangByDefault = boomerangByDefault,
            autoplay = autoplay,
            onIndexChange = this@PlayableSpritePanel.onIndexChange
        )
        // Forward play state changes through a stable lambda that re-reads [onPlayStateChange]
        // each invocation, so callers (e.g., SliceIndexSync) that swap in their own handler
        // _after_ [load] still get notified.
        newPlayable.onPlayStateChange = { state -> this@PlayableSpritePanel.onPlayStateChange(state) }
        playable = newPlayable

        // Sprite is appended after the cue; put a non-preview cue back on top of the tile.
        downloadCue?.let { cue ->
            if (cue.parent == imageArea) {
                imageArea.remove(cue)
                imageArea.add(cue)
            }
        }

        // Same for any pending UI play state.
        pendingPlayingUi?.let { state ->
            pendingPlayingUi = null
            newPlayable.setPlayingUi(state)
        }
    }
}


/**
 * Keeps the slider position AND play/pause state of multiple [PlayableSpritePanel]s in sync.
 *
 * Useful when a UI shows several views of the same underlying tomographic volume
 * across separate tabs (e.g., original / denoised / half-1 / half-2): the user
 * picks a z-slice or hits play in one tab and expects the same state when switching
 * tabs.
 *
 * Usage:
 * ```
 * val sync = SliceIndexSync()
 * sync.add(panel1)
 * sync.add(panel2)
 * ```
 *
 * The sync chains each panel's existing `onIndexChange` and `onPlayStateChange`
 * callbacks rather than replacing them, so any pre-existing handlers
 * (e.g., particle marker refresh) still fire.
 *
 * Play/pause is coordinated using a "leader" pattern: only one panel actually runs
 * its `setInterval` to drive playback; the others have their UI mirrored via
 * [PlayableSpritePanel.setPlayingUi]. This avoids multiple intervals racing each
 * other (which would double the effective frame rate) while still keeping every
 * tab's button visually consistent. When the user clicks pause on _any_ tab — even
 * a follower whose UI just mirrors the leader — the actual leader is paused.
 *
 * Panels added after a slider has already moved or playback has started will snap
 * to the current shared state immediately (or as soon as [PlayableSpritePanel.load]
 * runs, via the pending-index / pending-UI mechanism).
 */
class SliceIndexSync {

    private val panels = mutableListOf<PlayableSpritePanel>()

    // -- Slice index sync --

    private var currentIndex: Int? = null
    /** Re-entrancy guard: true while a slice-index broadcast is propagating to other panels. */
    private var broadcasting = false

    // -- Play/pause sync --

    /**
     * The panel currently driving playback (running the actual setInterval).
     * `null` means the group is paused.
     */
    private var leader: PlayableSpritePanel? = null
    /** Re-entrancy guard: true while a play-state broadcast is propagating to other panels. */
    private var broadcastingPlay = false

    fun add(panel: PlayableSpritePanel) {
        panels.add(panel)

        // -- Slice index sync --
        // Wrap the existing onIndexChange so we don't clobber per-panel handlers
        // (e.g., TomoParticlesImage uses it to refresh particle markers).
        val existingIndex = panel.onIndexChange
        panel.onIndexChange = { index ->
            existingIndex(index)
            if (!broadcasting && index != null) {
                broadcastIndex(panel, index)
            }
        }

        // If the group already has a shared position, snap the new panel to it.
        currentIndex?.let { panel.setCurrentIndex(it) }

        // -- Play/pause sync --
        val existingPlay = panel.onPlayStateChange
        panel.onPlayStateChange = { isPlaying ->
            existingPlay(isPlaying)
            if (!broadcastingPlay) {
                broadcastPlayState(panel, isPlaying)
            }
        }

        // If the group is already playing, mirror the playing state on the new panel.
        if (leader != null && leader !== panel) {
            panel.setPlayingUi(true)
        }
    }

    private fun broadcastIndex(source: PlayableSpritePanel, index: Int) {
        // Skip if we're already at this index — prevents redundant work and
        // avoids re-triggering ourselves via the pending-index path during load.
        if (currentIndex == index) return
        currentIndex = index
        broadcasting = true
        try {
            for (p in panels) {
                if (p !== source) {
                    p.setCurrentIndex(index)
                }
            }
        } finally {
            broadcasting = false
        }
    }

    private fun broadcastPlayState(source: PlayableSpritePanel, isPlaying: Boolean) {
        broadcastingPlay = true
        try {
            if (isPlaying) {
                // [source] just started playing — make it the new leader, pause whoever was leader
                // before (so we never have two intervals running simultaneously), and mirror
                // the playing state on every other panel.
                val prev = leader
                if (prev != null && prev !== source) prev.pause()
                leader = source
                for (p in panels) {
                    if (p !== source) p.setPlayingUi(true)
                }
            } else {
                // Any pause request — from the leader itself or a follower whose synced UI
                // was clicked — should stop the group. If it came from a follower, also
                // pause the actual leader (since followers don't run intervals).
                val prev = leader
                if (prev != null && prev !== source) prev.pause()
                leader = null
                for (p in panels) {
                    if (p !== source) p.setPlayingUi(false)
                }
            }
        } finally {
            broadcastingPlay = false
        }
    }
}
