package edu.duke.bartesaghi.micromon.diagram

import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import kotlin.math.abs

/**
 * Positions new diagram nodes without moving existing ones.
 *
 * Connected blocks prefer a spot immediately downstream of their upstream(s),
 * vertically aligned with a single parent or centered among several. If that
 * spot is occupied, the nearest open slot is chosen by Euclidean distance to
 * that ideal point — so a free cell in the next column at the preferred Y wins
 * over stacking far below in the preferred column. Connected children are never
 * placed to the left of or above their upstream block(s).
 *
 * Occupied and placed blocks use a canonical card size so the project canvas
 * and the off-screen block-view diagram agree. If a painted card is *wider*
 * than that (long title before width was locked), occupancy uses the larger
 * measured size so a child is never dropped on top of its parent.
 */
object DiagramLayout {

	const val H_MARGIN = 8.0
	const val V_MARGIN = 2.0
	const val H_GAP = 60.0
	const val V_GAP = 8.0

	/** How far (in grid steps) to search around the preferred position. */
	private const val MAX_RING = 20

	/** Max nudges when resolving a guaranteed non-overlapping fallback. */
	private const val MAX_RESOLVE_NUDGES = 200

	/**
	 * Typical project-canvas card: 256px thumbnail plus padding/chrome.
	 * Must stay independent of [Node.model] width/height so placement matches
	 * between the visible diagram and the hidden block-view diagram.
	 */
	private const val DEFAULT_NODE_WIDTH = 280.0

	/**
	 * Height reserved for a full card (title, ports, thumbnail). Matches the
	 * floor previously applied only to the block being placed.
	 */
	private const val MIN_PLACEMENT_HEIGHT = 320.0

	/** Extra collision padding on top of the canonical card size. */
	private const val SIZE_SAFETY = 12.0

	/** Minimum clear gap between block edges (content coordinates). */
	private fun verticalSpacing(): Double = maxOf(V_GAP, 2 * V_MARGIN)

	private data class Rect(
		val x: Double,
		val y: Double,
		val width: Double,
		val height: Double,
	) {
		fun overlaps(other: Rect): Boolean =
			x < other.x + other.width &&
				x + width > other.x &&
				y < other.y + other.height &&
				y + height > other.y
	}

	private fun cardWidth(): Double =
		DEFAULT_NODE_WIDTH + SIZE_SAFETY

	private fun cardHeight(): Double =
		MIN_PLACEMENT_HEIGHT + SIZE_SAFETY

	/** Never smaller than the canonical card; larger if the painted node is wider. */
	private fun nodeWidth(node: Node): Double {
		val measured = node.model.width.toDouble()
		return if (measured.isFinite() && measured > cardWidth()) measured else cardWidth()
	}

	private fun nodeHeight(node: Node): Double {
		val measured = node.model.height.toDouble()
		return if (measured.isFinite() && measured > cardHeight()) measured else cardHeight()
	}

	private fun nodeRect(node: Node): Rect {
		val w = nodeWidth(node)
		val h = nodeHeight(node)
		return Rect(
			x = node.layoutX - H_MARGIN,
			y = node.layoutY - V_MARGIN,
			width = w + H_MARGIN * 2,
			height = h + V_MARGIN * 2,
		)
	}

	/** Left edge of a new card that sits fully to the right of [upstream]. */
	private fun minXDownstreamOf(upstream: List<Node>): Double =
		upstream.maxOf { it.layoutX + nodeWidth(it) } + H_GAP

	private fun posRect(x: Double, y: Double, width: Double, height: Double): Rect =
		Rect(
			x = x - H_MARGIN,
			y = y - V_MARGIN,
			width = width + H_MARGIN * 2,
			height = height + V_MARGIN * 2,
		)

	fun place(
		node: Node,
		others: Iterable<Node>,
		upstream: List<Node>,
	): Node.Pos {
		val width = cardWidth()
		val height = cardHeight()
		val occupied = others
			.filter { it !== node }
			.map { nodeRect(it) }

		val preferred = if (upstream.isNotEmpty()) {
			preferredDownstreamPosition(upstream, height)
		} else {
			Node.Pos(50.0, 50.0)
		}

		val minX = if (upstream.isNotEmpty()) {
			minXDownstreamOf(upstream)
		} else {
			null
		}
		val minY = if (upstream.isNotEmpty()) {
			upstream.minOf { it.layoutY }
		} else {
			null
		}

		return findOpenPosition(preferred, width, height, occupied, minX, minY)
	}

