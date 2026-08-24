package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.Palette
import edu.duke.bartesaghi.micromon.batch
import edu.duke.bartesaghi.micromon.iconStyled
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.services.AvgRotData
import edu.duke.bartesaghi.micromon.services.MotionData
import edu.duke.bartesaghi.micromon.services.TiltAngleMatch
import edu.duke.bartesaghi.micromon.services.TiltExclusions
import io.kvision.core.*
import io.kvision.html.Div
import io.kvision.html.Span
import io.kvision.html.div
import io.kvision.modal.Modal
import io.kvision.utils.perc
import js.getHTMLElement
import js.plotly.Config
import js.plotly.Data
import js.plotly.Layout
import js.plotly.plot
import kotlinext.js.jsObject
import kotlinx.browser.window
import kotlinx.coroutines.delay
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLImageElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.MouseEvent
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

const val modalHeightMargin = 198 // = 2 * 40 + 2 * 16 + 30 + 2 * 12 + 2 * 16
const val modalWidthMargin = 112  // = 2 * 40 + 2 * 16

class WidthAndHeight(
    val width: Int,
    val height: Int
)

/**
 * Determines the best way to fill a rectangular space with square images.
 */
private fun calculateOptimalTilingGivenAspect(tileCount: Int, aspectRatio: Double): WidthAndHeight {
    var numRows = 1
    var maxTileSize = 0.0
    var lastNumRows = 0
    var lastNumCols = 0
    while (numRows <= tileCount) {
        val numCols = ceil(tileCount.toDouble() / numRows).toInt()
        val tileSize = min(aspectRatio / numCols, 1.0 / numRows)
        if (tileSize < maxTileSize) break
        if (tileSize > maxTileSize) {
            maxTileSize = tileSize
            lastNumRows = numRows
            lastNumCols = numCols
        }
        numRows += 1
    }
    return WidthAndHeight(lastNumCols, lastNumRows)
}

class TiltGridSeriesInclusion(
	val isExcluded: () -> Boolean,
	val canToggle: () -> Boolean,
	val onToggle: () -> Unit
)

