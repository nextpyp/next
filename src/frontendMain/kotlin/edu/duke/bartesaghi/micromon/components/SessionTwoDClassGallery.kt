package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.services.TwoDClassesData
import io.kvision.html.Div


/**
 * Per-class session gallery. Read-only: sessions don't support class selection.
 */
class SessionTwoDClassGallery : Div(classes = setOf("session-two-d-class-host")) {

	private val gallery = TwoDClassGallery(showPills = false)

	init {
		add(gallery)
	}

	fun showIteration(twoDClasses: TwoDClassesData) {
		gallery.imageUrl = { classNum, size -> twoDClasses.classImageUrlSession(classNum, size) }
		gallery.metadataLabels = twoDClasses.metadataLabels
		gallery.classes = twoDClasses.classes
	}

	fun clearDisplayed() {
		gallery.metadataLabels = emptyList()
		gallery.classes = emptyList()
	}

	fun clearIterations() {
		clearDisplayed()
	}
}
