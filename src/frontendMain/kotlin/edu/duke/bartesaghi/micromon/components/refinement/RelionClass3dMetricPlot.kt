package edu.duke.bartesaghi.micromon.components.refinement

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.Palette
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.components.SizedPanel
import edu.duke.bartesaghi.micromon.components.purgeAll
import edu.duke.bartesaghi.micromon.emptyMessage
import edu.duke.bartesaghi.micromon.services.ImageSize
import edu.duke.bartesaghi.micromon.services.RelionClass3dIterationPoint
import io.kvision.html.div
import io.kvision.html.span
import js.plotly.LegendClickEvent
import js.plotly.Plot
import js.plotly.PlotData
import js.plotly.TitleFormat
import js.plotly.plot
import kotlinext.js.jsObject
import kotlinx.coroutines.delay


/**
 * Class3D curves read from `run_it*_model.star`.
 * Resolution is Relion's spectral-SNR estimate. Particle counts are the soft class distribution.
 */
enum class RelionClass3dPlotKind {
	Resolution,
	Particles,
	Confidence,
	AngularAccuracy
}


class RelionClass3dMetricPlot(
	val kind: RelionClass3dPlotKind,
	initialSize: ImageSize?
) : SizedPanel(kind.panelTitle(), initialSize) {

	var history: List<RelionClass3dIterationPoint> = emptyList()

	/** Classes drawn in full. Others stay in the legend. Null shows every class. */
	var selectedClasses: List<Int>? = null

	var currentIteration: Int? = null

	var onClassClick: (classNum: Int) -> Unit = {}
	var onClassDoubleClick: (classNum: Int) -> Unit = {}

	private val container = div()
	private val plots = mutableListOf<Plot>()
	private val traceClassNums = mutableListOf<Int>()

	init {
		onResize = {
			when (kind) {
				RelionClass3dPlotKind.Resolution -> Storage.ClassFSCPlotSize = it
				RelionClass3dPlotKind.Particles -> Storage.ClassOccPlotSize = it
				RelionClass3dPlotKind.Confidence -> Storage.Class3dPmaxPlotSize = it
				RelionClass3dPlotKind.AngularAccuracy -> Storage.Class3dAccuracyPlotSize = it
			}
			update()
		}
		update()
	}

	fun update() {
		plots.purgeAll()
		container.removeAll()
		traceClassNums.clear()

		container.div {
			span(this@RelionClass3dMetricPlot.kind.caption())
		}

		val history = history
		if (history.isEmpty() || history.all { it.classes.isEmpty() }) {
			container.emptyMessage("No Class3D metrics yet. Relion writes these as each iteration finishes.")
			return
		}

		val colors = Palette.colors
		val traces = mutableListOf<PlotData>()
		when (kind) {
			RelionClass3dPlotKind.Resolution -> resolutionTrace(history)?.let { traces.add(it) }
			RelionClass3dPlotKind.Confidence -> confidenceTrace(history)?.let { traces.add(it) }
			else -> {
				val classNums = history.flatMap { point -> point.classes.map { it.classNum } }.distinct().sorted()
				classNums.forEachIndexed { index, classNum ->
					val trace = classTrace(history, classNum, colors[index % colors.size])
					if (trace != null) {
						traceClassNums.add(classNum)
						traces.add(trace)
					}
				}
			}
		}
		if (traces.isEmpty()) {
			container.emptyMessage("No Class3D metrics yet. Relion writes these as each iteration finishes.")
			return
		}

		val iterations = history.map { it.iteration }
		val yTitle = kind.yAxisTitle(history)
		val showLegend = kind == RelionClass3dPlotKind.Particles
			|| kind == RelionClass3dPlotKind.AngularAccuracy
		val plot = container.plot(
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
						iterations.first() - 0.5,
						iterations.last() + 0.5
					)
				}
				yaxis = jsObject {
					title = jsObject<TitleFormat> {
						text = yTitle
					}
					automargin = true
					val plotKind = this@RelionClass3dMetricPlot.kind
					if (plotKind == RelionClass3dPlotKind.Resolution) {
						autorange = "reversed"
					}
					if (plotKind == RelionClass3dPlotKind.Particles || plotKind == RelionClass3dPlotKind.AngularAccuracy) {
						rangemode = "tozero"
					}
					if (plotKind == RelionClass3dPlotKind.Confidence) {
						range = arrayOf(0, 1)
					}
				}
				showlegend = showLegend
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
				currentIteration?.let { iteration ->
					shapes = arrayOf(
						jsObject {
							type = "line"
							xref = "x"
							yref = "paper"
							x0 = iteration
							x1 = iteration
							y0 = 0
							y1 = 1
							line = jsObject {
								color = "#888888"
								width = 1
								dash = "dot"
							}
						}
					)
				}
			},
			config = jsObject {
				responsive = true
			}
		)
		plots.add(plot)

		if (kind != RelionClass3dPlotKind.Particles && kind != RelionClass3dPlotKind.AngularAccuracy) {
			return
		}

		var wasDoubleClick = false
		plot.elem.on("plotly_legendclick") { event: LegendClickEvent ->
			wasDoubleClick = false
			val classNum = traceClassNums.getOrNull(event.curveNumber.toInt()) ?: return@on
			AppScope.launch {
				delay(300)
				if (!wasDoubleClick) {
					onClassClick(classNum)
				}
			}
		}
		plot.elem.on("plotly_legenddoubleclick") { event: LegendClickEvent ->
			val classNum = traceClassNums.getOrNull(event.curveNumber.toInt()) ?: return@on
			AppScope.launch {
				wasDoubleClick = true
				onClassDoubleClick(classNum)
			}
		}
	}

	private fun classTrace(
		history: List<RelionClass3dIterationPoint>,
		classNum: Int,
		color: String
	): PlotData? {
		val xs = mutableListOf<Double>()
		val ys = mutableListOf<Double>()
		for (point in history) {
			val row = point.classes.find { it.classNum == classNum } ?: continue
			val y = when (kind) {
				RelionClass3dPlotKind.Particles -> particleY(history, row.particleCount, row.particleFraction)
				RelionClass3dPlotKind.AngularAccuracy -> row.accuracyRotations
				else -> null
			} ?: continue
			xs.add(point.iteration.toDouble())
			ys.add(y)
		}
		if (xs.isEmpty()) {
			return null
		}
		val visible = selectedClasses?.let { classNum in it } ?: true
		return jsObject {
			x = xs.toTypedArray()
			y = ys.toTypedArray()
			mode = "lines+markers"
			name = "Class $classNum"
			line = jsObject {
				this.color = color
				width = 1.5
			}
			marker = jsObject {
				size = 6.0
			}
			this.visible = if (visible) true else "legendonly"
		}
	}

	/** Relion stores one `_rlnEstimatedResolution` per iteration and copies it onto every class. */
	private fun resolutionTrace(history: List<RelionClass3dIterationPoint>): PlotData? {
		val points = history.mapNotNull { point ->
			point.classes.firstNotNullOfOrNull { it.resolutionAngstrom }
				?.let { point.iteration.toDouble() to it }
		}
		if (points.isEmpty()) {
			return null
		}
		return jsObject {
			x = points.map { it.first }.toTypedArray()
			y = points.map { it.second }.toTypedArray()
			mode = "lines+markers"
			name = "Estimated resolution"
			line = jsObject {
				color = Palette.colors[0]
				width = 2.0
			}
			marker = jsObject {
				size = 6.0
			}
		}
	}

	private fun confidenceTrace(history: List<RelionClass3dIterationPoint>): PlotData? {
		val points = history.mapNotNull { point ->
			point.averagePmax?.let { point.iteration.toDouble() to it }
		}
		if (points.isEmpty()) {
			return null
		}
		return jsObject {
			x = points.map { it.first }.toTypedArray()
			y = points.map { it.second }.toTypedArray()
			mode = "lines+markers"
			name = "Average Pmax"
			line = jsObject {
				color = Palette.colors[0]
				width = 2.0
			}
			marker = jsObject {
				size = 6.0
			}
		}
	}

	private fun particleY(
		history: List<RelionClass3dIterationPoint>,
		count: Int,
		fraction: Double
	): Double? {
		val haveCounts = history.any { point -> point.classes.any { it.particleCount > 0 } }
		return if (haveCounts) count.toDouble() else fraction * 100.0
	}
}


