package edu.duke.bartesaghi.micromon.diagram

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.childElements
import edu.duke.bartesaghi.micromon.components.BlockPageTab
import edu.duke.bartesaghi.micromon.components.BlockPaths
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.diagram.nodes.deduplicate
import edu.duke.bartesaghi.micromon.services.JobPosition
import edu.duke.bartesaghi.micromon.services.Services
import js.getHTMLElement
import js.getHTMLElementOrThrow
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.allSized
import js.react.ReactDOM
import js.reactdiagrams.*
import kotlinext.js.jsObject
import io.kvision.core.Container
import io.kvision.html.Div
import js.values
import kotlinx.browser.window
import kotlinx.dom.addClass
import org.w3c.dom.HTMLDivElement
import org.w3c.dom.HTMLElement
import kotlin.js.console
import kotlin.math.pow


/**
 * Job ids created from a block page that should be auto-placed once the project
 * canvas loads. Placement on the hidden block-view diagram does not match the
 * project canvas (missing nodes, (0,0) model positions, unwired links).
 */
object PendingBlockPlacement {
	data class Request(
		val jobId: String,
		val upstreamJobIds: List<String>,
		val copySourceJobId: String?,
	)

	private val requests = ArrayList<Request>()

	fun enqueue(jobId: String, upstreamJobIds: List<String> = emptyList(), copySourceJobId: String? = null) {
		requests.add(Request(jobId, upstreamJobIds, copySourceJobId))
	}

	fun consume(): List<Request> {
		val out = requests.toList()
		requests.clear()
		return out
	}
}