class ImageGridSelectorModal(
    private var imageSrc: String,
    caption: String = "Include/ignore tilts",
    loadingText: String = "Loading data...",
    private val lockAspectRatio: Boolean = true,
    var onSelect: (Int) -> Unit = {},
	var onSaveTiltExclusion: (Int, Boolean) -> Unit = { _, _ -> },
	var onSaveTiltExclusionRange: (List<Int>, Boolean) -> Unit = { _, _ -> },
	var onSaveTiltExclusionRangeAllSeries: (List<Int>, Boolean) -> Unit = { _, _ -> },
	var onSaveTiltExclusionAllSeriesByAngle: (Double, TiltAngleMatch, Boolean) -> Unit = { _, _, _ -> },
	var onHidden: () -> Unit = {}
): Modal(
    caption = caption,
    escape = true,
    closeButton = true,
    classes = setOf("dashboard-popup", "full-height-dialog", "full-width-dialog", "tilt-grid-selector-dialog")
) {

	var seriesNav: BigListNav? = null
	var seriesInclusion: TiltGridSeriesInclusion? = null

	private val seriesLabel = Span(classes = setOf("tilt-grid-selector-series"))
	private val seriesNameRow = Div(classes = setOf("tilt-grid-selector-series-row"))
	private val seriesMeta = Div(classes = setOf("tilt-grid-selector-series-meta"))
	private val seriesInclusionPill = Span(classes = setOf("status-chip", "inclusion-status-pill", "tilt-grid-series-inclusion"))
	private val ignoreSummary = Span(classes = setOf("tilt-grid-selector-summary"))
	private var statusPills: List<Span>? = null
	private val excludedByIndex = mutableMapOf<Int, Boolean>()
	private var tiltAngles: List<Double> = emptyList()
	private var tiltCount = 0
	private var resizeListener: ((Event) -> Unit)? = null

    init {
        loading(loadingText)
		seriesInclusionPill.onEvent {
			click = { event ->
				event.preventDefault()
				event.stopPropagation()
				val inc = seriesInclusion
				if (inc != null && inc.canToggle()) {
					inc.onToggle()
					syncSeriesInclusionPill()
				}
			}
		}
		onEvent {
			hideBsModal = {
				RowActionsMenu.closeOpen()
				onHidden()
			}
		}
    }

	fun load(
		tilts: List<Double>,
		tiltExclusions: TiltExclusions?,
		imageSrc: String = this.imageSrc,
		seriesName: String? = null
	) {

		this.imageSrc = imageSrc
		tiltCount = tilts.size
		tiltAngles = tilts
		excludedByIndex.clear()
		tilts.indices.forEach { index ->
			excludedByIndex[index] = tiltExclusions?.exclusionsByTiltIndex?.get(index) ?: false
		}

		resizeListener?.let { window.removeEventListener("resize", it) }
		resizeListener = null
		RowActionsMenu.closeOpen()
		removeAll()

		val allowExclusions = tiltExclusions != null
		val toolbar = div(classes = setOf("tilt-grid-selector-toolbar"))
		seriesNav?.let { toolbar.add(it) }
		seriesMeta.removeAll()
		seriesNameRow.removeAll()
		if (seriesInclusion != null) {
			seriesNameRow.add(seriesInclusionPill)
			syncSeriesInclusionPill()
		} else {
			removeCssClass("series-excluded")
		}
		seriesLabel.content = seriesName
		seriesLabel.visible = !seriesName.isNullOrBlank()
		seriesNameRow.add(seriesLabel)
		seriesNameRow.visible = seriesLabel.visible || seriesInclusion != null
		if (seriesNameRow.visible) {
			seriesMeta.add(seriesNameRow)
		}
		ignoreSummary.visible = allowExclusions
		if (allowExclusions) {
			seriesMeta.add(ignoreSummary)
		}
		seriesMeta.visible = seriesNameRow.visible || allowExclusions
		toolbar.add(seriesMeta)
		toolbar.visible = seriesNav != null || seriesMeta.visible

		val grid = div(classes = setOf("modal-selection-container") + if (lockAspectRatio) setOf("aspect-locked") else setOf("aspect-unlocked") )

		val tileCount = tilts.size
		if (tileCount == 0) {
			statusPills = null
			updateIgnoreSummary()
			grid.div("No tilt images to show", classes = setOf("empty"))
			return
		}

		val tileLoadings = mutableListOf<Container>()
		val tileSprites = mutableListOf<SpriteImage>()
		var tilesImageReady = false
		fun dismissTileLoadings() {
			tilesImageReady = true
			for (loading in tileLoadings) {
				(loading.parent as? Container)?.remove(loading)
			}
			tileLoadings.clear()
		}

		val divs = (tilts.indices).map { index ->
			val imageDiv = ImageDiv(100.0, 100.0)
			val sprite = SpriteImage(imageSrc, tileCount, index)
			tileSprites.add(sprite)
			sprite.onMontageReady = { dismissTileLoadings() }
			sprite.onLoadError = { dismissTileLoadings() }
			imageDiv.add(sprite)

			val hoverDiv = HoverSelectorDiv().apply {
				onClick {
					this@ImageGridSelectorModal.hide()
					onSelect(index)
				}
			}
			if (allowExclusions) {
				hoverDiv.title = "Click to view. Right-click to include or ignore a range, including on all tilt-series."
				hoverDiv.bindIgnoreRangeMenu(index)
			}

			hoverDiv.setAttribute("data-tilt-angle", ((tilts[index]*10.0).roundToInt()/10.0).toString())

			grid.add(hoverDiv)
			hoverDiv.add(imageDiv)
			if (!tilesImageReady) {
				tileLoadings.add(hoverDiv.loading("Loading…", classes = setOf("tile-loading")))
			}

			hoverDiv
		}

		if (tileSprites.any { sprite ->
			val img = sprite.img.getHTMLElement() as? HTMLImageElement
			img != null && img.complete && img.naturalWidth > 0
		}) {
			dismissTileLoadings()
		}

		statusPills = tilts.indices
			.takeIf { allowExclusions }
			?.map { index ->
				val excluded = excludedByIndex[index] ?: false
				val status = Span(classes = setOf("class-status"))
				divs[index].add(status)
				syncInclusion(status, excluded)
				status.onEvent {
					click = { event ->
						event.preventDefault()
						event.stopPropagation()
						val next = !(excludedByIndex[index] ?: false)
						setExcluded(index, next)
						onSaveTiltExclusion(index, next)
					}
				}
				status.bindIgnoreRangeMenu(index)
				status
			}
		updateIgnoreSummary()

		fun doTiling() {
			val toolbarH = toolbar?.getHTMLElement()?.offsetHeight ?: 0
			val aspect = (window.innerWidth - modalWidthMargin).toDouble() /
				(window.innerHeight - modalHeightMargin - toolbarH).coerceAtLeast(1)
			val tiling = calculateOptimalTilingGivenAspect(tileCount, aspect)

			val tilesHorizontal = tiling.width
			val tilesVertical = tiling.height

			if (lockAspectRatio) grid.setStyle("aspect-ratio", "$tilesHorizontal/$tilesVertical")

			val widthPercent = (100.0 / tilesHorizontal)
			val heightPercent = (100.0 / tilesVertical)

			batch {
				for (y in 0 until tilesVertical) {
					for (x in 0 until tilesHorizontal) {

						val leftPercent = widthPercent*x
						val topPercent = heightPercent*y

						val index = y * tilesHorizontal + x
						if (index >= tileCount) break

						divs[index].setSizeAndPosition(
							leftPercent,
							topPercent,
							widthPercent,
							heightPercent
						)
					}
				}
			}
		}

		doTiling()
		val onResize: (Event) -> Unit = { doTiling() }
		resizeListener = onResize
		window.addEventListener("resize", onResize)
	}

	private fun Widget.bindIgnoreRangeMenu(index: Int) {
		onEvent {
			contextmenu = { event ->
				event.preventDefault()
				event.stopPropagation()
				val mouse = event as? MouseEvent
				val el = getHTMLElement()
				if (mouse != null && el != null) {
					openRangeMenu(el, index, mouse.clientX.toDouble(), mouse.clientY.toDouble())
				}
			}
		}
	}

	private fun openRangeMenu(anchor: HTMLElement, index: Int, clientX: Double, clientY: Double) {
		if (statusPills == null || tiltCount <= 0) return
		val thisTilt = listOf(index)
		val before = (0 until index).toList()
		val after = ((index + 1) until tiltCount).toList()
		val angle = tiltAngles.getOrNull(index)
		val angleLabel = angle?.let { formatTiltAngle(it) } ?: ""
		RowActionsMenu.closeOpen()
		RowActionsMenu.toggleAt(clientX, clientY, listOf(
				RowActionsMenu.Item(
					label = "Include all before",
					iconClass = "fas fa-arrow-up",
					enabled = before.isNotEmpty(),
					onClick = { applyIgnoreRange(before, value = false) }
				),
				RowActionsMenu.Item(
					label = "Ignore all before",
					iconClass = "fas fa-arrow-up",
					enabled = before.isNotEmpty(),
					onClick = { applyIgnoreRange(before, value = true) }
				),
				RowActionsMenu.Item(label = "", isSeparator = true),
				RowActionsMenu.Item(
					label = "Include all after",
					iconClass = "fas fa-arrow-down",
					enabled = after.isNotEmpty(),
					onClick = { applyIgnoreRange(after, value = false) }
				),
				RowActionsMenu.Item(
					label = "Ignore all after",
					iconClass = "fas fa-arrow-down",
					enabled = after.isNotEmpty(),
					onClick = { applyIgnoreRange(after, value = true) }
				),
				RowActionsMenu.Item(label = "", isSeparator = true),
				RowActionsMenu.Item(
					label = "All tilt-series",
					iconClass = "fas fa-layer-group",
					children = listOf(
						RowActionsMenu.Item(label = "By image index", isHeader = true),
						RowActionsMenu.Item(
							label = "Include this image",
							iconClass = "fas fa-check",
							onClick = { applyIgnoreRange(thisTilt, value = false, allSeries = true) }
						),
						RowActionsMenu.Item(
							label = "Ignore this image",
							iconClass = "fas fa-times",
							onClick = { applyIgnoreRange(thisTilt, value = true, allSeries = true) }
						),
						RowActionsMenu.Item(
							label = "Include all before",
							iconClass = "fas fa-arrow-up",
							enabled = before.isNotEmpty(),
							onClick = { applyIgnoreRange(before, value = false, allSeries = true) }
						),
						RowActionsMenu.Item(
							label = "Ignore all before",
							iconClass = "fas fa-arrow-up",
							enabled = before.isNotEmpty(),
							onClick = { applyIgnoreRange(before, value = true, allSeries = true) }
						),
						RowActionsMenu.Item(
							label = "Include all after",
							iconClass = "fas fa-arrow-down",
							enabled = after.isNotEmpty(),
							onClick = { applyIgnoreRange(after, value = false, allSeries = true) }
						),
						RowActionsMenu.Item(
							label = "Ignore all after",
							iconClass = "fas fa-arrow-down",
							enabled = after.isNotEmpty(),
							onClick = { applyIgnoreRange(after, value = true, allSeries = true) }
						),
						RowActionsMenu.Item(label = "", isSeparator = true),
						RowActionsMenu.Item(label = "By tilt angle", isHeader = true),
						RowActionsMenu.Item(
							label = "Include this angle ($angleLabel)",
							iconClass = "fas fa-check",
							enabled = angle != null,
							onClick = { applyAllSeriesByAngle(index, TiltAngleMatch.Equal, value = false) }
						),
						RowActionsMenu.Item(
							label = "Ignore this angle ($angleLabel)",
							iconClass = "fas fa-times",
							enabled = angle != null,
							onClick = { applyAllSeriesByAngle(index, TiltAngleMatch.Equal, value = true) }
						),
						RowActionsMenu.Item(
							label = "Include all below $angleLabel",
							iconClass = "fas fa-arrow-up",
							enabled = angle != null,
							onClick = { applyAllSeriesByAngle(index, TiltAngleMatch.Lower, value = false) }
						),
						RowActionsMenu.Item(
							label = "Ignore all below $angleLabel",
							iconClass = "fas fa-arrow-up",
							enabled = angle != null,
							onClick = { applyAllSeriesByAngle(index, TiltAngleMatch.Lower, value = true) }
						),
						RowActionsMenu.Item(
							label = "Include all above $angleLabel",
							iconClass = "fas fa-arrow-down",
							enabled = angle != null,
							onClick = { applyAllSeriesByAngle(index, TiltAngleMatch.Higher, value = false) }
						),
						RowActionsMenu.Item(
							label = "Ignore all above $angleLabel",
							iconClass = "fas fa-arrow-down",
							enabled = angle != null,
							onClick = { applyAllSeriesByAngle(index, TiltAngleMatch.Higher, value = true) }
						)
					)
				)
			),
			anchor
		)
	}

	private fun applyIgnoreRange(indices: List<Int>, value: Boolean, allSeries: Boolean = false) {
		if (statusPills == null || indices.isEmpty()) return
		for (index in indices) {
			setExcluded(index, value)
		}
		if (allSeries) {
			onSaveTiltExclusionRangeAllSeries(indices, value)
		} else {
			onSaveTiltExclusionRange(indices, value)
		}
	}

	private fun applyAllSeriesByAngle(targetIndex: Int, match: TiltAngleMatch, value: Boolean) {
		if (statusPills == null) return
		val target = tiltAngles.getOrNull(targetIndex) ?: return
		for (index in tiltAngles.indices) {
			if (match.matches(tiltAngles[index], target)) {
				setExcluded(index, value)
			}
		}
		onSaveTiltExclusionAllSeriesByAngle(target, match, value)
	}

	private fun formatTiltAngle(angle: Double): String {
		val tenths = (angle * 10.0).roundToInt()
		return if (tenths % 10 == 0) {
			"${tenths / 10}\u00b0"
		} else {
			"${tenths / 10.0}\u00b0"
		}
	}

	private fun syncSeriesInclusionPill() {
		val inc = seriesInclusion
		if (inc == null) {
			seriesInclusionPill.visible = false
			removeCssClass("series-excluded")
			return
		}
		seriesInclusionPill.visible = true
		val excluded = inc.isExcluded()
		seriesInclusionPill.content = if (excluded) "Excluded" else "Included"
		seriesInclusionPill.removeCssClass("included")
		seriesInclusionPill.removeCssClass("excluded")
		seriesInclusionPill.addCssClass(if (excluded) "excluded" else "included")
		if (inc.canToggle()) {
			seriesInclusionPill.addCssClass("clickable")
			seriesInclusionPill.title = if (excluded) {
				"Click to include this tilt-series"
			} else {
				"Click to exclude this tilt-series"
			}
		} else {
			seriesInclusionPill.removeCssClass("clickable")
			seriesInclusionPill.title = ""
		}
		if (excluded) {
			addCssClass("series-excluded")
		} else {
			removeCssClass("series-excluded")
		}
	}

	private fun setExcluded(index: Int, value: Boolean) {
		excludedByIndex[index] = value
		statusPills?.getOrNull(index)?.let { syncInclusion(it, value) }
		updateIgnoreSummary()
	}

	private fun syncInclusion(status: Span, excluded: Boolean) {
		status.title = if (excluded) {
			"Click to include this tilt. Right-click to include or ignore a range."
		} else {
			"Click to ignore this tilt. Right-click to include or ignore a range."
		}
		status.setAttribute("aria-label", if (excluded) "Ignored" else "Included")
		if (excluded) {
			status.addCssClass("excluded")
			status.removeCssClass("included")
		} else {
			status.addCssClass("included")
			status.removeCssClass("excluded")
		}
		status.removeAll()
		status.iconStyled(if (excluded) "fas fa-times" else "fas fa-check")
		(status.parent as? Widget)?.let { tile ->
			if (excluded) {
				tile.addCssClass("excluded")
			} else {
				tile.removeCssClass("excluded")
			}
		}
	}

	private fun updateIgnoreSummary() {
		if (statusPills == null || tiltCount <= 0) {
			ignoreSummary.content = ""
			return
		}
		val ignored = excludedByIndex.values.count { it }
		ignoreSummary.content = "$ignored of $tiltCount images ignored"
	}

    class ImageDiv(myWidth: Double, myHeight: Double): Div(classes = setOf("modal-selection-image")) {
        init {
            width = CssSize(myWidth, UNIT.perc)
            height = CssSize(myHeight, UNIT.perc)
        }
    }

    class HoverSelectorDiv : Div(classes = setOf("modal-selection-div", "holds-image")) {
        fun setSizeAndPosition(
            myLeft: Double,
            myTop: Double,
            myWidth: Double,
            myHeight: Double
        ) {
            left = CssSize(myLeft, UNIT.perc)
            top = CssSize(myTop, UNIT.perc)
            width = CssSize(myWidth, UNIT.perc)
            height = CssSize(myHeight, UNIT.perc)
        }
    }
}

