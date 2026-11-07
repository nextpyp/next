package edu.duke.bartesaghi.micromon.components.refinement

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.components.BigListNav
import edu.duke.bartesaghi.micromon.components.SizedPanel
import edu.duke.bartesaghi.micromon.emptyMessage
import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.services.HelixReprojectionIteration
import edu.duke.bartesaghi.micromon.services.HelixReprojectionKind
import edu.duke.bartesaghi.micromon.services.ImageSize
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.Services
import io.kvision.html.Div
import io.kvision.html.Image
import io.kvision.html.div
import io.kvision.utils.px


/**
 * Summed classes and reprojections for one helix inimodel2d iteration,
 * in the same resizable panels as Projections/Slices.
 */
class HelixReprojectionsPanels(
	val job: JobData,
	private val preferredIteration: Int?,
) : Div(classes = setOf("helix-reprojections")) {

	private val panels = Div()

	init {
		emptyMessage("Loading reprojections ...")
		AppScope.launch {
			load()
		}
	}

	private suspend fun load() {
		val data = try {
			Services.integratedRefinement.getHelixReprojections(job.jobId)
		} catch (t: Throwable) {
			removeAll()
			errorMessage(t)
			return
		}
		removeAll()
		val iterations = data.iterations
		if (iterations.isEmpty()) {
			emptyMessage("No run_itNNN_summed_classes.mrcs")
			return
		}
		val start = iterations.indexOfFirst { it.iteration == preferredIteration }
			.takeIf { it >= 0 }
			?: iterations.lastIndex
		val nav = BigListNav(
			items = iterations.map { it.iteration },
			initialIndex = start,
			initialLive = null,
			has100 = false,
			onShow = { index -> show(iterations[index]) }
		)
		nav.labeler = { index ->
			"it${iterations[index].iteration.toString().padStart(3, '0')}"
		}
		div(classes = setOf("tabnav")) {
			add(nav)
		}
		add(panels)
		nav.showItem(start, false)
	}

	private fun show(row: HelixReprojectionIteration) {
		panels.removeAll()
		val images = buildList {
			if (row.summedCount > 0) {
				add(HelixMrcImage("Summed classes", HelixReprojectionKind.Summed, row.summedCount, row.summedWidth, row.summedHeight))
			}
			if (row.reprojectionCount > 0) {
				add(HelixMrcImage("Reprojections", HelixReprojectionKind.Reprojections, row.reprojectionCount, row.reprojectionWidth, row.reprojectionHeight))
			}
		}
		if (images.isEmpty()) {
			val label = "it${row.iteration.toString().padStart(3, '0')}"
			panels.emptyMessage("No ${label}_summed_classes.mrcs")
			return
		}
		panels.add(HelixMrcPanel(job.jobId, row.iteration, images))
	}
}


private data class HelixMrcImage(
	val caption: String,
	val kind: HelixReprojectionKind,
	val count: Int,
	val pixelWidth: Int,
	val pixelHeight: Int,
)


private class HelixMrcPanel(
	private val jobId: String,
	private val iteration: Int,
	private val images: List<HelixMrcImage>,
) : SizedPanel("Summed classes and reprojections", Storage.helixMrcPanelSize, classes = setOf("helix-mrc-panel")) {

	private val imageElems = ArrayList<Triple<HelixMrcImage, Int, Image>>()
	private val figures = ArrayList<Pair<HelixMrcImage, Div>>()

	/**
	 * Card width fits both images side by side.
	 * The image list does not exist yet while [SizedPanel] is constructed, so the
	 * shape is stored separately and applied once the panel exists.
	 */
	override fun panelWidthPx(): Int {
		val slots = shapes[this] ?: return super.panelWidthPx()
		if (slots.isEmpty()) {
			return super.panelWidthPx()
		}
		val gaps = (slots.size - 1) * IMAGE_GAP
		return slots.sumOf { columnWidth(it.first, it.second) } + gaps + PANEL_PADDING
	}

	init {
		shapes[this] = images.map { it.pixelWidth to it.pixelHeight }
		div(classes = setOf("helix-mrc-row")) {
			for (image in this@HelixMrcPanel.images) {
				val figure = div(classes = setOf("helix-mrc-figure")) {
					width = this@HelixMrcPanel.columnWidth(image.pixelWidth, image.pixelHeight).px
					div(image.caption, classes = setOf("helix-mrc-caption"))
					for (index in 0 until image.count) {
						val elem = Image(this@HelixMrcPanel.url(image, this@HelixMrcPanel.size, index))
						this@HelixMrcPanel.imageElems.add(Triple(image, index, elem))
						add(elem)
					}
				}
				this@HelixMrcPanel.figures.add(image to figure)
			}
		}
		onResize = { newSize ->
			Storage.helixMrcPanelSize = newSize
			for ((image, figure) in figures) {
				figure.width = columnWidth(image.pixelWidth, image.pixelHeight).px
			}
			for ((image, index, elem) in imageElems) {
				elem.src = url(image, newSize, index)
			}
		}
		updateSize()
	}

	private fun columnWidth(pixelWidth: Int, pixelHeight: Int): Int =
		fittedWidth(pixelWidth, pixelHeight)

	private fun fittedWidth(pixelWidth: Int, pixelHeight: Int): Int {
		val longEdge = size.approxWidth
		if (pixelWidth <= 0 || pixelHeight <= 0) {
			return longEdge
		}
		return if (pixelWidth >= pixelHeight) {
			longEdge
		} else {
			(longEdge.toDouble() * pixelWidth / pixelHeight).toInt().coerceAtLeast(1)
		}
	}

	private fun url(image: HelixMrcImage, size: ImageSize, index: Int): String =
		"/kv/jobs/$jobId/helixReprojections/$iteration/${image.kind.id}/$index/image/${size.id}"

	companion object {
		/** Horizontal padding on the panel body, matching the sized-panel content inset. */
		private const val PANEL_PADDING = 32
		private const val IMAGE_GAP = 16

		/** Survives the superclass constructor, which runs before [images] exists. */
		private val shapes = HashMap<HelixMrcPanel, List<Pair<Int, Int>>>()
	}
}
