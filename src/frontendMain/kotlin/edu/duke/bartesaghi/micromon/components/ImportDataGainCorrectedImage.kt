package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.ifNonExistentUsePlaceholder
import edu.duke.bartesaghi.micromon.services.ImageSize
import io.kvision.html.Image


/**
 * Shows the gain-corrected preview image for import-data blocks in a resizable panel,
 * matching the [SizedPanel] controls used for Side View Projections.
 */
class ImportDataGainCorrectedImage(
	private val jobId: String,
	title: String = "Gain Corrected Image",
) : SizedPanel(title, Storage.importDataImageSize) {

	private fun ImageSize.url() =
		"/kv/jobs/$jobId/gainCorrectedImage/$id"

	// The dynamic class enrolls this in the revalidation sweep the block view runs when it mounts,
	// so a preview deleted by "delete files and data" stops being served out of the browser's cache
	private val imageElem = Image("", classes = setOf("full-width-image", dynamicImageClassName))

	init {
		imageElem.src = size.url()
		imageElem.ifNonExistentUsePlaceholder(size)
		add(imageElem)

		onResize = { newSize ->
			Storage.importDataImageSize = newSize
			imageElem.src = newSize.url()
		}
	}
}