open class PlotGridSelectorModal<T>(
    caption: String,
    val transformer: (T) -> Array<Data>,
    val config: Config = jsObject { },
    var layout: Layout = jsObject { },
    loadingText: String = "Loading all plots...",
    private val lockAspectRatio: Boolean = true,
    var onSelect: (Int) -> Unit = {}
): Modal(
    caption = caption,
    escape = true,
    closeButton = true,
    classes = setOf("dashboard-popup", "full-height-dialog", "full-width-dialog")
) {

    private var redrawPlots: () -> Unit = { }

    fun openModal() {
        this.show()
        AppScope.launch {
            // Delay a short time to allow DOM to be generated before loading Plotly
            while ((this@PlotGridSelectorModal.getHTMLElement()?.offsetWidth ?: 0) == 0 ||
                (this@PlotGridSelectorModal.getHTMLElement()?.offsetHeight ?: 0) == 0
            ) {
                delay(100)
            }
            redrawPlots()
        }
    }

    init {
        loading(loadingText)
    }

    // Pin Plotly's render height to match the tile's height (mirrors the fix in PreprocessingPlots).
    // Without this, Plotly falls back to its ~450px default height and the plots overflow their
    // tiles and overlap. Width is left to the responsive handler so it fits the tile automatically.
    private fun layoutWithHeight(height: Int): Layout {
        val plotLayout = jsObject<Layout> {}
        js("Object").assign(plotLayout, layout)
        plotLayout.asDynamic().height = height
        return plotLayout
    }

    fun setData(data: List<T>, tilts: List<Double>) {

        if (data.size != tilts.size) return

        class ReloadablePlot(val replot: () -> Unit) // This is unfortunately required because the responsiveness of Plotly plots
                                                     // does not work when the plot is not visible (e.g. in a hidden modal) :(
        val reloadablePlots = mutableListOf<ReloadablePlot>()

        removeAll()
        div(classes = setOf("modal-selection-container") + if (lockAspectRatio) setOf("aspect-locked") else setOf("aspect-unlocked") ) {

            val tileCount = data.size

            val hoverDivs = (0 until tileCount).map { index ->
                val plotDiv = PlotDiv(100.0, 100.0)
                plotDiv.loading("Loading plot...")

                val hoverDiv = HoverSelectorDiv(0.0, 0.0, 0.0, 0.0).apply {
                    onClick {
                        this@PlotGridSelectorModal.hide()
                        onSelect(index)
                    }
                }

                hoverDiv.setAttribute("data-tilt-angle", ((tilts[index]*10.0).roundToInt()/10.0).toString())

                add(hoverDiv)
                hoverDiv.add(plotDiv)

                reloadablePlots.add(
                    ReloadablePlot {
                        plotDiv.removeAll()
                        val plotHeight = hoverDiv.getHTMLElement()?.clientHeight ?: 0
                        plotDiv.plot(
                            *transformer(data[index]),
                            config = config,
                            layout = layoutWithHeight(plotHeight)
                        )
                    }
                )

                hoverDiv
            }

            fun doTiling() {
                val aspect = (window.innerWidth - modalWidthMargin).toDouble() / (window.innerHeight - modalHeightMargin)
                val tiling = calculateOptimalTilingGivenAspect(tileCount, aspect)

                val tilesHorizontal = tiling.width
                val tilesVertical = tiling.height

                if (lockAspectRatio) this@div.setStyle("aspect-ratio", "$tilesHorizontal/$tilesVertical")

                val widthPercent = 100.0 / tilesHorizontal
                val heightPercent = 100.0 / tilesVertical

                batch {
                    for (y in 0 until tilesVertical) {
                        for (x in 0 until tilesHorizontal) {
                            val index = y * tilesHorizontal + x
                            if (index >= tileCount) break

                            hoverDivs[index].setSizeAndPosition(
                                widthPercent * x,
                                heightPercent * y,
                                widthPercent,
                                heightPercent
                            )
                        }
                    }
                }
            }

            doTiling()
            window.addEventListener("resize", {
                doTiling()
                redrawPlots()
            })
        }

        redrawPlots = {
            reloadablePlots.forEach { it.replot() }
        }
    }

    class PlotDiv(myWidth: Double, myHeight: Double): Div(classes = setOf("modal-selection-plot")) {
        init {
            width = CssSize(myWidth, UNIT.perc)
            height = CssSize(myHeight, UNIT.perc)
        }
    }

    class HoverSelectorDiv(
        myLeft: Double,
        myTop: Double,
        myWidth: Double,
        myHeight: Double
    ) : Div(classes = setOf("modal-selection-div")) {
        init {
            setSizeAndPosition(myLeft, myTop, myWidth, myHeight)
        }

        fun setSizeAndPosition(
            myLeft: Double,
            myTop: Double,
            myWidth: Double,
            myHeight: Double
        ) {
            left = CssSize(myLeft, UNIT.perc)
            top = CssSize(myTop, UNIT.perc)
            width = CssSize(myWidth, UNIT.perc)
            height = CssSize(myHeight, UNIT.perc)
        }
    }
}

