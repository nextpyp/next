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


class SpriteImage(
    imageSrc: String,
    val length: Int,
	initialIndex: Int = 0
) : Div(classes = setOf("controllable-sprite")) {

	// we can't know the montage sizes until the image loads, so leave null for now
	var montage: MontageSizes? = null
		private set

    val img = image(imageSrc)

	init {

		// Hide until moveImage() positions the montage to the intended tile (avoids flashing slice 0).
		display = Display.NONE

		// wire up events
		img.onEvent {
			load = f@{

				// because Kotlin DSLs are dumb sometimes
				val sprite = this@SpriteImage

				// load the montage sizes from the raw image
				val imgElem = sprite.img.getHTMLElement() as? HTMLImageElement
					?: return@f
				val montage = MontageSizes.fromSquaredMontageImage(imgElem.naturalWidth, imgElem.naturalHeight, sprite.length)
				sprite.montage = montage

				// lock the aspect of the outer element to match the tile size
				sprite.setStyle("aspect-ratio", "${montage.tileWidth}/${montage.tileHeight}")

				// Correct the reserved aspect-ratio on the sprite's container to the actual tile aspect.
				// The container's aspect is pre-reserved (before load) from imageDims, which for tomogram
				// reconstructions is the raw tilt-series field of view (often non-square) rather than the
				// square-ish reconstruction slice actually shown here. Since the CSS stretches this sprite
				// to fill its container, a mismatched container aspect would offset overlaid particle
				// markers (positioned as a fraction of the box) vertically. Syncing the container to the
				// true tile aspect keeps the displayed slice and its markers aligned.
				(sprite.parent as? Widget)?.setStyle("aspect-ratio", "${montage.tileWidth}/${montage.tileHeight}")

				// resize the image to match the container size
				sprite.img.width = (montage.tilesX*100).perc

				// update to show the current sprite index
				sprite.moveImage()
			}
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
        img.left = (-x*100).perc
        img.top = (-y*100).perc
		display = Display.BLOCK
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
				// reassign the current index to update the UI
				navigate(currentIndex)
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
            val widget = UnshadowedWidget()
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


class SpritePanel (
    private val imageSrc: String,
    title: String,
    private val sizeStorage: KMutableProperty0<ImageSize?>,
    private val onReadyText: String,
    private val reserveAspectDims: ImageDims? = null
): SizedPanel(title, sizeStorage.get() ?: ImageSize.Medium) {

    var sprite: SpriteImage? = null
    val container: Div
    private var statusText = ""
    private var statusDiv: Div? = null
    var onReadyTextDiv: Container? = null
    var showing = false
    var loaded = false

    init {
        container = div {
            loading("Loading data...")
        }
        onResize = { newSize: ImageSize ->
            sizeStorage.set(newSize)
        }
    }

    /**
     * This function is necessary because the percentage of the image to display is dependent on the number
     * of images, which is unknown until the number of tilts has been determined.
     */
    fun load(length: Int, index: Int = 0) {
        val mySprite = SpriteImage(imageSrc, length, index)
        container.removeAll()
        val loadingElem = container.loading("Loading image...", classes = setOf("no-height"))
        var errorMessage: Container? = null
        mySprite.img.onEvent {
            load = {
                container.remove(loadingElem)
                val eMsg = errorMessage
                if (eMsg != null) container.remove(eMsg)
                if (!showing && !loaded) onReadyTextDiv = container.div(onReadyText)
                loaded = true
            }
            error = {
                container.remove(loadingElem)
                val eMsg = errorMessage
                if (eMsg != null) container.remove(eMsg)
                errorMessage = container.errorMessage("Failed to load image")
            }
        }
        val myStatus = container.div(statusText, classes = setOf("opaque-background"))
        container.add(mySprite)
        myStatus.display = Display.NONE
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
        if (textDiv != null) container.remove(textDiv)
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
    private val reserveAspectDims: ImageDims? = null
): SizedPanel(title, sizeStorage.get() ?: ImageSize.Medium) {

    var sprite: SpriteImage? = null
    var playable: PlayableSprite? = null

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
     * When [reserveAspectDims] is set, this div has a pre-reserved aspect-ratio so the controls bar
     * below it never shifts when the montage loads.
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
            val dims = this@PlayableSpritePanel.reserveAspectDims
            if (dims != null) {
                val w = dims.width.v
                val h = dims.height.v
                if (w > 0 && h > 0) {
                    setStyle("aspect-ratio", "$w/$h")
                    setStyle("width", "100%")
                }
            }
            loading("Loading data...")
        }
        imageFrame.add(imageArea)
        controlsArea = Div(classes = setOf("sprite-controls-area"))
        add(imageFrame)
        add(controlsArea)
        onResize = { newSize: ImageSize ->
            sizeStorage.set(newSize)
            onImageSizeChange(newSize)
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
        val mySprite = SpriteImage(imageSrc, length, index)

        // Clear only the image area; the controls bar is persistent.
        imageArea.removeAll()
        // Re-apply the reserved aspect so the image area holds its size while the new montage loads.
        val dims = reserveAspectDims
        if (dims != null) {
            val w = dims.width.v
            val h = dims.height.v
            if (w > 0 && h > 0) {
                imageArea.setStyle("aspect-ratio", "$w/$h")
                imageArea.setStyle("width", "100%")
            }
        }

        val loadingElem = imageArea.loading("Loading data...", classes = setOf("no-height"))
        var errorMessage: Container? = null
        mySprite.img.onEvent {
            load = {
				// NOTE: the HTML load event apparently gets called every time the <img> element enters the DOM,
				// (even after changing tabs containing the image) because the snabbdom shadow dom is a stupid idea
				// and does incredibly non-intuitive stuff that we have to work around all the time! Arg.
				// So only run the post-image-load code once after the image actually loads,
				// not every time the shadow DOM sneezes.
				if (loadingElem.parent != null) {
					imageArea.remove(loadingElem)
					errorMessage?.let { imageArea.remove(it) }
					onDone(mySprite)
				}
            }
            error = err@ {
                imageArea.remove(loadingElem)
				errorMessage?.let { imageArea.remove(it) }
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
