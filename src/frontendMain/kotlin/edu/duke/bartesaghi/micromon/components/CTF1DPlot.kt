package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.html.span
import js.plotly.Plot
import js.plotly.plot
import kotlinext.js.jsObject
import kotlin.math.abs


open class CTF1DPlot(
	val loader: suspend () -> AvgRotData?,
	val titler: () -> String
) : SizedPanel("1D CTF Profile", Storage.avgRotSize) {

	private var avgrot: AvgRotData? = null
	private val container = div().apply {
		setStyle("width", "100%")
		setStyle("max-width", "100%")
		setStyle("overflow", "hidden")
	}
	private val header = Div()
	private val plotBody = Div(classes = setOf("plot-body"))
	private var plot: Plot? = null

	init {
		container.add(header)
		container.add(plotBody)
		refreshHeader()
		plotBody.pinPlotMinHeight(defaultPlotHeight())

		onResize = { newSize: ImageSize ->

			// save the selection in storage
			Storage.avgRotSize = newSize

			plotBody.pinPlotMinHeight(defaultPlotHeight())
			replot()
		}
	}

	fun loadData() {

		AppScope.launch {

			plot?.purge()
			plot = null
			plotBody.removeAll()
			plotBody.loading("Loading…")
			try {
				setData(delayAtLeast(100) {
					loader()
				})
			} catch (t: Throwable) {
				plot?.purge()
				plot = null
				plotBody.removeAll()
				plotBody.errorMessage(t)
			}
		}
	}

	fun setData(avgrot: AvgRotData?) {
		this.avgrot = avgrot
		replot()
	}

	private fun refreshHeader() {
		header.removeAll()
		header.span(titler())
	}

	private fun replot() {

		plot?.purge()
		plot = null
		plotBody.removeAll()
		refreshHeader()

		val avgrot = avgrot
		if (avgrot == null) {
			plotBody.div("(No CTF data)", classes = setOf("empty"))
			return
		}

		// find the index of the min res (or the closest sample to it)
		val minFreq = 1.0/avgrot.minRes
		val iMinRes = avgrot.spatialFreq
			.withIndex()
			.minByOrNull { (_, res) -> abs(res - minFreq) }
			?.index
			?: 0

		val count = avgrot.spatialFreq.size
		val spatialFreq = avgrot.spatialFreq.subList(iMinRes, count).toTypedArray()

		plot = plotBody.plot(
			jsObject {
				x = spatialFreq
				y = avgrot.avgRot.subList(iMinRes, count).toTypedArray()
				mode = "lines"
				name = "Radial average"
				line = jsObject {
					color = Palette.red
				}
			},
			jsObject {
				x = spatialFreq
				y = avgrot.ctfFit.subList(iMinRes, count).toTypedArray()
				mode = "lines"
				name = "Estimated CTF"
				line = jsObject {
					color = Palette.green
				}
			},
			jsObject {
				x = spatialFreq
				y = avgrot.crossCorrelation.subList(iMinRes, count).toTypedArray()
				mode = "lines"
				name = "Quality Fit"
				line = jsObject {
					color = Palette.blue
				}
			},

			layout = jsObject {
				autosize = false
				width = plotWidth
				height = defaultPlotHeight()
				yaxis = jsObject {
					range = arrayOf(0.0, 1.2)
				}
				showlegend = true
				legend = jsObject {
					orientation = "h"
				}
				margin = jsObject {
					l = 30
					r = 10
					b = 10
					t = 10
				}
			},
			config = jsObject {
				responsive = false
			}
		)
	}
}


class Micrograph1DPlot(
	val job: JobData,
	val micrograph: MicrographMetadata
) : CTF1DPlot(
	loader = {
		Services.jobs.getAvgRot(job.jobId, micrograph.id)
			.firstOrNull()
	},
	titler = {
		"Estimated Resolution ${micrograph.cccc.toFixed(2)} A"
	}
)


class TiltSeries1DPlot(
	val job: JobData,
	val tiltSeries: TiltSeriesData
) : CTF1DPlot(
	loader = {
		Services.jobs.getAvgRot(job.jobId, tiltSeries.id)
			.firstOrNull()
	},
	titler = {
		"Estimated Resolution ${tiltSeries.cccc.toFixed(2)} A"
	}
)


class SessionMicrograph1DPlot(
	session: SessionData,
	val micrograph: MicrographMetadata
) : CTF1DPlot(
	loader = {
		Services.sessions.getAvgRot(session.sessionId, micrograph.id)
			.firstOrNull()
	},
	titler = {
		"Estimated Resolution ${micrograph.cccc.toFixed(2)} A"
	}
)


class SessionTiltSeries1DPlot(
	session: SessionData,
	val tiltSeries: TiltSeriesData
) : CTF1DPlot(
	loader = {
		Services.sessions.getAvgRot(session.sessionId, tiltSeries.id)
			.firstOrNull()
	},
	titler = {
		"Estimated Resolution ${tiltSeries.cccc.toFixed(2)} A"
	}
)