class MotionPlotSelectorModal: PlotGridSelectorModal<MotionData>(
    "Select a tilt angle to view",
    transformer = {
        arrayOf(
            jsObject {
                x = it.x.toTypedArray()
                y = it.y.toTypedArray()
                type = "scatter"
                mode = "lines+markers"
                marker = jsObject {
                    color = IntArray(it.x.size) { it }
                }
            }
        )
    },
    config = jsObject {
        responsive = true
        displayModeBar = false
    },
    lockAspectRatio = false,
    layout = jsObject {
        autosize = true
        margin = jsObject {
            l = 30
            r = 30
            b = 30
            t = 30
        }
        showlegend = false
        yaxis = jsObject {
            scaleanchor = "x"
            fixedrange = true
        }
        xaxis = jsObject {
            fixedrange = true
        }
    }
)

class CTF1DPlotSelectorModal: PlotGridSelectorModal<AvgRotData>(
    "Select a tilt angle to view",
    transformer = {

        val avgrot = it

        // find the index of the min res (or the closest sample to it)
        val minFreq = 1.0/avgrot.minRes
        val iMinRes = avgrot.spatialFreq
            .withIndex()
            .minByOrNull { (_, res) -> abs(res - minFreq) }
            ?.index
            ?: 0

        val count = avgrot.spatialFreq.size
        val spatialFreq = avgrot.spatialFreq.subList(iMinRes, count).toTypedArray()

        arrayOf(jsObject {
            x = spatialFreq
            y = avgrot.avgRot.subList(iMinRes, count).toTypedArray()
            mode = "lines"
            name = "Radial average"
            showlegend = false
            line = jsObject {
                color = Palette.red
                width = 1
            }
        },
            jsObject {
                x = spatialFreq
                y = avgrot.ctfFit.subList(iMinRes, count).toTypedArray()
                mode = "lines"
                name = "Estimated CTF"
                showlegend = false
                line = jsObject {
                    color = Palette.green
                    width = 1
                }
            },
            jsObject {
                x = spatialFreq
                y = avgrot.crossCorrelation.subList(iMinRes, count).toTypedArray()
                mode = "lines"
                name = "Quality Fit"
                showlegend = false
                line = jsObject {
                    color = Palette.blue
                    width = 1
                }
            })

    },
    layout = jsObject {
        autosize = true
        yaxis = jsObject {
            range = arrayOf(0.0, 1.2)
            fixedrange = true
        }
        xaxis = jsObject {
            fixedrange = true
        }
        margin = jsObject {
            l = 30
            r = 30
            b = 30
            t = 30
        }
    },
    config = jsObject {
        responsive = true
        displayModeBar = false
    },
    lockAspectRatio = false
)
