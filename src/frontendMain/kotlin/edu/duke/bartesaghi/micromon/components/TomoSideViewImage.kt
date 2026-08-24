package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.pyp.ImageDims
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.*
import io.kvision.html.Div
import io.kvision.html.Image
import js.getHTMLElement
import org.w3c.dom.HTMLImageElement


/**
 * Shows the side view image in a resizable panel.
 * When [imageDims] is provided, shows a scale bar and measure tool.
 * @param pathSuffix optional suffix for the URL path (e.g. "Half1" for sidesTiltSeriesImageHalf1)
 */
class TomoSideViewImage(
    jobId: String,
    tiltSeriesId: String,
    imageDims: ImageDims? = null,
    pathSuffix: String? = null
) : SizedPanel("Side View Projections", Storage.tomographyPreprocessingSideViewSize) {
    init {
        val basePath = "/kv/jobs/$jobId/data/$tiltSeriesId/sidesTiltSeriesImage"
        val imagePath = if (pathSuffix != null) "${basePath}${pathSuffix}" else basePath
        addSideViewContent(
            imagePath,
            imageDims
        )
    }
}

class TomoSideViewDenoiseImage(
    jobId: String,
    tiltSeriesId: String,
    imageDims: ImageDims? = null
) : SizedPanel("Side View Projections", Storage.tomographyPreprocessingSideViewSize) {
    init {
        addSideViewContent(
            "/kv/jobs/$jobId/data/$tiltSeriesId/sidesTiltSeriesDenoiseImage",
            imageDims
        )
    }
}

class TomoSideViewSegImage(
    jobId: String,
    tiltSeriesId: String,
    imageDims: ImageDims? = null
) : SizedPanel("Side View Projections", Storage.tomographyPreprocessingSideViewSize) {
    init {
        addSideViewContent(
            "/kv/jobs/$jobId/data/$tiltSeriesId/sidesTiltSeriesSegmentImage",
            imageDims
        )
    }
}

/**
 * @param pathSuffix optional suffix for the URL path (e.g. "Half1" for sidesTiltSeriesImageHalf1)
 */
class SessionTomoSideViewImage(
    sessionId: String,
    tiltSeriesId: String,
    imageDims: ImageDims? = null,
    pathSuffix: String? = null
) : SizedPanel("Side View Projections", Storage.tomographyPreprocessingSideViewSize) {
    init {
        val basePath = "/kv/tomographySession/$sessionId/$tiltSeriesId/sidesTiltSeriesImage"
        val imagePath = if (pathSuffix != null) "${basePath}${pathSuffix}" else basePath
        addSideViewContent(
            imagePath,
            imageDims
        )
    }
}

class SessionTomoSideViewDenoiseImage(
    sessionId: String,
    tiltSeriesId: String,
    imageDims: ImageDims? = null
) : SizedPanel("Side View Projections", Storage.tomographyPreprocessingSideViewSize) {
    init {
        addSideViewContent(
            "/kv/tomographySession/$sessionId/$tiltSeriesId/sidesTiltSeriesDenoiseImage",
            imageDims,
            usePlaceholderOnError = true
        )
    }
}

class SessionTomoSideViewSegImage(
    sessionId: String,
    tiltSeriesId: String,
    imageDims: ImageDims? = null
) : SizedPanel("Side View Projections", Storage.tomographyPreprocessingSideViewSize) {
    init {
        addSideViewContent(
            "/kv/tomographySession/$sessionId/$tiltSeriesId/sidesTiltSeriesSegImage",
            imageDims,
            usePlaceholderOnError = true
        )
    }
}

/**
 * Adds the side view image to the panel. When [imageDims] is non-null,
 * wraps the image in a positioned container and adds a scale bar and measure tool.
 * When [usePlaceholderOnError] is true, shows a placeholder image if the image fails to load.
 *
 * The image box is pre-sized from the last decoded side-view in this session (or
 * [imageDims] on the first visit) so stepping tilt-series does not collapse the panel.
 */
private fun SizedPanel.addSideViewContent(imageUrl: String, imageDims: ImageDims?, usePlaceholderOnError: Boolean = false) {
    val imageElem = Image("", classes = setOf("full-width-image"))
    if (usePlaceholderOnError) imageElem.ifNonExistentUsePlaceholder(size)

    val scaleBar = imageDims?.let { ScaleBar(it) }
    val imageFrame = Div(classes = setOf("sized-panel-image-frame"))
    lateinit var loadingElem: io.kvision.core.Container
    val imageContainerElem = Div(classes = setOf("sized-panel-image-content")).apply {
        position = Position.RELATIVE
        applyReservedAspect(PanelLayoutCache.resolve(PanelLayoutCache.SIDE_VIEW, imageDims))
        loadingElem = loading("Loading…")
        add(imageElem)
        if (scaleBar != null) add(scaleBar)
    }
    imageFrame.add(imageContainerElem)
    add(imageFrame)

    imageElem.setStyle("position", "absolute")
    imageElem.setStyle("top", "0")
    imageElem.setStyle("left", "0")
    imageElem.setStyle("width", "100%")
    imageElem.setStyle("height", "100%")
    imageElem.setStyle("object-fit", "contain")
    imageElem.setStyle("display", "block")
    imageElem.setStyle("z-index", "1")

    fun dismissLoading() {
        if (loadingElem.parent != null) {
            imageContainerElem.remove(loadingElem)
        }
    }

    imageElem.onEvent {
        load = {
            dismissLoading()
            val el = imageElem.getHTMLElement() as? HTMLImageElement
            val w = el?.naturalWidth ?: 0
            val h = el?.naturalHeight ?: 0
            if (w > 0 && h > 0) {
                imageContainerElem.applyReservedAspect(PanelLayoutCache.put(PanelLayoutCache.SIDE_VIEW, w, h))
            }
            scaleBar?.relayout()
        }
        error = {
            dismissLoading()
        }
    }

    imageElem.src = imageUrl

    scaleBar?.relayout()
    if (imageDims != null && scaleBar != null) {
        val measureTool = MeasureTool.ActivateButton(imageContainerElem, imageDims, MeasureTool.showIn(scaleBar))
        rightDiv.add(0, measureTool)
    }

    onResize = { newSize: ImageSize ->
        Storage.tomographyPreprocessingSideViewSize = newSize
        scaleBar?.relayout()
    }
}