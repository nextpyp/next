package edu.duke.bartesaghi.micromon.diagram

import kotlin.math.abs

/**
 * Pure auto-placement: preferred downstream slot, then the nearest open cell.
 *
 * Scoring prefers the parent's child column (stack under a sibling) over jumping
 * several columns right, while still allowing a free next-column cell to win
 * over a deep stack. Connected children are never placed left of or above
 * their upstream block(s). Sourceless import blocks stay at or to the right
 * of and below the existing graph: they are never placed left of or above
 * occupied blocks.
 */
object DiagramPlacement {

	const val H_MARGIN = 8.0
	const val V_MARGIN = 2.0
	const val H_GAP = 60.0
	const val V_GAP = 8.0

	const val DEFAULT_NODE_WIDTH = 280.0
	const val MIN_PLACEMENT_HEIGHT = 320.0
	const val SIZE_SAFETY = 12.0

	private const val MAX_RING = 20
	private const val MAX_RESOLVE_NUDGES = 200

	/** One column step costs this many row steps, so 1–2 rows down beat going right. */
	private const val COLUMN_COST = 2.0

	data class Pos(val x: Double, val y: Double)

	data class Block(
		val x: Double,
		val y: Double,
		val width: Double,
		val height: Double,
	)

	internal data class Rect(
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

	fun cardWidth(): Double =
		DEFAULT_NODE_WIDTH + SIZE_SAFETY

	fun cardHeight(): Double =
		MIN_PLACEMENT_HEIGHT + SIZE_SAFETY

	private fun verticalSpacing(): Double =
		maxOf(V_GAP, 2 * V_MARGIN)

	private fun occupiedRect(block: Block): Rect =
		Rect(
			x = block.x - H_MARGIN,
			y = block.y - V_MARGIN,
			width = block.width + H_MARGIN * 2,
			height = block.height + V_MARGIN * 2,
		)

	private fun minXDownstreamOf(upstream: List<Block>): Double =
		upstream.maxOf { it.x + it.width } + H_GAP

	private fun posRect(x: Double, y: Double, width: Double, height: Double): Rect =
		Rect(
			x = x - H_MARGIN,
			y = y - V_MARGIN,
			width = width + H_MARGIN * 2,
			height = height + V_MARGIN * 2,
		)

	fun place(occupied: List<Block>, upstream: List<Block>): Pos {
		val width = cardWidth()
		val height = cardHeight()
		val occupiedRects = occupied.map { occupiedRect(it) }

		val preferred: Pos
		val minX: Double?
		val minY: Double?
		if (upstream.isNotEmpty()) {
			preferred = preferredDownstreamPosition(upstream, height)
			minX = minXDownstreamOf(upstream)
			minY = upstream.minOf { it.y }
		} else if (occupied.isNotEmpty()) {
			// New import / source: do not sit left of or above the existing graph.
			preferred = Pos(occupied.minOf { it.x }, occupied.minOf { it.y })
			minX = occupied.minOf { it.x }
			minY = occupied.minOf { it.y }
		} else {
			preferred = Pos(50.0, 50.0)
			minX = null
			minY = null
		}

		return findOpenPosition(preferred, width, height, occupiedRects, minX, minY)
	}

	fun placeNear(occupied: List<Block>, preferred: Pos): Pos {
		val width = cardWidth()
		val height = cardHeight()
		val occupiedRects = occupied.map { occupiedRect(it) }
		return findOpenPosition(preferred, width, height, occupiedRects, minX = null, minY = null)
	}

	/** Prefer the slot directly below the original, then search around that slot. */
	fun placeCopy(occupied: List<Block>, source: Block): Pos {
		val preferred = Pos(source.x, source.y + source.height + verticalSpacing())
		val width = maxOf(cardWidth(), source.width)
		val height = maxOf(cardHeight(), source.height)
		val occupiedRects = occupied.map { occupiedRect(it) }
		return findOpenPosition(preferred, width, height, occupiedRects, minX = null, minY = null)
	}

	/**
	 * Top-left for an imported set: keep the standalone layout on an empty
	 * canvas, otherwise sit just below the existing graph, left-aligned
	 * with it. Long chains stay readable instead of stretching further right.
	 */
	fun originBelowOccupied(occupied: List<Block>, members: List<Block>): Pos {
		if (members.isEmpty()) {
			return Pos(0.0, 0.0)
		}
		val minX = members.minOf { it.x }
		val minY = members.minOf { it.y }
		if (occupied.isEmpty()) {
			return Pos(minX, minY)
		}
		return Pos(
			occupied.minOf { it.x },
			occupied.maxOf { it.y + it.height } + verticalSpacing(),
		)
	}

	/**
	 * Top-left for a continuation set so [root] sits immediately to the
	 * right of [anchor], aligned with it. Relative layout of [members] is
	 * unchanged.
	 */
	fun originRightOf(anchor: Block, members: List<Block>, root: Block): Pos {
		if (members.isEmpty()) {
			return Pos(0.0, 0.0)
		}
		val prefX = anchor.x + anchor.width + H_GAP
		val prefY = anchor.y
		val minX = members.minOf { it.x }
		val minY = members.minOf { it.y }
		return Pos(
			prefX - (root.x - minX),
			prefY - (root.y - minY),
		)
	}

	/**
	 * Place [members] as a rigid set: one shared translation, relative
	 * positions unchanged. By default prefers the open slot immediately to
	 * the right of the collection (copy). Pass [preferredOrigin] to try
	 * that top-left instead (import). Returns the (dx, dy) to add to every
	 * member origin.
	 */
	fun placeSet(
		occupied: List<Block>,
		members: List<Block>,
		preferredOrigin: Pos? = null,
	): Pos {
		if (members.isEmpty()) {
			return Pos(0.0, 0.0)
		}
		val minX = members.minOf { it.x }
		val minY = members.minOf { it.y }
		val maxX = members.maxOf { it.x + it.width }
		val maxY = members.maxOf { it.y + it.height }
		val preferred = preferredOrigin ?: Pos(maxX + H_GAP, minY)
		val occupiedRects = occupied.map { occupiedRect(it) }
		val origin = findOpenPosition(
			preferred,
			maxX - minX,
			maxY - minY,
			occupiedRects,
			minX = null,
			minY = null,
		)
		return Pos(origin.x - minX, origin.y - minY)
	}

	private fun preferredDownstreamPosition(upstream: List<Block>, height: Double): Pos {
		val prefX = minXDownstreamOf(upstream)
		val baseY = if (upstream.size == 1) {
			upstream.first().y
		} else {
			val minY = upstream.minOf { it.y }
			val maxY = upstream.maxOf { it.y + it.height }
			(minY + maxY - height) / 2.0
		}
		return Pos(prefX, baseY)
	}

	private fun contentYBelow(blockers: List<Rect>, spacing: Double): Double =
		blockers.maxOf { it.y + it.height - V_MARGIN } + spacing

	private fun contentYAbove(obstacle: Rect, height: Double, spacing: Double): Double =
		obstacle.y + V_MARGIN - spacing - height

	private fun contentXRight(obstacle: Rect): Double =
		obstacle.x + obstacle.width - H_MARGIN + H_GAP

	private fun contentXLeft(obstacle: Rect, width: Double): Double =
		obstacle.x + H_MARGIN - H_GAP - width

	private fun dist2(a: Pos, b: Pos): Double {
		val dx = a.x - b.x
		val dy = a.y - b.y
		return dx * dx + dy * dy
	}

	/**
	 * Column-biased distance: staying in the parent column (under a sibling)
	 * beats jumping right, unless the stack is already several cards deep.
	 */
	private fun placementCost(candidate: Pos, preferred: Pos, stepX: Double, stepY: Double): Double {
		val col = abs((candidate.x - preferred.x) / stepX)
		val row = abs((candidate.y - preferred.y) / stepY)
		return col * COLUMN_COST + row + dist2(candidate, preferred) / 1e12
	}

	internal fun findOpenPosition(
		preferred: Pos,
		width: Double,
		height: Double,
		occupied: List<Rect>,
		minX: Double?,
		minY: Double?,
	): Pos {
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
		val candidates = ArrayList<Pos>()
		val allowLeft = minX == null
		val allowAbove = minY == null

		val columnYs = openYsInColumn(preferred.x, preferred.y, width, height, occupied, minY)
		for (y in columnYs) {
			candidates.add(Pos(preferred.x, y))
		}

		for (col in 1..5) {
			val x = preferred.x + col * stepX
			candidates.add(Pos(x, preferred.y))
			candidates.add(Pos(x, preferred.y + stepY))
			if (allowAbove) {
				candidates.add(Pos(x, preferred.y - stepY))
			}
		}

		for (occ in occupied) {
			val below = contentYBelow(listOf(occ), spacing)
			val above = contentYAbove(occ, height, spacing)
			val right = contentXRight(occ)
			val left = contentXLeft(occ, width)
			val occX = occ.x + H_MARGIN
			val occY = occ.y + V_MARGIN

			candidates.add(Pos(preferred.x, below))
			candidates.add(Pos(occX, below))
			candidates.add(Pos(right, preferred.y))
			candidates.add(Pos(right, occY))
			candidates.add(Pos(right, below))
			if (allowAbove) {
				candidates.add(Pos(preferred.x, above))
				candidates.add(Pos(occX, above))
				candidates.add(Pos(right, above))
			}
			if (allowLeft) {
				candidates.add(Pos(left, preferred.y))
				candidates.add(Pos(left, occY))
				candidates.add(Pos(left, below))
				if (allowAbove) {
					candidates.add(Pos(left, above))
				}
			}
		}

		val minIx = if (allowLeft) -MAX_RING else 0
		val minIy = if (allowAbove) -MAX_RING else 0
		for (ring in 1..MAX_RING) {
			for (ix in minIx..ring) {
				for (iy in minIy..ring) {
					if (maxOf(abs(ix), abs(iy)) != ring) continue
					candidates.add(Pos(preferred.x + ix * stepX, preferred.y + iy * stepY))
				}
			}
		}

		var best: Pos? = null
		var bestCost = Double.POSITIVE_INFINITY
		for (candidate in candidates) {
			if (candidate.y < 0.0) continue
			if (!allowedX(candidate.x)) continue
			if (!allowedY(candidate.y)) continue
			if (!isOpen(candidate.x, candidate.y)) continue
			val cost = placementCost(candidate, preferred, stepX, stepY)
			if (cost < bestCost) {
				bestCost = cost
				best = candidate
			}
		}
		if (best != null) {
			return best
		}

		return resolveNonOverlapping(preferred, width, height, occupied, minX, minY, spacing)
	}

	/**
	 * Open Y values in column [x], nearest [startY] first. Includes gaps between
	 * consecutive obstacles, not only the space below the last one.
	 */
	private fun openYsInColumn(
		x: Double,
		startY: Double,
		width: Double,
		height: Double,
		occupied: List<Rect>,
		minY: Double?,
	): List<Double> {
		fun isOpen(y: Double): Boolean =
			occupied.none { it.overlaps(posRect(x, y, width, height)) }

		fun allowedY(y: Double): Boolean =
			minY == null || y >= minY

		val spacing = verticalSpacing()
		val blockLeft = x - H_MARGIN
		val blockRight = x + width + H_MARGIN
		val columnObstacles = occupied
			.filter { occ -> occ.x < blockRight && occ.x + occ.width > blockLeft }
			.sortedBy { it.y }

		val ys = ArrayList<Double>()
		if (allowedY(startY) && isOpen(startY)) {
			ys.add(startY)
		}
		for (occ in columnObstacles) {
			ys.add(contentYBelow(listOf(occ), spacing))
			if (minY == null) {
				ys.add(contentYAbove(occ, height, spacing))
			}
		}

		return ys
			.filter { y -> y >= 0.0 && allowedY(y) && isOpen(y) }
			.distinct()
			.sortedBy { abs(it - startY) }
	}

	private fun resolveNonOverlapping(
		preferred: Pos,
		width: Double,
		height: Double,
		occupied: List<Rect>,
		minX: Double?,
		minY: Double?,
		spacing: Double,
	): Pos {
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
					return Pos(x, y)
				}
				val blockers = occupied.filter { it.overlaps(posRect(x, y, width, height)) }
				if (blockers.isEmpty()) {
					return Pos(x, y)
				}
				y = contentYBelow(blockers, spacing)
			}
			x += width + H_GAP
		}

		var y = startY
		repeat(MAX_RESOLVE_NUDGES) {
			if (isOpen(startX, y)) {
				return Pos(startX, y)
			}
			val blockers = occupied.filter { it.overlaps(posRect(startX, y, width, height)) }
			if (blockers.isEmpty()) {
				return Pos(startX, y)
			}
			y = contentYBelow(blockers, spacing)
		}
		return Pos(startX, y)
	}
}
