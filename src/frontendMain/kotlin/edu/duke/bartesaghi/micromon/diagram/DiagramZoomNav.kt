package edu.duke.bartesaghi.micromon.diagram

import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import kotlinx.browser.document
import kotlinx.dom.addClass
import kotlinx.dom.removeClass
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.MouseEvent
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt


/**
 * Floating minimap + zoom controls overlaid on the project diagram canvas.
 * Built with raw DOM (not KVision) so mounting it does not re-reconcile the
 * React-managed diagram canvas and wipe the project view.
 */
class DiagramZoomNav(
	private val diagram: Diagram
) {

	val root: HTMLElement = document.createElement("div") as HTMLElement

	private val zoomLabel: HTMLElement
	private val mapElem: HTMLElement
	private val nodesLayer: HTMLElement
	private val viewportElem: HTMLElement

	/** World AABB currently mapped into the minimap (padded). */
	private var worldLeft = 0.0
	private var worldTop = 0.0
	private var worldWidth = 1.0
	private var worldHeight = 1.0

	private var mapWidth = 1.0
	private var mapHeight = 1.0

	private var dragStartClientX = 0.0
	private var dragStartClientY = 0.0
	private var dragStartOffsetX = 0.0
	private var dragStartOffsetY = 0.0
	private var dragging = false

	/**
	 * Raw JS function refs so window add/removeEventListener always match.
	 * Kotlin SAM wrappers are not reliable for removeEventListener.
	 */
	private val onWinMouseMove: dynamic = fun(e: dynamic) {
		if (!dragging) return
		val zoom = diagram.zoomFactor.coerceAtLeast(0.01)
		val dx = (e.clientX as Number).toDouble() - dragStartClientX
		val dy = (e.clientY as Number).toDouble() - dragStartClientY
		val worldDx = dx / mapWidth * worldWidth
		val worldDy = dy / mapHeight * worldHeight
		diagram.setOffset(
			dragStartOffsetX - worldDx * zoom,
			dragStartOffsetY - worldDy * zoom
		)
	}

	private val onWinMouseUp: dynamic = fun(_: dynamic) {
		endViewportDrag()
	}

	init {
		root.addClass("diagram-zoom-nav")

		// Stop diagram from seeing nav presses/clicks. Do not block move/up —
		// window-level drag listeners need those while the cursor is over the nav.
		fun stop(e: Event) {
			e.stopPropagation()
		}
		root.addEventListener("mousedown", ::stop)
		root.addEventListener("pointerdown", ::stop)
		root.addEventListener("wheel", ::stop)
		root.addEventListener("click", ::stop)
		root.addEventListener("dblclick", ::stop)
		root.addEventListener("contextmenu", { e: Event ->
			e.preventDefault()
			e.stopPropagation()
		})

		val controls = document.createElement("div") as HTMLElement
		controls.addClass("diagram-zoom-nav-controls")
		controls.appendChild(navButton("fas fa-search-minus", "Zoom out") {
			diagram.zoomBy(1.0 / ZOOM_STEP)
		})
		zoomLabel = document.createElement("span") as HTMLElement
		zoomLabel.addClass("diagram-zoom-nav-pct")
		zoomLabel.textContent = "100%"
		controls.appendChild(zoomLabel)
		controls.appendChild(navButton("fas fa-search-plus", "Zoom in") {
			diagram.zoomBy(ZOOM_STEP)
		})
		controls.appendChild(navButton("fas fa-expand", "Fit all blocks") {
			diagram.zoomOutToFitNodes()
		})
		root.appendChild(controls)

		mapElem = document.createElement("div") as HTMLElement
		mapElem.addClass("diagram-zoom-nav-map")
		nodesLayer = document.createElement("div") as HTMLElement
		nodesLayer.addClass("diagram-zoom-nav-nodes")
		viewportElem = document.createElement("div") as HTMLElement
		viewportElem.addClass("diagram-zoom-nav-viewport")
		mapElem.appendChild(nodesLayer)
		mapElem.appendChild(viewportElem)
		root.appendChild(mapElem)

		mapElem.addEventListener("mousedown", { e: Event ->
			e.stopPropagation()
			e.preventDefault()
			val me = e as MouseEvent
			val target = me.target as? HTMLElement
			val onViewport = target != null && (target === viewportElem || viewportElem.contains(target))
			if (!onViewport) {
				centerOnMapPoint(me)
			}
			beginViewportDrag(me)
		})
	}

	private fun navButton(iconClass: String, title: String, onClick: () -> Unit): HTMLElement {
		val btn = document.createElement("button") as HTMLElement
		btn.addClass("diagram-zoom-nav-btn")
		btn.addClass("btn")
		btn.addClass("btn-sm")
		btn.addClass("btn-light")
		btn.setAttribute("type", "button")
		btn.setAttribute("title", title)
		val icon = document.createElement("i") as HTMLElement
		iconClass.split(" ").forEach { icon.addClass(it) }
		btn.appendChild(icon)
		btn.addEventListener("click", { e: Event ->
			e.stopPropagation()
			e.preventDefault()
			onClick()
		})
		return btn
	}

	private fun beginViewportDrag(me: MouseEvent) {
		endViewportDrag()
		dragging = true
		root.addClass("dragging")
		dragStartClientX = me.clientX.toDouble()
		dragStartClientY = me.clientY.toDouble()
		dragStartOffsetX = diagram.offsetX
		dragStartOffsetY = diagram.offsetY
		syncMapSize()

		// Use window + capture via raw JS. Document/Kotlin listeners were not
		// receiving moves while the cursor stayed over the minimap.
		val win = kotlinx.browser.window.asDynamic()
		win.addEventListener("mousemove", onWinMouseMove, true)
		win.addEventListener("mouseup", onWinMouseUp, true)
	}

	private fun endViewportDrag() {
		dragging = false
		root.removeClass("dragging")
		val win = kotlinx.browser.window.asDynamic()
		win.removeEventListener("mousemove", onWinMouseMove, true)
		win.removeEventListener("mouseup", onWinMouseUp, true)
	}

	private fun centerOnMapPoint(me: MouseEvent) {
		syncMapSize()
		val rect = mapElem.getBoundingClientRect()
		// clientLeft/Top skip the map border so hit-testing matches the
		// content box used by absolutely positioned children.
		val mx = ((me.clientX.toDouble() - rect.left.toDouble() - mapElem.clientLeft) / mapWidth)
			.coerceIn(0.0, 1.0)
		val my = ((me.clientY.toDouble() - rect.top.toDouble() - mapElem.clientTop) / mapHeight)
			.coerceIn(0.0, 1.0)
		val worldX = worldLeft + mx * worldWidth
		val worldY = worldTop + my * worldHeight
		diagram.centerOnWorld(worldX, worldY)
		dragStartOffsetX = diagram.offsetX
		dragStartOffsetY = diagram.offsetY
		dragStartClientX = me.clientX.toDouble()
		dragStartClientY = me.clientY.toDouble()
	}

	private fun syncMapSize() {
		// clientWidth/Height exclude the map border; getBoundingClientRect does
		// not. Using the border box made the viewport a few px taller than the
		// positioning area, so overflow:hidden clipped its bottom edge.
		mapWidth = mapElem.clientWidth.toDouble().takeIf { w -> w > 0 } ?: 168.0
		mapHeight = mapElem.clientHeight.toDouble().takeIf { h -> h > 0 } ?: 110.0
	}

	fun refreshNav() {
		zoomLabel.textContent = "${diagram.zoomPercent.roundToInt()}%"

		val canvasW = diagram.canvasWidth
		val canvasH = diagram.canvasHeight
		if (canvasW <= 0.0 || canvasH <= 0.0) return

		syncMapSize()

		val nodeList = diagram.nodes().toList()
		val zoom = diagram.zoomFactor.coerceAtLeast(0.01)
		val viewLeft = -diagram.offsetX / zoom
		val viewTop = -diagram.offsetY / zoom
		val viewW = canvasW / zoom
		val viewH = canvasH / zoom

		// Bounds are anchored to content (and min-sized to the viewport
		// dimensions), never to the viewport's pan position — otherwise dragging
		// the blue box changes world scale and the box appears to resize.
		val bounds = worldBounds(nodeList, viewLeft, viewTop, viewW, viewH)
			.expandToMin(viewW, viewH)
			.fitToMapAspect(mapWidth, mapHeight)
		worldLeft = bounds.left
		worldTop = bounds.top
		worldWidth = bounds.width
		worldHeight = bounds.height

		nodesLayer.innerHTML = ""
		for (node in nodeList) {
			val nw = max(node.model.width.toDouble(), 40.0)
			val nh = max(node.model.height.toDouble(), 24.0)
			val left = ((node.x - worldLeft) / worldWidth) * mapWidth
			val top = ((node.y - worldTop) / worldHeight) * mapHeight
			val w = (nw / worldWidth) * mapWidth
			val h = (nh / worldHeight) * mapHeight
			val nodeEl = document.createElement("div") as HTMLElement
			nodeEl.addClass("diagram-zoom-nav-node")
			if (node.selected) nodeEl.addClass("selected")
			nodeEl.style.left = "${left}px"
			nodeEl.style.top = "${top}px"
			nodeEl.style.width = "${max(w, 2.0)}px"
			nodeEl.style.height = "${max(h, 2.0)}px"
			nodesLayer.appendChild(nodeEl)
		}

		val vpLeft = ((viewLeft - worldLeft) / worldWidth) * mapWidth
		val vpTop = ((viewTop - worldTop) / worldHeight) * mapHeight
		val vpW = (viewW / worldWidth) * mapWidth
		val vpH = (viewH / worldHeight) * mapHeight

		viewportElem.style.left = "${vpLeft}px"
		viewportElem.style.top = "${vpTop}px"
		viewportElem.style.width = "${max(vpW, 8.0)}px"
		viewportElem.style.height = "${max(vpH, 8.0)}px"
	}

	private data class WorldRect(val left: Double, val top: Double, val width: Double, val height: Double) {
		/**
		 * Grow width/height so the rect is at least minW x minH, keeping the
		 * top-left fixed (expand right/down only). Centering would invent empty
		 * space above the blocks and leave a gap above the blue viewport when
		 * the canvas shows content at the top.
		 */
		fun expandToMin(minW: Double, minH: Double): WorldRect {
			return copy(width = max(width, minW), height = max(height, minH))
		}

		/**
		 * Expand the shorter axis so world aspect matches the map, padding only
		 * right/down so content stays top-left anchored.
		 */
		fun fitToMapAspect(mapW: Double, mapH: Double): WorldRect {
			val mapAspect = mapW / mapH.coerceAtLeast(1.0)
			val worldAspect = width / height
			return when {
				worldAspect > mapAspect -> copy(height = width / mapAspect)
				worldAspect < mapAspect -> copy(width = height * mapAspect)
				else -> this
			}
		}
	}

	private fun worldBounds(
		nodes: List<Node>,
		viewLeft: Double,
		viewTop: Double,
		viewW: Double,
		viewH: Double
	): WorldRect {
		if (nodes.isEmpty()) {
			// No content to anchor; pin the map to the current view.
			return WorldRect(viewLeft, viewTop, max(viewW, 1.0), max(viewH, 1.0))
		}

		var minX = Double.POSITIVE_INFINITY
		var minY = Double.POSITIVE_INFINITY
		var maxX = Double.NEGATIVE_INFINITY
		var maxY = Double.NEGATIVE_INFINITY
		for (node in nodes) {
			val nw = max(node.model.width.toDouble(), 40.0)
			val nh = max(node.model.height.toDouble(), 24.0)
			minX = min(minX, node.x)
			minY = min(minY, node.y)
			maxX = max(maxX, node.x + nw)
			maxY = max(maxY, node.y + nh)
		}

		val pad = 40.0
		return WorldRect(
			minX - pad,
			minY - pad,
			max(maxX - minX + pad * 2, 1.0),
			max(maxY - minY + pad * 2, 1.0)
		)
	}

	companion object {
		private const val ZOOM_STEP = 1.25
	}
}
