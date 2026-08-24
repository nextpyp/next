package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.median
import edu.duke.bartesaghi.micromon.services.PreprocessingData
import edu.duke.bartesaghi.micromon.toFixed
import io.kvision.core.Container
import io.kvision.html.Div
import io.kvision.html.div
import js.awaitHTMLElement
import js.plotly.*
import kotlinext.js.jsObject
import kotlinx.coroutines.delay
import kotlin.math.min
import kotlin.math.sqrt
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.html.*
import kotlinx.html.dom.create
import org.w3c.dom.events.Event


class PreprocessingPlots<T:PreprocessingData>(
	val data: List<T>,
	val goto: (List<T>, Int) -> Unit,
	val tooltipImageUrl: (T) -> String,
	/** When non-null (e.g. picking view live counts), used for the particles plot + tooltip instead of [PreprocessingData.numAutoParticles]. */
	val particlePlotValue: ((T) -> Double)? = null
) : Div(classes = setOf("preprocessing-plots")) {

	private fun datumParticleY(datum: T): Double =
		particlePlotValue?.invoke(datum) ?: datum.numAutoParticles.toDouble()

	companion object {
		private const val plotDefocusLabel = "Mean Defocus (A)"
		private const val plotResolutionLabel = "Estimated Resolution (A)"
		private const val plotAverageMotionLabel = "Average Motion (pixels)"
		private const val plotParticlesLabel = "Number of Particles"

		// Pin Plotly's render height to match the CSS container heights.
		// Without this, Plotly falls back to its ~450px default and overflows
		// into the chart below it (responsive stays on, so width/layout are unchanged).
		private const val topPlotHeight = 200
		private const val timeSeriesPlotHeight = 160
	}

	private var plotCtfDist = null as Plot?
	private var plotResolutionDist = null as Plot?
	private var plotDf1vsDf2 = null as Plot?
	private var plotAstigmatism = null as Plot?
	private var plotDefocus = null as Plot?
	private var plotResolution = null as Plot?
	private var plotAverageMotion = null as Plot?
	private var plotParticles = null as Plot?

	private var closed = false
	private var loadGeneration = 0

	// Plotly's built-in responsive handler debounces window resizes by 100ms, so while the jobs
	// panel is being dragged the charts only settle once the drag pauses. React to the (synthetic)
	// resize events ourselves with an undebounced relayout so every plot resizes live with the drag.
	private val onWindowResize: (Event) -> Unit = { resizePlotsToContainer() }
	init {
		window.addEventListener("resize", onWindowResize)
	}

	private fun resizePlotsToContainer() {
		if (closed) {
			return
		}
		val plots = listOfNotNull(
			plotCtfDist, plotResolutionDist, plotDf1vsDf2, plotAstigmatism,
			plotDefocus, plotResolution, plotAverageMotion, plotParticles,
		)
		for (plot in plots) {
			// skip hidden/detached plots (e.g. an inactive tab), mirroring Plotly's responsive guard
			if (plot.elem.offsetWidth <= 0) {
				continue
			}
			plot.relayout(jsObject { autosize = true })
		}
	}

	inner class SortedData(
		private val selector: (T) -> Double?
	) {

		val indexedValues = ArrayList<Pair<Int,Double>>()
		val indexedValuesSorted = ArrayList<Pair<Int,Double>>()

		init {
			rebuild()
		}

		fun rebuild() {
			indexedValues.clear()
			data.forEachIndexed { index, datum ->
				selector(datum)?.let { indexedValues.add(index to it) }
			}
			indexedValuesSorted.clear()
			indexedValuesSorted.addAll(indexedValues.sortedBy { it.second })
		}

		fun append(index: Int, value: Double) {
			indexedValues.add(index to value)
			val pos = indexedValuesSorted.binarySearch { it.second.compareTo(value) }
			indexedValuesSorted.add(if (pos < 0) -pos - 1 else pos, index to value)
		}

		fun replace(index: Int, value: Double?) {
			indexedValues.removeAll { it.first == index }
			indexedValuesSorted.removeAll { it.first == index }
			if (value == null) {
				return
			}
			val insertAt = indexedValues.indexOfFirst { it.first > index }
			indexedValues.add(if (insertAt < 0) indexedValues.size else insertAt, index to value)
			val pos = indexedValuesSorted.binarySearch { it.second.compareTo(value) }
			indexedValuesSorted.add(if (pos < 0) -pos - 1 else pos, index to value)
		}
	}

	private inner class LivePlot(
		val plot: Plot,
		val label: String,
		val selector: (T) -> Double?,
		val series: SortedData,
		var yrange: Pair<Number,Number>?
	)

	private val livePlots = ArrayList<LivePlot>()
	private var lastDataSize = 0
	private var ctfFilterCached: ((Double) -> Boolean)? = null
	private var ctfFilterAtSize = -1
	private var resolutionMaxCached = 0.0
	private var resolutionMaxAtSize = -1

	/**
	 * Initialize plot widgets once this component is in the real DOM.
	 *
	 * When the block page opens on Parameters first (e.g. Import Data → From nextPYP),
	 * View content is still mounted in a hidden pane and may not have DOM nodes yet.
	 * Wait for insertion instead of throwing — load proceeds when View becomes visible.
	 */
	fun load() {
		val generation = ++loadGeneration
		AppScope.launch {
			awaitHTMLElement()
			if (generation != loadGeneration) {
				return@launch
			}
			loadWhenMounted()
		}
	}

	private fun loadWhenMounted() {

		// if we're being reloaded after a close(), restore the live state
		// (the resize listener is removed on close, so re-register it)
		if (closed) {
			closed = false
			window.addEventListener("resize", onWindowResize)
		}

		// space out the elements a bit with coroutines, so the UI seems more responsive
		var delayMs = 0L
		fun launchSpaced(block: () -> Unit) {
			delayMs += 100
			val myDelayMs = delayMs
			val generation = loadGeneration
			AppScope.launch {
				delay(myDelayMs)
				if (generation != loadGeneration || closed) {
					return@launch
				}
				block()
			}
		}

		removeAll()
		livePlots.clear()
		lastDataSize = data.size
		ctfFilterCached = null
		ctfFilterAtSize = -1
		resolutionMaxCached = 0.0
		resolutionMaxAtSize = -1

		// make the flex box for the top plots before making the plots
		// otherwise, Plotly draws the plots at the wrong size
		val divTop = div(classes = setOf("top-plots"))
		val divCtf = divTop.div(classes = setOf("container-ctfdist"))
		val divRes = divTop.div(classes = setOf("container-resdist"))
		val divDfs = divTop.div(classes = setOf("container-df1vsdf2"))
		val divAst = divTop.div(classes = setOf("container-astig"))

		launchSpaced {
			plotCtfDist = divCtf.plotCtfDist(data, "plot-ctfdist")
		}
		launchSpaced {
			plotResolutionDist = divRes.plotResolutionDist(data, "plot-resdist")
		}
		launchSpaced {
			plotDf1vsDf2 = divDfs.plotDf1vsDf2(data, "plot-df1vsdf2")
		}
		launchSpaced {
			plotAstigmatism = divAst.plotAstigmatism(data, "plot-astig")
		}

		launchSpaced {
			plotDefocus = plotData(
				data,
				"plot-defocus",
				plotDefocusLabel
			) {
				avg(it.defocus1, it.defocus2)
			}
		}
		launchSpaced {
			plotResolution = plotData(
				data,
				"plot-resolution",
				plotResolutionLabel,
				yrange = 2.5 to min(100.0, (data.map { it.cccc }.median() ?: 2.0)*1.5)
			) {
				it.cccc
			}
		}
		launchSpaced {
			plotAverageMotion = plotData(
				data,
				"plot-averageMotion",
				plotAverageMotionLabel,
				yrange = 0.0 to (data.map { it.averageMotion }.median() ?: 1.0)*5
			) {
				it.averageMotion
			}
		}
		launchSpaced {
			plotParticles = plotData(
				data,
				"plot-particles",
				plotParticlesLabel
			) {
				datumParticleY(it)
			}
		}
	}

	fun update(datum: T) {

		if (closed) {
			return
		}

		val index = data.indexOfFirst { it.id == datum.id }
		if (index < 0) {
			return
		}

		val prevSize = lastDataSize
		lastDataSize = data.size

		when {
			data.size == prevSize + 1 && index == data.lastIndex -> appendLive(index, datum)
			data.size == prevSize -> replaceLive(index, datum)
			else -> refreshAll(datum)
		}
	}

	private fun appendLive(index: Int, datum: T) {
		plotCtfDist?.updateCtfDist(datum)
		plotResolutionDist?.updateResolutionDist(datum)
		plotDf1vsDf2?.updateDf1vsDf2(datum)
		plotAstigmatism?.updateAstigmatism(datum)
		for (lp in livePlots) {
			lp.selector(datum)?.let { lp.series.append(index, it) }
			restyleLivePlot(lp, expandY = true)
		}
	}

	private fun replaceLive(index: Int, datum: T) {
		// Histograms and untagged scatters would duplicate on extend; leave them until a full refresh.
		for (lp in livePlots) {
			lp.series.replace(index, lp.selector(datum))
			restyleLivePlot(lp, expandY = true)
		}
	}

	private fun refreshAll(datum: T) {
		plotCtfDist?.updateCtfDist(datum)
		plotResolutionDist?.updateResolutionDist(datum)
		plotDf1vsDf2?.updateDf1vsDf2(datum)
		plotAstigmatism?.updateAstigmatism(datum)
		for (lp in livePlots) {
			lp.series.rebuild()
			lp.plot.react(
				data = makePlotData(lp.series),
				layout = makePlotLayout(
					lp.label,
					xrange = -1 to data.size,
					yrange = lp.yrange
				)
			)
			setPlotEvents(lp.plot, lp.series)
		}
	}

	private fun restyleLivePlot(lp: LivePlot, expandY: Boolean) {
		val yTime = lp.series.indexedValues.map { it.second }.toTypedArray()
		val ySorted = lp.series.indexedValuesSorted.map { it.second }.toTypedArray()
		lp.plot.restyle(
			jsObject {
				y = arrayOf(yTime, ySorted)
			},
			arrayOf(0, 1)
		)
		var yrange = lp.yrange
		if (expandY && yrange != null && yTime.isNotEmpty()) {
			val lo = yrange.first.toDouble()
			val hi = yrange.second.toDouble()
			val last = yTime.last()
			if (last > hi) {
				yrange = lo to last * 1.05
				lp.yrange = yrange
			}
		}
		lp.plot.relayout(jsObject {
			xaxis = jsObject {
				range = arrayOf(-1, data.size)
			}
			if (yrange != null) {
				yaxis = jsObject {
					range = arrayOf(yrange.first, yrange.second)
				}
			}
		})
	}

	fun close() {

		loadGeneration++
		closed = true
		window.removeEventListener("resize", onWindowResize)

		// explicitly clean up the plots
		// otherwise, we get memory leaks
		// apparently the usual garbage collecton from the JS VM isn't good enough
		plotCtfDist?.purge()
		plotResolutionDist?.purge()
		plotDf1vsDf2?.purge()
		plotAstigmatism?.purge()
		plotDefocus?.purge()
		plotResolution?.purge()
		plotAverageMotion?.purge()
		plotParticles?.purge()
		livePlots.clear()
	}

	private fun ctfFilter(): (Double) -> Boolean {
		if (ctfFilterCached == null || data.size >= ctfFilterAtSize + 32) {
			ctfFilterCached = makeCtfFilter(data)
			ctfFilterAtSize = data.size
		}
		return ctfFilterCached!!
	}

	private fun resolutionCutoff(): Double {
		if (resolutionMaxAtSize < 0 || data.size >= resolutionMaxAtSize + 32) {
			resolutionMaxCached = (data.map { it.cccc }.median() ?: 0.0) * 1.5
			resolutionMaxAtSize = data.size
		}
		return resolutionMaxCached
	}

	private fun makeCtfFilter(data: List<T>): (Double) -> Boolean {
		val cccs = data
			.map { it.ccc }
			.sorted()
		if (cccs.isNotEmpty()) {
			val median = cccs[cccs.size/2]
			val stddev = sqrt(cccs.map { it - median }.sumOf { it*it }/(cccs.size - 1).toDouble())
			val r = stddev*2
			val range = median - r .. median + r
			return { value -> value in range }
		} else {
			return { true }
		}
	}

	private fun Container.plotCtfDist(data: List<T>, classname: String) =
		plot(
			jsObject {
				x = run {
					// cut out extreme outliers
					data
						.map { it.ccc }
						.filter(makeCtfFilter(data))
						.toTypedArray()
				}
				type = "histogram"
				histnorm = "percent"
				nbinsx = 100
				marker = jsObject {
					opacity = 0.5
				}
			},

			layout = jsObject {
				title = "CTF Fit"
				titlefont = jsObject {
					size = 16
				}
				height = topPlotHeight
				margin = jsObject {
					l = 30
					r = 10
					b = 20
					t = 40
				}
			},
			config = jsObject {
				responsive = true
			},
			classes = setOf(classname)
		)

	private fun Plot.updateCtfDist(datum: T) {

		datum.ccc
			.takeIf { ccc ->
				this@PreprocessingPlots.ctfFilter()(ccc)
			}
			?.let { ccc ->
				extend(
					jsObject {
						x = arrayOf(arrayOf(ccc))
					},
					arrayOf(0)
				)
			}
	}

	private fun Container.plotResolutionDist(data: List<T>, classname: String) =
		plot(
			jsObject {
				x = run {
					// cut out extreme outliers
					val max = (data.map { it.cccc }.median() ?: 0.0)*1.5
					data
						.map { it.cccc }
						.filter { it <= max && it <= 100 }
						.toTypedArray()
				}
				type = "histogram"
				histnorm = "percent"
				nbinsx = 100
				marker = jsObject {
					opacity = 0.5
				}
			},

			layout = jsObject {
				title = "Est. Resolution (A)"
				titlefont = jsObject {
					size = 14
				}
				height = topPlotHeight
				margin = jsObject {
					l = 30
					r = 10
					b = 20
					t = 40
				}
			},
			config = jsObject {
				responsive = true
			},
			classes = setOf(classname)
		)

	private fun Plot.updateResolutionDist(datum: T) {
		datum.cccc
			.takeIf { cccc ->
				val max = this@PreprocessingPlots.resolutionCutoff()
				cccc <= max && cccc <= 100
			}
			?.let { cccc ->
				extend(
					jsObject {
						x = arrayOf(arrayOf(cccc))
					},
					arrayOf(0)
				)
			}
	}

	private fun Container.plotDf1vsDf2(data: List<T>, classname: String) =
		plot(
			jsObject {
				x = data
					.map { it.defocus1 }
					.toTypedArray()
				y = data
					.map { it.defocus2 }
					.toTypedArray()
				type = "scattergl"
				mode = "markers"
				marker = jsObject {
					size = 4
					color = IntArray(data.size) { it }
				}
			},

			layout = jsObject {
				title = "Defocus 1 vs Defocus 2"
				titlefont = jsObject {
					size = 16
				}
				height = topPlotHeight
				margin = jsObject {
					l = 30
					r = 10
					b = 20
					t = 40
				}
				yaxis = jsObject {
					scaleanchor = "x"
				}
			},
			config = jsObject {
				responsive = true
			},
			classes = setOf(classname)
		)

	private fun Plot.updateDf1vsDf2(datum: T) {
		extend(
			jsObject {
				x = arrayOf(arrayOf(datum.defocus1))
				y = arrayOf(arrayOf(datum.defocus2))
			},
			arrayOf(0)
		)
	}

	private fun Container.plotAstigmatism(data: List<T>, classname: String) =
		plot(
			jsObject {
				theta = data
					.map { it.angleAstig }
					.toTypedArray()
				r = data
					.map { dist(it.defocus1, it.defocus2) }
					.toTypedArray()
				type = "scatterpolargl"
				mode = "markers"
				marker = jsObject {
					size = 4
					color = IntArray(data.size) { it }
				}
			},

			layout = jsObject {
				title = "Angast"
				titlefont = jsObject {
					size = 16
				}
				height = topPlotHeight
				margin = jsObject {
					l = 30
					r = 10
					b = 20
					t = 40
				}
			},
			config = jsObject {
				responsive = true
			},
			classes = setOf(classname)
		)

	private fun Plot.updateAstigmatism(datum: T) {
		extend(
			jsObject {
				theta = arrayOf(arrayOf(datum.angleAstig))
				r = arrayOf(arrayOf(datum.run { dist(defocus1, defocus2) }))
			},
			arrayOf(0)
		)
	}

	private fun makePlotData(sortedData: SortedData) =
		arrayOf<Data>(

			// show by time
			jsObject {
				y = sortedData.indexedValues
					.map { it.second }
					.toTypedArray()
				mode = "markers"
				marker = jsObject {
					size = 6
					color = IntArray(data.size) { it }
				}
				hovertemplate = "%{y}<extra></extra>"
				type = "scattergl"
			},

			// show by selector
			jsObject {
				y = sortedData.indexedValuesSorted
					.map { it.second }
					.toTypedArray()
				mode = "linesgl"
				line = jsObject {
					color = "rgb(128, 128,128)"
				}
			}
		)

	private fun makePlotLayout(
		label: String,
		xrange: Pair<Number,Number>? = null,
		yrange: Pair<Number,Number>? = null
	) = jsObject<Layout> {

		height = timeSeriesPlotHeight
		xaxis = jsObject {
			showspikes = false
			showticklabels = false
			showgrid = false
			if (xrange != null) {
				range = arrayOf(xrange.first, xrange.second)
			}
		}
		yaxis = jsObject {
			title = label
			titlefont = jsObject {
				size = 12
			}
			automargin = true
			if (yrange != null) {
				range = arrayOf(yrange.first, yrange.second)
			}
		}
		showlegend = false
		margin = jsObject {
			r = 0
			b = 0
			t = 20
		}
		hovermode = "closest"
	}

	private fun plotData(
		data: List<T>,
		cssClass: String,
		label: String,
		yrange: Pair<Number,Number>? = null,
		selector: (T) -> Double?
	): Plot {

		val sortedData = SortedData(selector)

		val plot = plot(
			data = makePlotData(sortedData),
			layout = makePlotLayout(
				label,
				xrange = -1 to data.size,
				yrange = yrange
			),
			config = jsObject {
				responsive = true
			},
			classes = setOf(cssClass)
		)

		setPlotEvents(plot, sortedData)
		livePlots.add(LivePlot(plot, label, selector, sortedData, yrange))

		return plot
	}

	private fun setPlotEvents(plot: Plot, sortedData: SortedData) {

		fun findDatumIndex(e: PlotMouseEvent): Int? {
			val point = e.points.getOrNull(0)
				?: return null
			return when (point.curveNumber.toInt()) {
				0 -> sortedData.indexedValues
				1 -> sortedData.indexedValuesSorted
				else -> null
			}?.getOrNull(point.pointIndex.toInt())?.first
		}

		// show the datum when clicking on the plot
		plot.onClick { e ->
			plot.hideDatumTooltip()
			findDatumIndex(e)
				?.let { goto(data, it) }
		}

		// show a tooltip when hovering over the plot
		plot.onHover { e ->
			findDatumIndex(e)
				?.let { plot.showDatumTooltip(data[it]) }
		}
		plot.onUnhover {
			plot.hideDatumTooltip()
		}
	}

	private fun Plot.showDatumTooltip(datum: T) {

		val self = this@PreprocessingPlots

		val html = document.create.div {
			img(src = self.tooltipImageUrl(datum))
			table("properties") {
				tr {
					td { +"Name" }
					td { +datum.id }
				}
				tr {
					td { +"Time" }
					td { +kotlin.js.Date(datum.timestamp).toLocaleString() }
				}
				tr {
					td { +"CTF Fit" }
					td { +datum.ccc.toFixed(2) }
				}
				tr {
					td { +"Est. Resolution (A)" }
					td { +datum.cccc.toFixed(2) }
				}
				tr {
					td { +"Defocus 1 (A)" }
					td { +datum.defocus1.toFixed(1) }
				}
				tr {
					td { +"Defocus 2 (A)" }
					td { +datum.defocus2.toFixed(1) }
				}
				tr {
					td { +"Angast" }
					td { +datum.angleAstig.toFixed(1) }
				}
				tr {
					td { +"Average Motion (pixels)" }
					td { +datum.averageMotion.toFixed(2) }
				}
				tr {
					td { +"Number Particles" }
					td { +(self.datumParticleY(datum).toLong().toString()) }
				}
			}
			div("doorstop")
		}

		// show a popup with the datum image
		// NOTE: don't use enableTooltip(), since it doesn't expose all the options we want
		// see for docs:
		// https://getbootstrap.com/docs/4.1/components/tooltips/
		getElementJQueryD()?.tooltip(jsObject {

			// override the template HTML, so we can change the CSS classes
			this.template = """
				|<div class="tooltip" role="tooltip"><div class="arrow"></div><div class="tooltip-inner tooltip-inner-micrograph"></div></div>
			""".trimMargin()

			this.trigger = "manual"
			this.html = true

			// create the HTML content for the toolip
			// NOTE: don't use KVision's shadow DOM here, use raw DOM nodes,
			// since we're dealing with Bootstrap's tooltip framework
			this.title = html
		})
		getElementJQueryD()?.tooltip("show")
	}

	private fun Plot.hideDatumTooltip() {
		getElementJQueryD()?.tooltip("hide")
		getElementJQueryD()?.tooltip("dispose")
	}
}


private fun avg(a: Double, b: Double): Double =
	(a + b)/2

private fun dist(a: Double, b: Double): Double =
	a - b
