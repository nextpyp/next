package edu.duke.bartesaghi.micromon.components

import io.kvision.html.Div
import kotlin.reflect.KMutableProperty0


/**
 * Second-level tabs that switch between a thumbnail gallery and a single-image detail view.
 * Put the [HyperGallery] in [galleryPane] and the detail panel in [imagePane].
 */
class GalleryImageSubTabs(
	persistence: KMutableProperty0<Int?>? = null,
	galleryTitle: String = "Gallery",
	imageTitle: String = "Image",
) : Div(classes = setOf("gallery-image-subtabs")) {

	val galleryPane = Div(classes = setOf("gallery-pane"))
	val imagePane = Div(classes = setOf("image-pane"))

	/** Called each time the Gallery sub-tab is activated (eg, to reposition [HyperGallery]). */
	var onGalleryActivate: () -> Unit = {}

	private val tabPanel: LazyTabPanel
	private val galleryTabId: Int
	private val imageTabId: Int

	init {
		var galleryId = 0
		var imageId = 1
		tabPanel = LazyTabPanel(classes = setOf("tabs", "tabs-nested")).apply {
			persistence?.let { this.persistence = it }
			galleryId = addTab(galleryTitle, "fas fa-image") { lazyTab ->
				lazyTab.onActivate = { this@GalleryImageSubTabs.onGalleryActivate() }
				lazyTab.elem.add(this@GalleryImageSubTabs.galleryPane)
			}.id
			imageId = addTab(imageTitle, "fas fa-desktop") { lazyTab ->
				lazyTab.elem.add(this@GalleryImageSubTabs.imagePane)
			}.id
			initWithDefaultTab()
		}
		galleryTabId = galleryId
		imageTabId = imageId
		add(tabPanel)
	}

	fun showGalleryTab() {
		tabPanel.showTab(galleryTabId)
	}

	fun showImageTab() {
		tabPanel.showTab(imageTabId)
	}
}
