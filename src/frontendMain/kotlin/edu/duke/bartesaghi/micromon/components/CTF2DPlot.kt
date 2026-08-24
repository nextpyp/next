package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.toFixed
import io.kvision.core.*
import io.kvision.html.Div
import io.kvision.html.Image
import io.kvision.html.div
import js.getHTMLElement


open class CTF2DPlot(
	datum: PreprocessingData,
	val imageUrl: (ImageSize) -> String
) : SizedPanel("2D CTF Profile", Storage.ctffindSize, includeLarge = false) {

	private val image = Image("")
	private val imageFrame = Div(classes = setOf("sized-panel-image-frame"))
	private val imageContainer = Div(classes = setOf("sized-panel-image-content"))
	private var loadingElem: Container? = null

	init {

		div(classes = setOf("sized-panel-caption")) {
			div("DF1 ${datum.defocus1.toFixed(1)} A, DF2 ${datum.defocus2.toFixed(1)} A")
			div("Angast ${datum.angleAstig.toFixed(1)}\u00b0, Score ${datum.ccc.toFixed(2)}")
		}

		imageContainer.apply {
			position = Position.RELATIVE
			applyReservedAspect(PanelLayoutCache.resolve(PanelLayoutCache.CTF_2D_PLOT, null))
			this@CTF2DPlot.loadingElem = loading("Loading image")
			add(this@CTF2DPlot.image)
		}
		image.setStyle("position", "absolute")
		image.setStyle("top", "0")
		image.setStyle("left", "0")
		image.setStyle("width", "100%")
		image.setStyle("height", "100%")
		image.setStyle("object-fit", "contain")
		image.setStyle("display", "block")
		image.setStyle("z-index", "1")
		imageFrame.add(imageContainer)
		add(imageFrame)

		image.onEvent {
			load = {
				loadingElem?.let { imageContainer.remove(it) }
				loadingElem = null
				val el = image.getHTMLElement() as? org.w3c.dom.HTMLImageElement
				val w = el?.naturalWidth ?: 0
				val h = el?.naturalHeight ?: 0
				if (w > 0 && h > 0) {
					imageContainer.applyReservedAspect(PanelLayoutCache.put(PanelLayoutCache.CTF_2D_PLOT, w, h))
				}
			}
			error = {
				loadingElem?.let { imageContainer.remove(it) }
				loadingElem = null
			}
		}

		onResize = { newSize ->

			// save the new size
			Storage.ctffindSize = newSize

			// update the image
			image.src = imageUrl(newSize)

		}

		image.src = imageUrl(size)
	}
}


class Micrograph2DPlot(
	val job: JobData,
	val micrograph: MicrographMetadata
) : CTF2DPlot(
	micrograph,
	imageUrl = { size -> micrograph.ctffindUrl(job, size) },
)


class TiltSeries2DPlot(
	val job: JobData,
	val tiltSeries: TiltSeriesData
) : CTF2DPlot(
	tiltSeries,
	imageUrl = { size -> tiltSeries.ctffindUrl(job, size) }
)


class SessionMicrograph2DPlot(
	session: SessionData,
	val micrograph: MicrographMetadata
) : CTF2DPlot(
	micrograph,
	imageUrl = { size -> micrograph.ctffindUrl(session, size) }
)


class SessionTiltSeries2DPlot(
	session: SessionData,
	val tiltSeries: TiltSeriesData
) : CTF2DPlot(
	tiltSeries,
	imageUrl = { size -> tiltSeries.ctffindUrl(session, size) }
)
