package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.html.span
import js.plotly.Plot
import js.plotly.plot
import kotlinext.js.jsObject

open class MotionPlot(
	val loader: suspend () -> MotionData?,
	val titler: () -> String
) : SizedPanel("Motion Trajectory", Storage.motionSize, defaultToLarge = false) {


	private var motion: MotionData? = null
	private val container = div()
	private val header = Div()
	private val plotBody = Div(classes = setOf("plot-body"))
	private var plot: Plot? = null

	private fun motionPlotHeight(): Int = size.approxWidth - 60

	init {

		container.add(header)
		container.add(plotBody)
		refreshHeader()
		plotBody.pinPlotMinHeight(motionPlotHeight())

		onResize = { newSize: ImageSize ->

			// save the selection in storage
			Storage.motionSize = newSize

			plotBody.pinPlotMinHeight(motionPlotHeight())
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

	fun setData(motion: MotionData?) {
		this.motion = motion
		replot()
	}

	private fun refreshHeader() {
		header.removeAll()
		header.span(titler())
	}

	fun replot() {

		plot?.purge()
		plot = null
		plotBody.removeAll()
		refreshHeader()

		val motion = motion
		if (motion == null) {
			plotBody.div("(No motion data)", classes = setOf("empty"))
			return
		}

		plot = plotBody.plot(
			jsObject {
				x = motion.x.toTypedArray()
				y = motion.y.toTypedArray()
				type = "scatter"
				mode = "lines+markers"
				marker = jsObject {
					color = IntArray(motion.x.size) { it }
				}
			},

			layout = jsObject {
				autosize = false
				width = plotWidth
				height = motionPlotHeight()
				showlegend = false
				margin = jsObject {
					l = 30
					r = 10
					b = 30
					t = 10
				}
				yaxis = jsObject {
					scaleanchor = "x"
				}
			},
			config = jsObject {
				responsive = false
			}
		)
	}
}


class MicrographMotionPlot(
	val job: JobData,
	val micrograph: MicrographMetadata
) : MotionPlot(
	loader = {
		Services.jobs.getMotion(job.jobId, micrograph.id)
			.firstOrNull()
	},
	titler = {
		"Average drift ${micrograph.averageMotion.toFixed(2)} pixels"
	}
)


class TiltSeriesMotionPlot(
	val job: JobData,
	val tiltSeries: TiltSeriesData
) : MotionPlot(
	loader = {
		Services.jobs.getMotion(job.jobId, tiltSeries.id)
			.firstOrNull()
	},
	titler = {
		"Average drift ${tiltSeries.averageMotion.toFixed(2)} pixels"
	}
)

class SessionMicrographMotionPlot(
	session: SessionData,
	val micrograph: MicrographMetadata
) : MotionPlot(
	loader = {
		Services.sessions.getMotion(session.sessionId, micrograph.id)
			.firstOrNull()
	},
	titler = {
		"Average drift ${micrograph.averageMotion.toFixed(2)} pixels"
	}
)

class SessionTiltSeriesMotionPlot(
	session: SessionData,
	val tiltSeries: TiltSeriesData
) : MotionPlot(
	loader = {
		Services.sessions.getMotion(session.sessionId, tiltSeries.id)
			.firstOrNull()
	},
	titler = {
		"Average drift ${tiltSeries.averageMotion.toFixed(2)} pixels"
	}
)
