package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.toBytesString
import edu.duke.bartesaghi.micromon.extractGalleryNameFromUrl
import edu.duke.bartesaghi.micromon.extractGalleryUrlWithSize
import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.parseExtractGalleryName
import edu.duke.bartesaghi.micromon.services.ImageSize
import io.kvision.core.onEvent
import io.kvision.html.Button
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.html.image
import io.kvision.html.span


class ExtractPreviewGallery(
	title: String,
	private val urls: List<String>,
	emptyMessage: String,
	private val particleCounts: List<Long> = emptyList()
) : Div(classes = setOf("two-d-class-gallery", "extract-particle-gallery")) {

	private var tileSize: TwoDClassTileSize =
		TwoDClassTileSize.fromId(Storage.extractGalleryTileSize) ?: TwoDClassTileSize.Medium
	private val tilesElem = Div(classes = setOf("tiles"))
	private val minusButton = Button("", icon = "fas fa-minus", classes = setOf("btn-primary-chip", "panel-control-btn")).apply {
		this.title = "Smaller preview images"
	}
	private val plusButton = Button("", icon = "fas fa-plus", classes = setOf("btn-primary-chip", "panel-control-btn")).apply {
		this.title = "Larger preview images"
	}

	init {
		div(classes = setOf("gallery-toolbar", "selection")) {
			div(title, classes = setOf("title"))
			if (this@ExtractPreviewGallery.urls.isNotEmpty()) {
				div(classes = setOf("resize-stepper")) {
					add(this@ExtractPreviewGallery.minusButton)
					add(this@ExtractPreviewGallery.plusButton)
				}
			}
		}
		if (urls.isEmpty()) {
			div(emptyMessage, classes = setOf("empty"))
		} else {
			add(tilesElem)
			minusButton.onClick { setTileSize(tileSize.smaller()) }
			plusButton.onClick { setTileSize(tileSize.larger()) }
			renderTiles()
		}
	}

	private fun setTileSize(size: TwoDClassTileSize) {
		if (size == tileSize) {
			syncSizeButtons()
			return
		}
		tileSize = size
		Storage.extractGalleryTileSize = size.id
		renderTiles()
	}

	private fun syncSizeButtons() {
		minusButton.disabled = tileSize == TwoDClassTileSize.ExtraSmall
		plusButton.disabled = tileSize == TwoDClassTileSize.Large
	}

	private fun renderTiles() {
		syncSizeButtons()
		tilesElem.removeAll()
		TwoDClassTileSize.values().forEach { tilesElem.removeCssClass(it.cssClass) }
		tilesElem.addCssClass(tileSize.cssClass)
		val size = tileSize.imageSize
		urls.forEachIndexed { index, url ->
			val name = extractGalleryNameFromUrl(url)
			val caption = name?.let { parseExtractGalleryName(it) }
			val tileUrl = extractGalleryUrlWithSize(url, size.id)
			val particleCount = particleCounts.getOrNull(index)?.takeIf { it > 0 }
			val particleNumber = caption?.particleNumber
			tilesElem.div(classes = setOf("class-tile")) {
				div(classes = setOf("frame")) {
					this@ExtractPreviewGallery.keepImageOnTransientError(
						image(tileUrl, classes = setOf(dynamicImageClassName)),
						size
					)
					if (caption != null) {
						span(caption.seriesName, classes = setOf("thumbnail-overlay"))
					}
					if (particleCount != null || particleNumber != null) {
						div(classes = setOf("label")) {
							if (particleNumber != null) {
								span(
									"Particle ${particleNumber.formatWithDigitGroupsSeparator()}",
									classes = setOf("particles")
								)
							}
							if (particleCount != null) {
								val countText = if (particleCount == 1L) {
									"1 particle"
								} else {
									"${particleCount.formatWithDigitGroupsSeparator()} particles"
								}
								span(countText, classes = setOf("particles"))
							}
						}
					}
				}
			}
		}
	}

	private fun keepImageOnTransientError(img: io.kvision.html.Image, imageSize: ImageSize) {
		var loaded = false
		img.onEvent {
			load = { loaded = true }
			error = {
				if (!loaded) {
					img.src = "/img/placeholder/${imageSize.id}"
				}
			}
		}
	}
}

/**
 * Paint a saved size immediately. Measure in the background when it is not saved yet.
 * [lead] shares the size's row so a status bar can stay within two lines.
 */
fun Div.showArtifactSize(known: Long?, lead: String? = null, load: suspend () -> Long) {
	val line = div(classes = setOf("micrograph-stats"))
	fun paint(bytes: Long?) {
		val size = bytes?.let { "Size: ${it.toBytesString()}" }
		val text = listOfNotNull(lead?.takeIf { it.isNotBlank() }, size).joinToString(", ")
		if (text.isEmpty()) {
			line.hide()
		} else {
			line.content = text
			line.show()
		}
	}
	paint(known)
	if (known != null) {
		return
	}
	AppScope.launch {
		try {
			paint(load())
		} catch (_: Throwable) {
		}
	}
}
