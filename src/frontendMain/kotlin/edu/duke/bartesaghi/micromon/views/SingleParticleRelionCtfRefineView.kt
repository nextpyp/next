package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.components.BlockContentContext
import edu.duke.bartesaghi.micromon.services.ISingleParticleRelionCtfRefineService
import edu.duke.bartesaghi.micromon.services.SingleParticleRelionCtfRefineData
import io.kvision.core.Widget
import io.kvision.html.div
import js.unshadow
import kotlinx.browser.document
import kotlinx.html.dom.create
import kotlinx.html.js.iframe


object SingleParticleRelionCtfRefineView {

	suspend fun mountBlockContent(ctx: BlockContentContext, job: SingleParticleRelionCtfRefineData) {
		val content = ctx.content
		content.addCssClass("relion-ctfrefine-view")
		content.div(classes = setOf("pdf-viewer")) {
			add(pdfViewer(ISingleParticleRelionCtfRefineService.logfilePdfPath(job.jobId)))
		}
	}
}

private fun pdfViewer(url: String): Widget {
	val iframe = document.create.iframe {
		src = url
	}
	iframe.style.width = "100%"
	iframe.style.height = "100%"
	iframe.style.border = "none"
	return unshadow(iframe, setOf("pdf-embed"))
}