private fun RelionClass3dPlotKind.panelTitle(): String =
	when (this) {
		RelionClass3dPlotKind.Resolution -> "Resolution"
		RelionClass3dPlotKind.Particles -> "Particles per class"
		RelionClass3dPlotKind.Confidence -> "Assignment confidence"
		RelionClass3dPlotKind.AngularAccuracy -> "Angular accuracy"
	}

private fun RelionClass3dPlotKind.caption(): String =
	when (this) {
		RelionClass3dPlotKind.Resolution -> "One estimated resolution for the iteration"
		RelionClass3dPlotKind.Particles -> "Particles per class from the class distribution"
		RelionClass3dPlotKind.Confidence -> "One average for the iteration"
		RelionClass3dPlotKind.AngularAccuracy -> "Rotational accuracy reported for each class"
	}

private fun RelionClass3dPlotKind.yAxisTitle(history: List<RelionClass3dIterationPoint>): String =
	when (this) {
		RelionClass3dPlotKind.Resolution -> "Resolution (Å)"
		RelionClass3dPlotKind.Particles -> {
			val haveCounts = history.any { point -> point.classes.any { it.particleCount > 0 } }
			if (haveCounts) "Particles" else "Percent"
		}
		RelionClass3dPlotKind.Confidence -> "Average Pmax"
		RelionClass3dPlotKind.AngularAccuracy -> "Accuracy (°)"
	}
