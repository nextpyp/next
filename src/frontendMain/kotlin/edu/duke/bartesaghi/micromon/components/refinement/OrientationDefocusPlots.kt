package edu.duke.bartesaghi.micromon.components.refinement

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.FileDownloadBadge
import edu.duke.bartesaghi.micromon.components.SizedPanel
import edu.duke.bartesaghi.micromon.components.purgeAll
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.Span
import io.kvision.html.div
import js.ResizeObserver
import js.getHTMLElement
import js.plotly.Plot
import js.plotly.Plots
import js.plotly.plot
import kotlinext.js.jsObject
import kotlinx.browser.window


open class OrientationDefocusPlots : SizedPanel("Orientation/Defocus Distribution", Storage.PRHistogramSize) {

	data class Data(
		val job: JobData,
		val reconstruction: ReconstructionData,
		val plotData: ReconstructionPlotsData
	)
	var data: Data? = null

	private val container = div(classes = setOf("reconstruction-pr-hist"))
	private val plotCaption = Span()
	private val bildLink = FileDownloadBadge(".bild file")
	private val plots = mutableListOf<Plot>()
	private var resizeObserver: ResizeObserver? = null
	/** True when the last update skipped plotting because the host had no width. */
	private var awaitingVisibleLayout = false
	private var updateScheduled = false

	init {

		// layout the UI
		div {
			div(classes = setOf("reconstruction-odplots-detail")) {
				add(this@OrientationDefocusPlots.plotCaption)
				div(classes = setOf("spacer"))
				add(this@OrientationDefocusPlots.bildLink)
			}
			add(this@OrientationDefocusPlots.container)
		}

		onResize = { newSize: ImageSize ->

			// save the selection in storage
			Storage.PRHistogramSize = newSize

			update()
		}

		// Host element exists only after Snabbdom insert — attach the observer then.
		addAfterInsertHook {
			installVisibilityRefit()
			if (awaitingVisibleLayout || (data != null && plots.isEmpty())) {
				scheduleUpdate()
			}
		}

		update()
	}

	/**
	 * Plotly sizes itself from the current container. When this panel is first built
	 * inside a lazy/hidden tab the container width can be 0, which leaves the two
	 * heatmaps stacked in a narrow column until a full page refresh. Re-run the
	 * layout once we have a real width.
	 */
	private fun installVisibilityRefit() {
		val host = getHTMLElement() ?: return
		resizeObserver?.disconnect()
		resizeObserver = ResizeObserver { entries ->
			val width = entries.firstOrNull()?.contentRect?.width ?: return@ResizeObserver
			if (width <= 0.0) {
				awaitingVisibleLayout = true
				return@ResizeObserver
			}
			if (awaitingVisibleLayout) {
				awaitingVisibleLayout = false
				scheduleUpdate()
			}
		}.also { it.observe(host) }
	}

	private fun scheduleUpdate() {
		if (updateScheduled) return
		updateScheduled = true
		window.requestAnimationFrame {
			updateScheduled = false
			update()
		}
	}

	fun update() {

		plotCaption.content = ""
		bildLink.showEmpty()
		plots.purgeAll()
		container.removeAll()

		val data = data
			?: run {
				container.emptyMessage("No data to show")
				return
			}

		val particlesUsed = data.plotData.metadata.particlesUsed.toInt().formatWithDigitGroupsSeparator()
		val particlesTotal = data.plotData.metadata.particlesTotal.toInt().formatWithDigitGroupsSeparator()
		plotCaption.content = "$particlesUsed from $particlesTotal projections"

		// set the bild link
		bildLink.url = "kv/reconstructions/${data.job.jobId}/${data.reconstruction.classNum}/${data.reconstruction.iteration}/bild"
		bildLink.filename = "${data.job.jobId}_${data.reconstruction.classNum}_${data.reconstruction.iteration}.bild"
		bildLink.loader = { Services.integratedRefinement.getBildData(data.job.jobId, data.reconstruction.id) }
		bildLink.load()

		val hostWidth = getHTMLElement()?.clientWidth ?: 0
		if (hostWidth <= 0) {
			// Defer Plotly until the panel is laid out with a real width.
			awaitingVisibleLayout = true
			return
		}

		val plotHeight = when (size) {
			ImageSize.Small -> 150
			ImageSize.Medium -> 240
			ImageSize.Large -> 480
			ImageSize.XLarge -> 600
		}
		val subplotWidth = plotWidth / 2

		fun addHeatmap(title: String, zValues: Array<Array<Double>>) {
			plots.add(container.plot(

				jsObject {
					z = zValues
					type = "heatmap"
					colorscale = "Rainbow"
					colorbar = jsObject {
						thickness = 15
					}
				},

				layout = jsObject {
					showlegend = false
					this.title = title
					titlefont = jsObject {
						size = 14
					}

					width = subplotWidth
					height = plotHeight
					autosize = false

					margin = jsObject {
						l = 60
						r = 10
						b = 45
						t = 40
					}

					xaxis = jsObject {
						this.title = if (size != ImageSize.Small) "Defocus Group" else ""
						titlefont = jsObject {
							size = 12
						}
					}

					yaxis = jsObject {
						scaleanchor = "x"
						this.title = if (size != ImageSize.Small) "Orientation Group" else ""
						titlefont = jsObject {
							size = 12
						}
					}
				},
				config = jsObject {
					// We size explicitly from the SizedPanel; responsive reflows against a
					// still-zero container are what stack these plots incorrectly.
					responsive = false
				}
			))
		}

		addHeatmap(
			"Particle Counts",
			data.plotData.plots.defRotHistogram.map { it.toTypedArray() }.toTypedArray()
		)
		addHeatmap(
			"Mean Score",
			data.plotData.plots.defRotScores.map { it.toTypedArray() }.toTypedArray()
		)

		// Ensure Plotly finishes layout against the live grid geometry.
		window.requestAnimationFrame {
			plots.forEach { plot ->
				try {
					Plots.resize(plot.elem)
				} catch (_: Throwable) {
					// ignore resize races while the node is being replaced
				}
			}
		}
	}
}