	fun placeNear(
		node: Node,
		others: Iterable<Node>,
		preferred: Node.Pos,
	): Node.Pos {
		val width = cardWidth()
		val height = cardHeight()
		val occupied = others
			.filter { it !== node }
			.map { nodeRect(it) }

		return findOpenPosition(preferred, width, height, occupied, minX = null, minY = null)
	}

	/** Ideal downstream anchor only — overlap resolution happens in [findOpenPosition]. */
	private fun preferredDownstreamPosition(
		upstream: List<Node>,
		height: Double,
	): Node.Pos {
		val prefX = minXDownstreamOf(upstream)

		val baseY = if (upstream.size == 1) {
			upstream.first().layoutY
		} else {
			val minY = upstream.minOf { it.layoutY }
			val maxY = upstream.maxOf { it.layoutY + nodeHeight(it) }
			(minY + maxY - height) / 2.0
		}

		return Node.Pos(prefX, baseY)
	}

	/** Content y for the top of a block placed below [blockers] (padded coordinates). */
	private fun contentYBelow(blockers: List<Rect>, spacing: Double): Double =
		blockers.maxOf { it.y + it.height - V_MARGIN } + spacing

	/** Content y for the top of a block placed above [obstacle] (padded coordinates). */
	private fun contentYAbove(obstacle: Rect, height: Double, spacing: Double): Double =
		obstacle.y + V_MARGIN - spacing - height

	/** Content x for the left of a block placed to the right of [obstacle]. */
	private fun contentXRight(obstacle: Rect): Double =
		obstacle.x + obstacle.width - H_MARGIN + H_GAP

	/** Content x for the left of a block placed to the left of [obstacle]. */
	private fun contentXLeft(obstacle: Rect, width: Double): Double =
		obstacle.x + H_MARGIN - H_GAP - width

	private fun dist2(a: Node.Pos, b: Node.Pos): Double {
		val dx = a.x - b.x
		val dy = a.y - b.y
		return dx * dx + dy * dy
	}

	/**
	 * Returns [preferred] if free; otherwise the open candidate nearest to it.
	 * Column gaps near [preferred] compete with the next column(s) by Euclidean
	 * distance, so a deep stack in the preferred column loses to a free slot
	 * one column to the right at the preferred Y.
	 *
	 * When [minX]/[minY] are set, candidates left of or above those bounds are ignored.
	 */
	private fun findOpenPosition(
		preferred: Node.Pos,
		width: Double,
		height: Double,
		occupied: List<Rect>,
		minX: Double?,
		minY: Double?,
	): Node.Pos {
		fun isOpen(x: Double, y: Double): Boolean =
			occupied.none { it.overlaps(posRect(x, y, width, height)) }

		fun allowedX(x: Double): Boolean =
			minX == null || x >= minX

		fun allowedY(y: Double): Boolean =
			minY == null || y >= minY

		if (allowedX(preferred.x) && allowedY(preferred.y) && isOpen(preferred.x, preferred.y)) {
			return preferred
		}

		val spacing = verticalSpacing()
		val stepX = width + H_GAP
		val stepY = height + spacing
		val candidates = ArrayList<Node.Pos>()
		val allowLeft = minX == null
		val allowAbove = minY == null

		// Best open Y in the preferred column — scored with everything else, not forced.
		val columnY = firstOpenYInColumn(preferred.x, preferred.y, width, height, occupied, minY)
		if (columnY != null) {
			candidates.add(Node.Pos(preferred.x, columnY))
		}

		// Explicit next-column anchors at the preferred Y (and nearby rows).
		for (col in 1..5) {
			val x = preferred.x + col * stepX
			candidates.add(Node.Pos(x, preferred.y))
			candidates.add(Node.Pos(x, preferred.y + stepY))
			if (allowAbove) {
				candidates.add(Node.Pos(x, preferred.y - stepY))
			}
		}

		for (occ in occupied) {
			val below = contentYBelow(listOf(occ), spacing)
			val above = contentYAbove(occ, height, spacing)
			val right = contentXRight(occ)
			val left = contentXLeft(occ, width)
			val occX = occ.x + H_MARGIN
			val occY = occ.y + V_MARGIN

			candidates.add(Node.Pos(preferred.x, below))
			candidates.add(Node.Pos(occX, below))
			candidates.add(Node.Pos(right, preferred.y))
			candidates.add(Node.Pos(right, occY))
			candidates.add(Node.Pos(right, below))
			if (allowAbove) {
				candidates.add(Node.Pos(preferred.x, above))
				candidates.add(Node.Pos(occX, above))
				candidates.add(Node.Pos(right, above))
			}
			if (allowLeft) {
				candidates.add(Node.Pos(left, preferred.y))
				candidates.add(Node.Pos(left, occY))
				candidates.add(Node.Pos(left, below))
				if (allowAbove) {
					candidates.add(Node.Pos(left, above))
				}
			}
		}

		val minIx = if (allowLeft) -MAX_RING else 0
		val minIy = if (allowAbove) -MAX_RING else 0
		for (ring in 1..MAX_RING) {
			for (ix in minIx..ring) {
				for (iy in minIy..ring) {
					if (maxOf(abs(ix), abs(iy)) != ring) continue
					candidates.add(Node.Pos(preferred.x + ix * stepX, preferred.y + iy * stepY))
				}
			}
		}

		var best: Node.Pos? = null
		var bestDist = Double.POSITIVE_INFINITY
		for (candidate in candidates) {
			if (candidate.y < 0.0) continue
			if (!allowedX(candidate.x)) continue
			if (!allowedY(candidate.y)) continue
			if (!isOpen(candidate.x, candidate.y)) continue
			val dist = dist2(candidate, preferred)
			if (dist < bestDist) {
				bestDist = dist
				best = candidate
			}
		}
		if (best != null) {
			return best
		}

		return resolveNonOverlapping(preferred, width, height, occupied, minX, minY, spacing)
	}

