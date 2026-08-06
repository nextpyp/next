package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.reportError
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.html.h1


class ErrorView(val error: Throwable) : View {

	constructor (msg: String) : this(Exception(msg))

	// dump the error to the js console
	init {
		error.reportError()
	}

	override val routed = null
	override val elem = Div(classes = setOf("dock-page", "error-page"))

	override fun init(viewport: Viewport) {
		elem.div(classes = setOf("block-view-bar")) {
			h1("Something went wrong")
		}
		elem.div(classes = setOf("block-view-content")) {
			errorMessage(error)
		}
	}
}
