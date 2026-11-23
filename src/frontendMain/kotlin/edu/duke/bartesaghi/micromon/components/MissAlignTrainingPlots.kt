package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Container
import io.kvision.html.*
import js.plotly.*
import kotlinext.js.jsObject


/**
 * Training curves for a MissAlign (train) block. pyp sends them to the website
 * every few minutes while training runs; the block view gets them over its
 * websocket and passes them to [setMetrics].
 *
 * miss-alignment trains one network per iteration (anchoring, global, local 3x3),
 * each for up to `max_epochs_per_iteration` epochs with early stopping, then uses it
 * to re-align the training tilt-series before the next iteration. So the curves are
 * drawn as consecutive segments, one per iteration, on a shared epoch axis.
 */
class MissAlignTrainingPlots(
	val loader: suspend () -> MissAlignTrainingMetrics?
) : Div(classes = setOf("missalign-training")) {

	private var metrics: MissAlignTrainingMetrics? = null
	/** true once the websocket delivered metrics, which are newer than any fetch */
	private var pushed = false
	private val summary = Div(classes = setOf("missalign-training-summary"))
	private val panelsElem = Div(classes = setOf("missalign-training-panels"))
	private val tableElem = Div()
	private val plots = mutableListOf<Plot>()
	private val panels = mutableListOf<SizedPanel>()

	init {
		div(classes = setOf("missalign-training-toolbar")) {
			add(this@MissAlignTrainingPlots.summary)
		}
		add(panelsElem)
		add(tableElem)
	}

	fun close() {
		plots.purgeAll()
	}

	/** Initial fetch from the database; later updates arrive through [setMetrics]. */
	fun load() {
		AppScope.launch {
			if (metrics == null) {
				panelsElem.removeAll()
				panelsElem.loading("Loading training metrics ...")
			}
			try {
				val fetched = loader()
				if (!pushed) {
					metrics = fetched
					renderMetrics()
				}
			} catch (t: Throwable) {
				if (!pushed) {
					plots.purgeAll()
					panelsElem.removeAll()
					panelsElem.errorMessage(t)
				}
			}
		}
	}

	fun setMetrics(metrics: MissAlignTrainingMetrics) {
		pushed = true
		if (metrics != this.metrics) {
			this.metrics = metrics
			renderMetrics()
		}
	}

	private fun renderMetrics() {

		plots.purgeAll()
		panels.clear()
		panelsElem.removeAll()
		tableElem.removeAll()
		summary.removeAll()

		val metrics = metrics
		val trained = metrics?.iterations?.filter { it.epochs.isNotEmpty() } ?: emptyList()
		if (metrics == null || metrics.iterations.isEmpty()) {
			summary.span("No training metrics yet")
			panelsElem.emptyMessage("Training curves appear here after the first training epoch finishes.")
			return
		}

		// summary line
		val last = trained.lastOrNull()
		val total = metrics.totalIterations
		summary.span(buildString {
			if (last != null) {
				append("Iteration ${last.iteration}")
				if (total != null) append(" of $total")
				append(" (${last.label}), epoch ${last.epochs.last()}")
				last.trainLoss.lastOrNull { it != null }?.let { append(", loss ${it.toFixed(4)}") }
			} else {
				append("Waiting for the first training epoch")
			}
		})

		val segments = Segments(trained)

		if (trained.isNotEmpty()) {
			addPanel("Training loss") { panel ->
				segments.plot(panel, "Loss", listOf(
					Curve("Total loss", Palette.red) { it.trainLoss },
					Curve("Triplet loss", Palette.blue) { it.tripletLoss },
					Curve("Precision regularization", Palette.green) { it.precisionReg }
				))
			}
			addPanel("Network score") { panel ->
				segments.plot(panel, "Mean score", listOf(
					Curve("Aligned patches", Palette.blue) { it.scoreAligned },
					Curve("Misaligned patches", Palette.orange) { it.scoreMisaligned },
					Curve("Separation (misaligned - aligned)", Palette.purple, dash = "dot") { iteration ->
						iteration.scoreMisaligned.zip(iteration.scoreAligned) { mis, ali ->
							if (mis != null && ali != null) mis - ali else null
						}
					}
				))
			}
			addPanel("Precision and learning rate") { panel ->
				segments.plot(panel, "Mean precision", listOf(
					Curve("Mean precision", Palette.teal) { it.meanPrecision },
					Curve("Learning rate", Palette.gray, dash = "dash", secondaryAxis = true) { it.learningRate }
				), secondaryTitle = "Learning rate")
			}
		}

		val aligned = metrics.iterations.filter { it.tiltSeries.isNotEmpty() }
		if (aligned.isNotEmpty()) {
			addPanel("Alignment loss decrease") { panel ->
				alignmentPlot(panel, aligned)
			}
		}

		iterationTable(tableElem, metrics.iterations)
	}

	private fun addPanel(title: String, draw: (SizedPanel) -> Unit) {
		val panel = SizedPanel(title, Storage.tomographyMissAlignTrainResultsSize)
		panels.add(panel)
		panelsElem.add(panel)
		panel.onResize = { newSize: ImageSize ->
			Storage.tomographyMissAlignTrainResultsSize = newSize
			// keep every panel the same size
			for (other in panels) {
				if (other !== panel && other.size != newSize) {
					other.size = newSize
				}
			}
			redraw(panel, draw)
		}
		redraw(panel, draw)
	}

	private fun redraw(panel: SizedPanel, draw: (SizedPanel) -> Unit) {
		panel.getChildren()
			.filterIsInstance<Plot>()
			.forEach { plot ->
				plot.purge()
				plots.remove(plot)
				panel.remove(plot)
			}
		draw(panel)
	}

	private class Curve(
		val name: String,
		val color: String,
		val dash: String = "solid",
		val secondaryAxis: Boolean = false,
		val values: (MissAlignTrainingIteration) -> List<Double?>
	)

	/** Lays the iterations end to end on one epoch axis. */
	private inner class Segments(val iterations: List<MissAlignTrainingIteration>) {

		val offsets: List<Int> = iterations.runningFold(0) { acc, it -> acc + it.epochs.size }

		fun xs(index: Int): Array<Any?> =
			iterations[index].epochs.indices.map { (offsets[index] + it + 1) as Any? }.toTypedArray()

		fun hover(index: Int): Array<String> {
			val iteration = iterations[index]
			return iteration.epochs.map { "Iteration ${iteration.iteration} (${iteration.label})<br>epoch $it" }.toTypedArray()
		}

		fun plot(panel: SizedPanel, yTitle: String, curves: List<Curve>, secondaryTitle: String? = null) {

			val traces = mutableListOf<PlotData>()
			for (curve in curves) {
				iterations.forEachIndexed { index, iteration ->
					traces.add(jsObject {
						x = xs(index)
						y = curve.values(iteration).map { it as Any? }.toTypedArray()
						text = hover(index)
						hovertemplate = "%{text}<br>%{y:.4g}"
						type = "scatter"
						mode = if (iteration.epochs.size <= 3) "lines+markers" else "lines"
						name = curve.name
						legendgroup = curve.name
						// one legend entry per curve, not per iteration
						showlegend = index == 0
						connectgaps = false
						line = jsObject {
							color = curve.color
							width = 2.0
							dash = curve.dash
						}
						if (curve.secondaryAxis) {
							yaxis = "y2"
						}
					})
				}
			}

			val totalEpochs = offsets.last()
			plots.add(panel.plot(
				*traces.toTypedArray(),
				layout = jsObject {
					width = panel.plotWidth
					height = panel.defaultPlotHeight() + 60
					xaxis = jsObject {
						title = jsObject<TitleFormat> {
							text = "Epoch (all iterations)"
							standoff = 0
						}
						range = arrayOf(0.5, totalEpochs + 0.5)
					}
					yaxis = jsObject {
						title = jsObject<TitleFormat> { text = yTitle }
						automargin = true
					}
					if (secondaryTitle != null) {
						yaxis2 = jsObject {
							title = jsObject<TitleFormat> { text = secondaryTitle }
							overlaying = "y"
							side = "right"
							automargin = true
							type = "log"
						}
					}
					shapes = iterationBoundaries()
					annotations = iterationLabels()
					showlegend = true
					legend = jsObject {
						orientation = "h"
						y = -0.3
					}
					margin = jsObject {
						l = 50
						r = if (secondaryTitle != null) 50 else 10
						b = 50
						t = 24
					}
				},
				config = jsObject {
					responsive = true
				}
			))
		}

		private fun iterationBoundaries(): Array<Shape> =
			offsets.drop(1).dropLast(1).map { boundary ->
				jsObject<Shape> {
					type = "line"
					xref = "x"
					yref = "paper"
					x0 = boundary + 0.5
					x1 = boundary + 0.5
					y0 = 0
					y1 = 1
					line = jsObject {
						color = Palette.lightgray
						width = 1
						dash = "dot"
					}
				}
			}.toTypedArray()

		private fun iterationLabels(): Array<Annotations> =
			iterations.mapIndexed { index, iteration ->
				jsObject<Annotations> {
					text = "${iteration.iteration}"
					showarrow = false
					xref = "x"
					x = offsets[index] + iteration.epochs.size/2.0 + 0.5
					asDynamic().yref = "paper"
					asDynamic().y = 1.0
					asDynamic().yanchor = "bottom"
					asDynamic().hovertext = "Iteration ${iteration.iteration}: ${iteration.label}"
				}
			}.toTypedArray()
	}

	private fun alignmentPlot(panel: SizedPanel, iterations: List<MissAlignTrainingIteration>) {

		val names = iterations.flatMap { iteration -> iteration.tiltSeries.map { it.name } }.distinct().sorted()
		val xLabels = iterations.map { "${it.iteration}" }.toTypedArray<Any?>()
		val traces = names.mapIndexed { index, tiltSeriesName ->
			jsObject<PlotData> {
				type = "bar"
				name = tiltSeriesName
				x = xLabels
				y = iterations.map { iteration ->
					iteration.tiltSeries.firstOrNull { it.name == tiltSeriesName }
						?.let { it.initialLoss - it.finalLoss } as Any?
				}.toTypedArray()
				text = iterations.map { it.label }.toTypedArray()
				hovertemplate = "$tiltSeriesName<br>iteration %{x} (%{text})<br>decrease %{y:.4f}<extra></extra>"
				marker = jsObject {
					color = Palette.colors[index % Palette.colors.size]
				}
			}
		}

		plots.add(panel.plot(
			*traces.toTypedArray(),
			layout = jsObject {
				width = panel.plotWidth
				height = panel.defaultPlotHeight() + 60
				barmode = "group"
				xaxis = jsObject {
					title = jsObject<TitleFormat> {
						text = "Iteration"
						standoff = 0
					}
					type = "category"
				}
				yaxis = jsObject {
					title = jsObject<TitleFormat> { text = "Loss decrease" }
					automargin = true
				}
				showlegend = true
				legend = jsObject {
					orientation = "h"
					y = -0.3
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
		))
		panel.div(
			"How much aligning the training tilt-series with each iteration's network lowered its alignment loss. "
				+ "Losses use a different network and binning in every iteration, so compare decreases, not absolute values.",
			classes = setOf("missalign-training-note")
		)
	}

	private fun iterationTable(elem: Container, iterations: List<MissAlignTrainingIteration>) {

		elem.div(classes = setOf("missalign-training-table")) {
			table(classes = setOf("missalign-loss")) {
				tr(classes = setOf("header")) {
					td("Iteration")
					td("Stage")
					td("Epochs")
					td("Loss (first → last)")
					td("Score separation")
					td("Mean precision")
					td("Mean alignment decrease")
				}
				for (iteration in iterations) {
					tr {
						td("${iteration.iteration}")
						td(iteration.label)
						td(if (iteration.epochs.isEmpty()) "-" else "${iteration.epochs.last()}")
						td(
							iteration.trainLoss.firstOrNull { it != null }?.let { first ->
								"${first.toFixed(4)} → ${iteration.trainLoss.last { it != null }!!.toFixed(4)}"
							} ?: "-"
						)
						td(
							iteration.scoreMisaligned.zip(iteration.scoreAligned)
								.lastOrNull { (mis, ali) -> mis != null && ali != null }
								?.let { (mis, ali) -> (mis!! - ali!!).toFixed(2) }
								?: "-"
						)
						td(iteration.meanPrecision.lastOrNull { it != null }?.toFixed(3) ?: "-")
						td(
							iteration.tiltSeries
								.takeIf { it.isNotEmpty() }
								?.let { series -> series.map { it.initialLoss - it.finalLoss }.average().toFixed(4) }
								?: "-"
						)
					}
				}
			}
		}
	}
}