	/**
	 * Open Y in column [x] nearest [startY], or null if none among edge candidates.
	 * When [minY] is set, ignores slots above that bound.
	 */
	private fun firstOpenYInColumn(
		x: Double,
		startY: Double,
		width: Double,
		height: Double,
		occupied: List<Rect>,
		minY: Double?,
	): Double? {
		fun isOpen(y: Double): Boolean =
			occupied.none { it.overlaps(posRect(x, y, width, height)) }

		fun allowedY(y: Double): Boolean =
			minY == null || y >= minY

		if (allowedY(startY) && isOpen(startY)) {
			return startY
		}

		val spacing = verticalSpacing()
		val blockLeft = x - H_MARGIN
		val blockRight = x + width + H_MARGIN
		val columnObstacles = occupied.filter { occ ->
			occ.x < blockRight && occ.x + occ.width > blockLeft
		}

		val ys = ArrayList<Double>()
		for (occ in columnObstacles) {
			ys.add(contentYBelow(listOf(occ), spacing))
			if (minY == null) {
				ys.add(contentYAbove(occ, height, spacing))
			}
		}

		var best: Double? = null
		var bestDist = Double.POSITIVE_INFINITY
		for (y in ys) {
			if (y < 0.0 || !allowedY(y) || !isOpen(y)) continue
			val d = abs(y - startY)
			if (d < bestDist) {
				bestDist = d
				best = y
			}
		}
		return best
	}

	/**
	 * Last-resort search that keeps nudging down (then right) until [isOpen] passes.
	 * Never returns a known-overlapping position.
	 */
	private fun resolveNonOverlapping(
		preferred: Node.Pos,
		width: Double,
		height: Double,
		occupied: List<Rect>,
		minX: Double?,
		minY: Double?,
		spacing: Double,
	): Node.Pos {
		fun isOpen(x: Double, y: Double): Boolean =
			occupied.none { it.overlaps(posRect(x, y, width, height)) }

		val startX = when {
			minX != null -> maxOf(preferred.x, minX)
			else -> preferred.x
		}
		val floorY = minY ?: 0.0
		val startY = if (occupied.isEmpty()) {
			maxOf(preferred.y, floorY)
		} else {
			maxOf(occupied.maxOf { it.y + it.height - V_MARGIN } + spacing, floorY)
		}

		var x = startX
		repeat(MAX_RING) {
			var y = maxOf(floorY, preferred.y)
			repeat(MAX_RESOLVE_NUDGES) {
				if (isOpen(x, y)) {
					return Node.Pos(x, y)
				}
				val blockers = occupied.filter { it.overlaps(posRect(x, y, width, height)) }
				if (blockers.isEmpty()) {
					return Node.Pos(x, y)
				}
				y = contentYBelow(blockers, spacing)
			}
			x += width + H_GAP
		}

		var y = startY
		repeat(MAX_RESOLVE_NUDGES) {
			if (isOpen(startX, y)) {
				return Node.Pos(startX, y)
			}
			val blockers = occupied.filter { it.overlaps(posRect(startX, y, width, height)) }
			if (blockers.isEmpty()) {
				return Node.Pos(startX, y)
			}
			y = contentYBelow(blockers, spacing)
		}
		return Node.Pos(startX, y)
	}
}