class Diagram(
	private val host: Container,
	private val enableZoomNav: Boolean = true
): Div(classes = setOf("diagram")) {

	companion object {

		private val nodeTypes: MutableSet<MicromonDiagrams.NodeType> = HashSet()

		private const val MIN_ZOOM = 0.1
		private const val MAX_ZOOM = 4.0

		/** How far below a snug fit [zoomToNode] stops, so the block's neighbors stay in view too. */
		private const val ZOOM_TO_NODE_SCALE = 0.7

		private const val NODE_FLASH_CLASS = "diagram-node-flash"
		/** Just past the end of the CSS pulses, so the class goes away once they have played out. */
		private const val NODE_FLASH_MS = 2300

		fun register(nodeType: MicromonDiagrams.NodeType) {
			nodeTypes.add(nodeType)
		}

		private fun easeInOutCubic(t: Double): Double =
			if (t < 0.5) {
				4.0*t*t*t
			} else {
				1.0 - (-2.0*t + 2.0).pow(3.0)/2.0
			}

		private fun prefersReducedMotion(): Boolean =
			try {
				window.matchMedia("(prefers-reduced-motion: reduce)").matches
			} catch (_: Throwable) {
				false
			}
	}

	init {
		// add to the DOM immediately
		host.add(this)
	}

	val elem = getHTMLElementOrThrow()

	private val model = ReactDiagrams.DiagramModel()
	private var titleMousedNode: Node? = null
	private var oldNodePositions: Map<String,Node.Pos>? = null

	data class MovedNode(
		val node: Node,
		val oldPos: Node.Pos,
		val newPos: Node.Pos,
	)

	private val engine = ReactDiagrams.default(jsObject {

		// don't register the default zoom action, since it uses the opposite directons
		// one would expect from eg map apps. We'll have to register our own zoom action
		// to override the defaults
		registerDefaultZoomCanvasAction = false

		// don't let the backspace/delete keys delete nodes by default
		registerDefaultDeleteItemsAction = false

	}).apply {

		setModel(model)

		MicromonDiagrams.configureDiagramInteractions(this)

		// register our "inverted" zoom action here
		eventBus.registerAction(ReactCanvasCore.ZoomCanvasAction(jsObject {
			inverseZoom = true
		}))

		val canvas = ReactCanvasCore.CanvasWidget.create(jsObject {
			this.engine = this@apply
		})
		ReactDOM.render(canvas, elem)

		// try to capture drag-release events
		var oldStateName: String? = null
		getStateMachine().registerListener(jsObject {
			eventDidFire = handler@{ event ->
				if (event.function == "stateChanged") {

					// react-diagram's types are a bit of a mess,
					// so the best we can do is hope this cast is correct
					@Suppress("UNCHECKED_CAST_TO_EXTERNAL_INTERFACE", "UNCHECKED_CAST")
					event as ReactCanvasCore.StateChangedEvent

					val stateName = event.newState.options.name

					// look for a transition into the move-items state
					if (stateName == "move-items") {

						// record all the node positions
						oldNodePositions = nodes().associate { it.jobId to it.pos }
					}

					// look for a transition out of the move-items state to signal the end of a drag-n-drop
					if (oldStateName == "move-items" && stateName != "move-items") {
						oldNodePositions?.let { handleDragEnd(it) }
						oldNodePositions = null
					}

					oldStateName = stateName
				}
			}
		})
	}

	val stageContainerElem: HTMLElement =
		elem
			.childElements.find { it is HTMLDivElement }
			?: throw NoSuchElementException("no stage container for diagram")

	val stageElem: HTMLElement =
		// it's the first div inside the first div
		// sadly, there are no other identifying attributes... =( blame ReactJS
		stageContainerElem
			.childElements.find { it is HTMLDivElement }
			?: throw NoSuchElementException("no stage for diagram")

	init {
		// apply styles to the stage
		stageContainerElem.addClass("stage-container")
		stageElem.addClass("stage")

		// right-drag is used for area selection; suppress the browser context menu
		elem.addEventListener("contextmenu", { e: dynamic ->
			e.preventDefault()
		})
		// Canvas pan/move must not start a native text or image selection.
		elem.addEventListener("selectstart", { e: dynamic ->
			e.preventDefault()
		})
		elem.addEventListener("dragstart", { e: dynamic ->
			e.preventDefault()
		})

		MicromonDiagrams.setSelectionChangedHandler {
			update()
			onSelectionChanged(nodes().filter { it.selected })
		}
	}

	private val registeredNodeTypes = HashSet<MicromonDiagrams.NodeType>()

	/** indexed by node model id */
	private val nodes = HashMap<String,Node>()

	/** indexed by job id */
	private val nodesByJobId = HashMap<String,Node>()

	/** Nodes waiting for [place] / [placeNear]; excluded from overlap checks so (0,0) defaults do not block batch layout. */
	private val awaitingPlacement = HashSet<Node>()

	private var updateSuspendCount = 0
	private var updatePending = false
	private var zoomNavRaf: Int? = null
	/** Frame request driving [animateToNode], if an animation is in flight. */
	private var viewAnimationRaf: Int? = null
	private var flashElem: HTMLElement? = null
	private var flashTimeout: Int? = null

	fun nodes(): Iterable<Node> = nodes.values

	fun nodeCount(): Int = nodes.size

	fun findNode(jobId: String): Node? =
		nodesByJobId[jobId]

	fun findNode(nodeModel: ReactDiagrams.NodeModel): Node? =
		nodes[nodeModel.getID()]

	fun addNode(node: Node) {

		// register factories if needed
		if (node.model.type !in registeredNodeTypes) {
			MicromonDiagrams.registerNodeFactory(engine, node.model.type)
			registeredNodeTypes.add(node.model.type)
		}

		model.addNode(node.model)

		nodes[node.model.getID()] = node
		nodesByJobId[node.jobId] = node

		// add title mouse listeners
		node.model.onTitleMouseDown = {
			titleMousedNode = node
		}
		node.model.onTitleDoubleClick = {
			BlockPaths.go(node.project, node.baseJob.jobId, BlockPageTab.Parameters)
		}

		node.model.registerListener(jsObject {
			eventDidFire = { event ->
				when (event.function) {
					"positionChanged" -> {

						// is this the dragging node?
						if (node == titleMousedNode) {
							oldNodePositions?.let { handleDrag(it, node) }
						}
					}
				}
			}
		})
	}

	private fun handleDrag(oldNodePositions: Map<String,Node.Pos>, node: Node) {

		val otherSelectedNodes = nodes.values
			.filter { it.selected && it !== node }
			.takeIf { it.isNotEmpty() }
			?: return

		// calculate the delta for the dragging node
		val oldPos = oldNodePositions[node.jobId]
			?: return
		val dx = node.x - oldPos.x
		val dy = node.y - oldPos.y

		// apply the same delta to the other nodes
		for (otherNode in otherSelectedNodes) {
			val otherOldPos = oldNodePositions[otherNode.jobId]
				?: continue
			otherNode.pos = Node.Pos(
				x = otherOldPos.x + dx,
				y = otherOldPos.y + dy
			)
		}
	}

	private fun handleDragEnd(oldNodePositions: Map<String,Node.Pos>) {

		// which nodes, if any, changed?
		val changed = ArrayList<MovedNode>()
		for (node in nodes()) {
			val oldPos = oldNodePositions[node.jobId]
				?: continue
			val newPos = node.pos
			if (newPos != oldPos) {
				node.baseJob.common.x = newPos.x
				node.baseJob.common.y = newPos.y
				changed.add(MovedNode(node, oldPos, newPos))
			}
		}

		// if any nodes moved, send a drag up event
		if (changed.isNotEmpty()) {
			onDragged(changed)
			return
		}

		// otherwise, look for node title mouse events
		val titleMousedNode = titleMousedNode
		if (titleMousedNode != null) {
			this.titleMousedNode = null

			// toggle the selection
			titleMousedNode.selected = !titleMousedNode.selected
			update()

			val selectedNodes = nodes.values
				.filter { it.selected }
				.toList()
			onSelectionChanged(selectedNodes)
		}
	}

	fun removeNode(node: Node) {
		model.removeNode(node.model)
		nodes.remove(node.model.getID())
		nodesByJobId.remove(node.jobId)
		awaitingPlacement.remove(node)
	}

	private fun settledNodes(except: Node): Iterable<Node> =
		nodes.values.filter { it !== except && it !in awaitingPlacement }

	fun addLink(link: ReactDiagrams.LinkModel) {

		// Soft-chip design: stroke matches circular port dots
		val linkDyn = link.asDynamic()
		if (linkDyn.setColor != null) {
			linkDyn.setColor("#007bff")
		}
		if (linkDyn.setWidth != null) {
			linkDyn.setWidth(2)
		}

		// HACKHACK: force the link model to use the correct port points
		// react diagrams is supposed to do this automatically, but for some reason, it's not. maybe bug?
		listOf(link.getSourcePort(), link.getTargetPort())
			.mapNotNull { it }
			.forEach { port ->
				link.getPointForPort(port).setPosition(port.getCenter())

				// "lock" the links so we can't edit them with the mouse
				link.setLocked(true)
			}

		model.addLink(link)
	}

	fun removeLink(link: ReactDiagrams.LinkModel) {
		model.removeLink(link)
	}

	fun place(node: Node, upstream: List<Node> = resolveUpstream(node), onPlaced: (() -> Unit)? = null) {
		applyPlacement(
			node,
			DiagramLayout.place(node, settledNodes(node), upstream),
			onPlaced,
		)
	}

	fun placeNear(node: Node, preferred: Node.Pos, onPlaced: (() -> Unit)? = null) {
		applyPlacement(
			node,
			DiagramLayout.placeNear(node, settledNodes(node), preferred),
			onPlaced,
		)
	}

	fun placeCopy(node: Node, source: Node) {
		applyPlacement(node, DiagramLayout.placeCopy(node, settledNodes(node), source), onPlaced = null)
	}

	/**
	 * Place [members] as one collection: each copy keeps the same offset from
	 * the others as its [Node] source did. The set is shifted together into
	 * the nearest open slot (preferring immediately to the right).
	 */
	fun placeSet(
		members: List<Pair<Node, Node>>,
		preferredOrigin: Node.Pos? = null,
		onPlaced: (() -> Unit)? = null,
	) {
		if (members.isEmpty()) {
			onPlaced?.invoke()
			return
		}
		val copies = members.map { it.first }.toSet()
		val sources = members.map { it.second }
		val offset = DiagramLayout.placeSet(
			sources,
			nodes.values.filter { it !in copies },
			preferredOrigin = preferredOrigin,
		)
		for ((copy, source) in members) {
			val newPos = Node.Pos(source.layoutX + offset.x, source.layoutY + offset.y)
			copy.pos = newPos
			copy.baseJob.common.x = newPos.x
			copy.baseJob.common.y = newPos.y
		}
		update()

		AppScope.launch {
			try {
				Services.projects.positionJobs(members.map { (copy, _) ->
					JobPosition(copy.jobId, copy.x, copy.y)
				})
			} finally {
				onPlaced?.invoke()
			}
		}
	}

	/**
	 * Place newly created nodes as one collection, the same way a multi-block
	 * copy keeps relative positions. First lays the nodes out among themselves
	 * (as if the canvas were empty), then translates that set into one open
	 * slot. Standalone imports sit just below the existing graph; when
	 * [downstreamOf] is set, the set sits to the right of that block.
	 */
	fun placeNewSet(
		members: List<Node>,
		downstreamOf: Node? = null,
		root: Node? = null,
		onPlaced: (() -> Unit)? = null,
	) {
		if (members.isEmpty()) {
			onPlaced?.invoke()
			return
		}
		val memberSet = members.toSet()
		val laidOut = ArrayList<Node>()
		for (node in members) {
			val upstream = resolveUpstream(node).filter { it in memberSet }
			val pos = DiagramLayout.place(node, laidOut, upstream)
			node.pos = pos
			node.baseJob.common.x = pos.x
			node.baseJob.common.y = pos.y
			laidOut.add(node)
		}
		val occupied = nodes.values.filter { it !in memberSet }
		val origin = if (downstreamOf != null) {
			val attachRoot = root
				?: members.firstOrNull { resolveUpstream(it).any { up -> up.jobId == downstreamOf.jobId } }
				?: members.first()
			DiagramLayout.originRightOf(downstreamOf, members, attachRoot)
		} else {
			DiagramLayout.originBelowOccupied(occupied, members)
		}
		placeSet(members.map { it to it }, preferredOrigin = origin, onPlaced = onPlaced)
	}

	/**
	 * Prefer live links; if they are not registered yet (common on the hidden
	 * block-view diagram), fall back to the job's saved input pointers.
	 */
	fun resolveUpstream(node: Node): List<Node> {
		val fromLinks = node.getUpstreamNodes()
		if (fromLinks.isNotEmpty()) {
			return fromLinks
		}
		return node.baseJob.common.inputs.values
			.mapNotNull { it?.jobId }
			.distinct()
			.mapNotNull { findNode(it) }
	}

	/**
	 * Layout does not wait for DOM measurement. Block-view creation enqueues a
	 * job id and the project canvas places it after a fresh load so both paths
	 * share the same node set, coordinates, and links.
	 */
	private fun applyPlacement(node: Node, newPos: Node.Pos, onPlaced: (() -> Unit)?) {
		awaitingPlacement.add(node)
		node.pos = newPos
		node.baseJob.common.x = newPos.x
		node.baseJob.common.y = newPos.y
		awaitingPlacement.remove(node)
		update()

		AppScope.launch {
			try {
				Services.projects.positionJobs(listOf(
					JobPosition(node.jobId, node.x, node.y)
				))
			} finally {
				onPlaced?.invoke()
			}
		}
	}

	fun zoomOutToFitNodes() {

		cancelViewAnimation()

		val boxes = nodes()
			.map { it.model.getBoundingBox() }
			.toTypedArray()
		if (boxes.isEmpty()) {
			update()
			return
		}

		// sadly, the built-in version doesn't do what we want
		//engine.zoomToFitNodes(10)

		// so compute an axis-aligned bounding box over all the nodes
		@Suppress("UNCHECKED_CAST")
		var aabb = Geometry.Polygon.boundingBoxFromPolygons(boxes as Array<Geometry.Polygon>)

		// pad the box a bit
		val pad = 50.0
		aabb = Geometry.Rectangle(
			aabb.getTopLeft().x.toDouble() - pad,
			aabb.getTopLeft().y.toDouble() - pad,
			aabb.getWidth().toDouble() + pad*2,
			aabb.getHeight().toDouble() + pad*2
		)

		val canvas = engine.getCanvas()

		// calculate the zoom that fits everything on the canvas
		var zoom = listOf(
			canvas.clientWidth / aabb.getWidth().toDouble(),
			canvas.clientHeight / aabb.getHeight().toDouble()
		).minOrNull()!!

		// don't zoom in, only zoom out
		if (zoom > 1.0) {
			zoom = 1.0
		}

		model.setZoomLevel(zoom*100)

		// calculate the offset
		model.setOffset(
			-aabb.getTopLeft().x.toDouble()*zoom,
			-aabb.getTopLeft().y.toDouble()*zoom,
		)

		update()
	}

	/** Zoom factor where 1.0 == 100%. */
	val zoomFactor: Double
		get() = model.getZoomLevel().toDouble() / 100.0

	val zoomPercent: Double
		get() = model.getZoomLevel().toDouble()

	val offsetX: Double
		get() = model.getOffsetX().toDouble()

	val offsetY: Double
		get() = model.getOffsetY().toDouble()

	val canvasWidth: Double
		get() = try {
			engine.getCanvas().clientWidth.toDouble()
		} catch (_: Throwable) {
			0.0
		}

	val canvasHeight: Double
		get() = try {
			engine.getCanvas().clientHeight.toDouble()
		} catch (_: Throwable) {
			0.0
		}

	fun setOffset(x: Double, y: Double) {
		cancelViewAnimation()
		model.setOffset(x, y)
		update()
	}

	/** Multiply the current zoom, keeping the viewport center fixed in world space. */
	fun zoomBy(factor: Double) {
		cancelViewAnimation()
		val oldZoom = zoomFactor.coerceAtLeast(0.01)
		val newZoom = (oldZoom * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
		if (newZoom == oldZoom) {
			refreshZoomNav()
			return
		}

		val cx = canvasWidth / 2.0
		val cy = canvasHeight / 2.0
		val worldX = (cx - offsetX) / oldZoom
		val worldY = (cy - offsetY) / oldZoom

		model.setZoomLevel(newZoom * 100.0)
		model.setOffset(
			cx - worldX * newZoom,
			cy - worldY * newZoom
		)
		update()
	}

	/** Center the viewport on a world-space point. */
	fun centerOnWorld(worldX: Double, worldY: Double) {
		cancelViewAnimation()
		val zoom = zoomFactor.coerceAtLeast(0.01)
		model.setOffset(
			canvasWidth / 2.0 - worldX * zoom,
			canvasHeight / 2.0 - worldY * zoom
		)
		update()
	}

	/** A viewport framing: which world-space point sits in the middle of the canvas, at what zoom. */
	private class View(
		val zoom: Double,
		val worldX: Double,
		val worldY: Double,
	)

	/**
	 * Framing that centers [node] at a readable zoom, pulled back from a snug fit so the
	 * blocks around it stay visible and one card never fills the canvas.
	 */
	private fun nodeView(node: Node): View =
		nodesView(listOf(node))

	/** Like [nodeView], for the box around all of [nodes] (at least one). */
	private fun nodesView(nodes: List<Node>): View {
		val pad = 80.0
		var left = Double.POSITIVE_INFINITY
		var top = Double.POSITIVE_INFINITY
		var right = Double.NEGATIVE_INFINITY
		var bottom = Double.NEGATIVE_INFINITY
		for (node in nodes) {
			val box = try {
				node.model.getBoundingBox()
			} catch (_: Throwable) {
				null
			}
			val width = maxOf(
				box?.getWidth()?.toDouble() ?: 0.0,
				node.model.width.toDouble(),
				40.0
			)
			val height = maxOf(
				box?.getHeight()?.toDouble() ?: 0.0,
				node.model.height.toDouble(),
				24.0
			)
			val x = box?.getTopLeft()?.x?.toDouble() ?: node.x
			val y = box?.getTopLeft()?.y?.toDouble() ?: node.y
			left = minOf(left, x)
			top = minOf(top, y)
			right = maxOf(right, x + width)
			bottom = maxOf(bottom, y + height)
		}
		val width = right - left
		val height = bottom - top

		val canvasW = canvasWidth
		val canvasH = canvasHeight
		val fit = if (canvasW > 0.0 && canvasH > 0.0) {
			minOf(canvasW / (width + pad * 2.0), canvasH / (height + pad * 2.0), 1.0)
		} else {
			1.0
		}

		return View(
			zoom = (fit * ZOOM_TO_NODE_SCALE).coerceIn(MIN_ZOOM, MAX_ZOOM),
			worldX = left + width / 2.0,
			worldY = top + height / 2.0,
		)
	}

	private fun applyView(view: View) {
		model.setZoomLevel(view.zoom * 100.0)
		model.setOffset(
			canvasWidth / 2.0 - view.worldX * view.zoom,
			canvasHeight / 2.0 - view.worldY * view.zoom
		)
		update()
	}

	/** The framing showing right now. */
	private fun currentView(): View? {
		val zoom = zoomFactor
		val canvasW = canvasWidth
		val canvasH = canvasHeight
		if (zoom <= 0.0 || canvasW <= 0.0 || canvasH <= 0.0) {
			return null
		}
		return View(
			zoom = zoom,
			worldX = (canvasW / 2.0 - offsetX) / zoom,
			worldY = (canvasH / 2.0 - offsetY) / zoom,
		)
	}

	fun cancelViewAnimation() {
		viewAnimationRaf?.let { window.cancelAnimationFrame(it) }
		viewAnimationRaf = null
	}

	/** Jump straight to the framing that centers [node]. */
	fun zoomToNode(node: Node) {
		cancelViewAnimation()
		applyView(nodeView(node))
	}

	/**
	 * Pan and zoom to [node] over [durationMs], so it stays readable where the block came
	 * from and where it sits relative to the rest of the graph.
	 */
	fun animateToNode(node: Node, durationMs: Double = 500.0) =
		animateToView(nodeView(node), durationMs)

	private fun animateToView(to: View, durationMs: Double = 500.0) {

		cancelViewAnimation()

		val from = currentView()
		if (from == null || prefersReducedMotion()) {
			applyView(to)
			return
		}

		// zoom reads as a constant rate of change when interpolated geometrically, not linearly
		val zoomRatio = to.zoom / from.zoom
		var startMs: Double? = null

		fun frame(nowMs: Double) {

			val start = startMs
				?: nowMs.also { startMs = it }
			val progress = ((nowMs - start) / durationMs).coerceIn(0.0, 1.0)
			val eased = easeInOutCubic(progress)

			applyView(View(
				zoom = from.zoom * zoomRatio.pow(eased),
				worldX = from.worldX + (to.worldX - from.worldX) * eased,
				worldY = from.worldY + (to.worldY - from.worldY) * eased,
			))

			if (progress < 1.0) {
				viewAnimationRaf = window.requestAnimationFrame { frame(it) }
			} else {
				viewAnimationRaf = null
			}
		}

		viewAnimationRaf = window.requestAnimationFrame { frame(it) }
	}

	/** Whether any part of [node]'s card is inside the visible area of the canvas. */
	fun isNodeInView(node: Node): Boolean {

		val zoom = zoomFactor
		val canvasW = canvasWidth
		val canvasH = canvasHeight
		if (zoom <= 0.0 || canvasW <= 0.0 || canvasH <= 0.0) {
			return false
		}

		val box = try {
			node.model.getBoundingBox()
		} catch (_: Throwable) {
			null
		}
		val left = box?.getTopLeft()?.x?.toDouble() ?: node.x
		val top = box?.getTopLeft()?.y?.toDouble() ?: node.y
		val width = maxOf(box?.getWidth()?.toDouble() ?: 0.0, node.model.width.toDouble(), 1.0)
		val height = maxOf(box?.getHeight()?.toDouble() ?: 0.0, node.model.height.toDouble(), 1.0)

		val viewLeft = -offsetX/zoom
		val viewTop = -offsetY/zoom
		val viewRight = viewLeft + canvasW/zoom
		val viewBottom = viewTop + canvasH/zoom

		return left < viewRight
			&& left + width > viewLeft
			&& top < viewBottom
			&& top + height > viewTop
	}

	/** Pulse [node]'s card to point it out, leaving the viewport where it is. */
	fun flashNode(node: Node) {

		clearNodeFlash()

		val elem = node.getHTMLElement()
			?: return
		flashElem = elem

		// a frame between removing and adding the class restarts the animation,
		// so flashing the same node twice in a row still reads as two flashes
		window.requestAnimationFrame {
			elem.classList.add(NODE_FLASH_CLASS)
			flashTimeout = window.setTimeout({ clearNodeFlash() }, NODE_FLASH_MS)
		}
	}

	private fun clearNodeFlash() {
		flashTimeout?.let { window.clearTimeout(it) }
		flashTimeout = null
		flashElem?.classList?.remove(NODE_FLASH_CLASS)
		flashElem = null
	}

	/**
	 * Select just-created [nodes] and, once their cards are measured, center them at a
	 * readable zoom (the same framing as [zoomToNode]), not the whole project.
	 * [animate] glides there from the current view; otherwise it jumps.
	 */
	fun focusNewNodes(nodes: List<Node>, animate: Boolean = true) {
		if (nodes.isEmpty()) {
			return
		}
		val selected = nodes.toSet()
		for (n in nodes()) {
			n.selected = n in selected
		}
		update()
		onSelectionChanged(nodes)
		nodes.map { it.model }.allSized {
			if (nodes.any { nodesByJobId[it.jobId] !== it }) {
				// removed or replaced while waiting for the paint
				return@allSized
			}
			val view = nodesView(nodes)
			if (animate) {
				animateToView(view)
			} else {
				cancelViewAnimation()
				applyView(view)
			}
		}
	}

	/** Select [node] alone and notify selection listeners. */
	fun selectOnly(node: Node) {
		for (n in nodes()) {
			n.selected = n === node
		}
		update()
		onSelectionChanged(listOf(node))
	}

	private var zoomNav: DiagramZoomNav? = null

	private fun refreshZoomNav() {
		try {
			zoomNav?.refreshNav()
		} catch (t: Throwable) {
			console.error("diagram zoom nav refresh failed", t)
		}
	}

	private fun scheduleZoomNavRefresh() {
		if (zoomNav == null || zoomNavRaf != null) {
			return
		}
		zoomNavRaf = window.requestAnimationFrame {
			zoomNavRaf = null
			refreshZoomNav()
		}
	}

	fun beginUpdate() {
		updateSuspendCount++
	}

	fun endUpdate() {
		updateSuspendCount--
		if (updateSuspendCount <= 0) {
			updateSuspendCount = 0
			if (updatePending) {
				updatePending = false
				paint()
			}
		}
	}

	/**
	 * Suppress canvas/minimap paints until [block] returns, then paint once if
	 * anything called [update] in the meantime. Nested calls are counted.
	 */
	fun batch(block: () -> Unit) {
		beginUpdate()
		try {
			block()
		} finally {
			endUpdate()
		}
	}

	fun update() {
		if (updateSuspendCount > 0) {
			updatePending = true
			return
		}
		paint()
	}

	private fun paint() {
		engine.repaintCanvas()
		scheduleZoomNavRefresh()
	}

	var locked
		get() = model.isLocked()
		set(value) { model.setLocked(value) }

	/** An action registration system for diagram models */
	inner class Actions {

		inner class Registration(
			val unregister: () -> Unit
		)

		private inner class Handlers(val id: String) : Iterable<() -> Unit> {

			private val fns = ArrayList<() -> Unit>()

			fun register(fn: () -> Unit): Registration {

				// register the handler
				fns.add(fn)

				return Registration {

					// unregister the handler
					fns.remove(fn)

					// clear the handlers instance if this was the last fn
					if (fns.isEmpty()) {
						handlers.remove(id)
					}
				}
			}

			val size get() = fns.size

			override fun iterator() = fns.iterator()
		}

		private val handlers = HashMap<String,Handlers>()

		fun register(model: ReactCanvasCore.BaseModel, handler: () -> Unit) {
			val id = model.getID()
			handlers.getOrPut(id) { Handlers(id) }.register(handler)
		}

		fun handle(model: ReactCanvasCore.BaseModel?) {
			val id = model?.getID() ?: return
			handlers[id]?.forEach { it() }
		}
	}

	val onClick = Actions().apply {
		MicromonDiagrams.registerAction(engine, ReactCanvasCore.InputType.MOUSE_DOWN) { handle(it) }
	}

	var onDragged: (List<MovedNode>) -> Unit = {}

	/** only fires on changes initiated by the user, not by directly setting node.selected */
	var onSelectionChanged: (selectedNodes: List<Node>) -> Unit = {}

	fun selectWithUpstream(node: Node) {
		val upstreamSet = (listOf(node) + node.getUpstreamNodesIteratively()).deduplicate()

		if (upstreamSet.all { it.selected }) {
			upstreamSet.forEach { it.selected = false }
			update()
			onSelectionChanged(nodes().filter { it.selected })
		} else {
			val upstreamLookup = upstreamSet.map { it.jobId }.toSet()
			nodes().forEach { it.selected = it.jobId in upstreamLookup }
			update()
			onSelectionChanged(upstreamSet)
		}
	}

	init {
		// Mount zoom nav after the Diagram is fully constructed, via raw DOM, so KVision
		// does not re-reconcile this host and wipe the React-rendered canvas.
		if (enableZoomNav) {
			window.setTimeout({
				installZoomNav()
			}, 0)
		}
	}

	private fun installZoomNav() {
		if (zoomNav != null) return
		try {
			val hostEl = host.getHTMLElement() ?: return
			val nav = DiagramZoomNav(this)
			zoomNav = nav
			hostEl.appendChild(nav.root)
			model.registerListener(jsObject {
				eventDidFire = { event ->
					when (event.function) {
						"zoomUpdated", "offsetUpdated" -> scheduleZoomNavRefresh()
					}
				}
			})
			refreshZoomNav()
		} catch (t: Throwable) {
			console.error("diagram zoom nav install failed", t)
			zoomNav = null
		}
	}
}
