package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Palette
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.services.DriftMetadata
import edu.duke.bartesaghi.micromon.services.ImageSize
import edu.duke.bartesaghi.micromon.services.MotionData
import edu.duke.bartesaghi.micromon.services.TiltAngleMatch
import edu.duke.bartesaghi.micromon.services.TiltExclusions
import edu.duke.bartesaghi.micromon.toFixed
import io.kvision.html.Button
import io.kvision.html.Div
import io.kvision.html.button
import io.kvision.html.div
import io.kvision.html.span
import js.plotly.Config
import js.plotly.Data
import js.plotly.Layout
import js.plotly.Plot
import js.plotly.plot
import kotlinext.js.jsObject
import kotlin.math.pow
import kotlin.math.sqrt

const val HISTOGRAM_CAP = 50.0
private const val DRIFT_PLOT_HEIGHT = 474

class FrameMotionDriftPlot(
    val rawTiltSeriesImageSource: String,
    var myOnClick: (Int) -> Unit = {},
    var myOnClear: () -> Unit = {},
	var onSaveTiltExclusion: (Int, Boolean) -> Unit = { _, _ -> },
	var onSaveTiltExclusionRange: (List<Int>, Boolean) -> Unit = { _, _ -> },
	var onSaveTiltExclusionRangeAllSeries: (List<Int>, Boolean) -> Unit = { _, _ -> },
	var onSaveTiltExclusionAllSeriesByAngle: (Double, TiltAngleMatch, Boolean) -> Unit = { _, _, _ -> },
	var onPrepareGrid: () -> Unit = {}
): SizedPanel(
    "Drift per Tilt",
    Storage.frameMotionDriftSize,
	classes = setOf("drift-per-tilt")
) {

    private val container = div()
    private val header = Div()
    private val plotBody = Div(classes = setOf("plot-body"))
    private val buttonBar = Div(classes = setOf("plot-actions"))
    private var plot: Plot? = null
    private var data: DriftMetadata? = null
    private var selectedIndex = -1
    private val motionPopup = MotionPlotSelectorModal()
    private val micrographPopup = ImageGridSelectorModal(rawTiltSeriesImageSource)
	private var lastTilts: List<Double>? = null
	private var lastExclusions: TiltExclusions? = null
	private var lastSeriesName: String? = null
	private var lastImageSrc: String = rawTiltSeriesImageSource
	private var hypotenuseAverages: Array<Double> = emptyArray()
    private var tiltAngleToIndexMap: MutableMap<Double, Int> = mutableMapOf()

	private val clearButton: Button

	var seriesNav: BigListNav?
		get() = micrographPopup.seriesNav
		set(value) {
			micrographPopup.seriesNav = value
			lastTilts?.let { tilts ->
				micrographPopup.load(tilts, lastExclusions, lastImageSrc, lastSeriesName)
			}
		}

	var seriesInclusion: TiltGridSeriesInclusion?
		get() = micrographPopup.seriesInclusion
		set(value) { micrographPopup.seriesInclusion = value }

	var onGridHidden: () -> Unit
		get() = micrographPopup.onHidden
		set(value) { micrographPopup.onHidden = value }

    init {
		container.add(header)
		header.span("Average motion")
		container.add(plotBody)
		container.add(buttonBar)
		plotBody.pinPlotMinHeight(DRIFT_PLOT_HEIGHT)

		clearButton = buttonBar.button("Clear selection", classes = setOf("btn", "btn-primary")).onClick {
			this.disabled = true
			clearSelection()
			redrawPlot()
		}.apply {
			disabled = true
		}

		buttonBar.button("Show all raw tilts", classes = setOf("btn", "btn-primary")).onClick {
			onPrepareGrid()
			micrographPopup.show()
		}

		buttonBar.button("Show all trajectories", classes = setOf("btn", "btn-primary")).onClick {
			motionPopup.openModal()
		}

		motionPopup.onSelect = { selectIndex(it) }
		micrographPopup.onSelect = { selectIndex(it) }
		micrographPopup.onSaveTiltExclusion = { index, value -> onSaveTiltExclusion(index, value) }
		micrographPopup.onSaveTiltExclusionRange = { indices, value -> onSaveTiltExclusionRange(indices, value) }
		micrographPopup.onSaveTiltExclusionRangeAllSeries = { indices, value -> onSaveTiltExclusionRangeAllSeries(indices, value) }
		micrographPopup.onSaveTiltExclusionAllSeriesByAngle = { angle, match, value -> onSaveTiltExclusionAllSeriesByAngle(angle, match, value) }

        onResize = { newSize: ImageSize ->

            // save the selection in storage
            Storage.frameMotionDriftSize = newSize
            plotBody.pinPlotMinHeight(DRIFT_PLOT_HEIGHT)
            replot()
        }
        replot()
    }

    fun setData(data: DriftMetadata, motionDataList: List<MotionData>, tiltExclusions: TiltExclusions?, seriesName: String? = null) {
        motionPopup.setData(motionDataList, data.tilts)
        this.data = data
        replot()
        if (motionDataList.isEmpty()) return // Avoid NoSuchElementException on the next line
		lastTilts = data.tilts
		lastExclusions = tiltExclusions
		lastSeriesName = seriesName
		lastImageSrc = rawTiltSeriesImageSource
        micrographPopup.load(data.tilts, tiltExclusions, rawTiltSeriesImageSource, seriesName)
    }

	fun loadTilts(imageSrc: String, tilts: List<Double>, tiltExclusions: TiltExclusions?, seriesName: String? = null) {
		lastTilts = tilts
		lastExclusions = tiltExclusions
		lastSeriesName = seriesName
		lastImageSrc = imageSrc
		micrographPopup.load(tilts, tiltExclusions, imageSrc, seriesName)
	}

    private fun setHeader(avgMotion: Double?) {
		header.removeAll()
		if (avgMotion == null) {
			header.span("Average motion")
		} else {
			header.span("Average motion ${avgMotion.toFixed(2)} pixels")
		}
    }

    private fun clearSelection() {
        selectedIndex = -1
        myOnClear()
    }

    fun replot() {

        val data = data
		if (data == null) {
			plot?.purge()
			plot = null
			plotBody.removeAll()
			setHeader(null)
			return
		}

        tiltAngleToIndexMap = mutableMapOf()
        data.tilts.forEachIndexed { index, it -> tiltAngleToIndexMap[it] = index }

		hypotenuseAverages = data.drifts.map { it.sumOf { drift -> sqrt(drift.x.pow(2) + drift.y.pow(2)) } }.toTypedArray()
		val overallAverage = hypotenuseAverages.sum() / hypotenuseAverages.size
		setHeader(overallAverage)

		plot?.purge()
		plot = null
		plotBody.removeAll()

        val plot = plotBody.plot(
            barData(),
            layout = barLayout(),
            config = barConfig()
        )
		this.plot = plot

        plot.onHover { event ->
            if (selectedIndex != -1) return@onHover // Don't redraw the plot on the right if we've already selected something
            val tilt = event.points[0].x as Double
            val index = tiltAngleToIndexMap.getOrElse(tilt) { 0 }
            myOnClick(index)
        }
        plot.onClick { event ->
            val tilt = event.points[0].x as Double
            val index = tiltAngleToIndexMap.getOrElse(tilt) { 0 }
            selectIndex(index)
        }
    }

	private fun barData(): Data {
		val data = data ?: return jsObject {}
		return jsObject {
			x = data.tilts.toTypedArray()
			y = hypotenuseAverages.map { if (it == 0.0) 0.0 else it }.toTypedArray()
			type = "bar"
			marker = jsObject {
				color = data.tilts.indices.map { if (selectedIndex < 0 || it == selectedIndex) Palette.blue else Palette.lightgray }.toTypedArray()
			}
		}
	}

	private fun barLayout(): Layout = jsObject {
		autosize = false
		width = plotWidth
		height = DRIFT_PLOT_HEIGHT
		showlegend = false

		yaxis = jsObject {
			range = arrayOf(0, minOf(hypotenuseAverages.maxOrNull() ?: HISTOGRAM_CAP, HISTOGRAM_CAP))
		}

		margin = jsObject {
			l = 30
			r = 10
			b = 45
			t = 20
		}
	}

	private fun barConfig(): Config = jsObject {
		responsive = false
	}

	private fun redrawPlot() {
		plot?.react(barData(), layout = barLayout(), config = barConfig())
	}

	private fun selectIndex(index: Int) {
		selectedIndex = index
		redrawPlot()
		myOnClick(index)
		clearButton.disabled = false
	}

}
