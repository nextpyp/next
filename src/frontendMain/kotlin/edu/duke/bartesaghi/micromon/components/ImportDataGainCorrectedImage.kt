package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.ifNonExistentUsePlaceholder
import edu.duke.bartesaghi.micromon.makeLive
import edu.duke.bartesaghi.micromon.revalidate
import edu.duke.bartesaghi.micromon.services.ImageSize
import io.kvision.html.Image


/**
 * Shows the gain-corrected preview image for import-data blocks in a resizable panel,
 * matching the [SizedPanel] controls used for Side View Projections.
 */
class ImportDataGainCorrectedImage(
	/** Where the image is served, e.g. [GainCheckPanels.jobImageBaseUrl] */
	private val imageBaseUrl: String,
	title: String = "Gain Corrected Image",
	/** Appended to the image URL, to get past the browser cache after a re-run */
	private val imageQuery: String = "",
) : SizedPanel(title, Storage.importDataImageSize) {

	private fun ImageSize.url() =
		"$imageBaseUrl/gainCorrectedImage/$id$imageQuery"

	// The dynamic class enrolls this in the revalidation sweep the block view runs when it mounts,
	// so a preview deleted by "delete files and data" stops being served out of the browser's cache
	private val imageElem = Image("", classes = setOf("full-width-image", dynamicImageClassName))

	init {
		imageElem.src = size.url()
		imageElem.ifNonExistentUsePlaceholder(size)
		// the block view is rebuilt when an import run ends, with the same URL: ask the server again
		// rather than show what the browser cached for it, often the placeholder
		imageElem.makeLive()
		add(imageElem)

		onResize = { newSize ->
			Storage.importDataImageSize = newSize
			imageElem.src = newSize.url()
			imageElem.revalidate()
		}
	}
}
