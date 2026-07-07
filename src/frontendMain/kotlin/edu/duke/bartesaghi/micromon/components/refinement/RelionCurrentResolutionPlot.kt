package edu.duke.bartesaghi.micromon.components.refinement

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.SizedPanel
import edu.duke.bartesaghi.micromon.components.purgeAll
import edu.duke.bartesaghi.micromon.services.ImageSize
import edu.duke.bartesaghi.micromon.services.RelionResolutionHistory
import io.kvision.html.Div
import js.plotly.plot
import kotlinext.js.jsObject
import io.kvision.html.div
import js.plotly.PlotData
import js.plotly.TitleFormat
import js.plotly.Plot
import kotlin.math.ceil


open class RelionCurrentResolutionPlot : SizedPanel("Resolution", Storage.FSCPlotSize) {

	var data: RelionResolutionHistory? = null
	var currentIteration: Int? = null

	private val container = Div()
	private val plots = mutableListOf<Plot>()

	init {
		div {
			div("Current resolution from Relion logs")
			add(this@RelionCurrentResolutionPlot.container)
		}

		onResize = { newSize: ImageSize ->
			Storage.FSCPlotSize = newSize
			update()
		}

		update()
	}

	fun update() {
		plots.purgeAll()
		container.removeAll()

		val history = data
		if (history == null || history.iterations.isEmpty()) {
			container.emptyMessage("No resolution data to show")
			return
		}

		val xValues = history.iterations.map { it.toDouble() }.toDoubleArray()
		val yValues = history.resolutions.toDoubleArray()
		val colors = Palette.colors
		val pointCount = history.iterations.size
		val showMarkers = pointCount <= 20

		val traces = mutableListOf<PlotData>()

		traces.add(
			jsObject {
				x = xValues
				y = yValues
				mode = if (showMarkers) "lines+markers" else "lines"
				name = "CurrentResolution"
				line = jsObject {
					color = colors[0]
					width = 2.0
				}
				if (showMarkers) {
					marker = jsObject {
						size = 6.0
					}
				}
			}
		)

		currentIteration?.let { iteration ->
			val index = history.iterations.indexOf(iteration)
			if (index >= 0) {
				traces.add(
					jsObject {
						x = doubleArrayOf(xValues[index])
						y = doubleArrayOf(yValues[index])
						mode = "markers"
						name = "Selected iteration"
						marker = jsObject {
							color = colors[1 % colors.size]
							size = 10.0
							symbol = "circle-open"
							line = jsObject {
								width = 2.0
							}
						}
					}
				)
			}
		}

		plots.add(
			container.plot(
				*traces.toTypedArray(),
				layout = jsObject {
					width = plotWidth
					height = defaultPlotHeight()
					xaxis = jsObject {
						title = jsObject<TitleFormat> {
							text = "Iteration"
							standoff = 0
						}
						range = arrayOf(
							history.iterations.first() - 0.5,
							history.iterations.last() + 0.5
						)
						tickmode = "array"
						tickvals = iterationAxisTickValues(
							history.iterations,
							currentIteration,
							plotWidth
						).toTypedArray()
					}
					yaxis = jsObject {
						title = jsObject<TitleFormat> {
							text = "Resolution (Å)"
						}
						automargin = true
						autorange = "reversed"
					}
					showlegend = true
					legend = jsObject {
						orientation = "h"
						y = -0.2
					}
					margin = jsObject {
						l = 50
						r = 10
						b = 50
						t = 10
					}
				},
				config = jsObject {
					responsive = true
				}
			)
		)
	}
}

private fun iterationAxisTickValues(
	iterations: List<Int>,
	currentIteration: Int?,
	plotWidth: Int
): List<Double> {
	val min = iterations.first()
	val max = iterations.last()
	if (min == max) {
		return listOf(min.toDouble())
	}

	// Aim for roughly one tick label every 60px of plot width.
	val targetTickCount = (plotWidth / 60).coerceIn(4, 12)
	val range = max - min
	val step = niceTickStep(range.toDouble() / (targetTickCount - 1))

	val ticks = linkedSetOf(min, max)
	currentIteration?.let { ticks.add(it) }

	var tick = (ceil(min.toDouble() / step) * step).toInt()
	while (tick <= max) {
		ticks.add(tick)
		tick += step
	}

	return ticks.sorted().map { it.toDouble() }
}

private fun niceTickStep(rawStep: Double): Int {
	if (rawStep <= 1) {
		return 1
	}
	val candidates = intArrayOf(1, 2, 5, 10, 20, 25, 50, 100, 200, 250, 500, 1000)
	return candidates.firstOrNull { it >= rawStep } ?: candidates.last()
}
