package edu.duke.bartesaghi.micromon.diagram

import edu.duke.bartesaghi.micromon.diagram.nodes.Node

/**
 * Positions new diagram nodes without moving existing ones.
 *
 * Connected blocks are placed in a left-to-right pipeline: downstream of their
 * upstream(s), vertically aligned with a single parent or centered among several.
 * Additional blocks with the same upstream set stack below existing siblings.
 * Blocks with no upstream connection are placed in the first open area, scanning
 * downward then rightward from the top-left.
 */
object DiagramLayout {

	const val H_MARGIN = 20.0
	const val V_MARGIN = 4.0
	const val H_GAP = 60.0
	const val V_GAP = 8.0

	/** Minimum vertical distance between block edges (content coordinates). */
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

	private fun nodeRect(node: Node): Rect =
		Rect(
			x = node.x - H_MARGIN,
			y = node.y - V_MARGIN,
			width = node.model.width.toDouble() + H_MARGIN * 2,
			height = node.model.height.toDouble() + V_MARGIN * 2,
		)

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
		val width = node.model.width.toDouble()
		val height = node.model.height.toDouble()
		val occupied = others
			.filter { it !== node }
			.map { nodeRect(it) }

		val preferred = if (upstream.isNotEmpty()) {
			preferredDownstreamPosition(node, others, upstream, width, height)
		} else {
			Node.Pos(50.0, 50.0)
		}

		return findOpenPosition(preferred, width, height, occupied)
	}

	fun placeNear(
		node: Node,
		others: Iterable<Node>,
		preferred: Node.Pos,
	): Node.Pos {
		val width = node.model.width.toDouble()
		val height = node.model.height.toDouble()
		val occupied = others
			.filter { it !== node }
			.map { nodeRect(it) }

		return findOpenPosition(preferred, width, height, occupied)
	}

	private fun preferredDownstreamPosition(
		node: Node,
		others: Iterable<Node>,
		upstream: List<Node>,
		width: Double,
		height: Double,
	): Node.Pos {
		val prefX = upstream.maxOf { it.x + it.model.width.toDouble() } + H_GAP

		val baseY = if (upstream.size == 1) {
			upstream.first().y
		} else {
			val minY = upstream.minOf { it.y }
			val maxY = upstream.maxOf { it.y + it.model.height.toDouble() }
			(minY + maxY - height) / 2.0
		}

		val upstreamIds = upstream.map { it.jobId }.toSet()
		val siblings = others.filter { other ->
			other !== node &&
				other.getUpstreamNodes().map { it.jobId }.toSet() == upstreamIds
		}

		val prefY = if (siblings.isEmpty()) {
			baseY
		} else {
			siblings.maxOf { it.y + it.model.height.toDouble() } + verticalSpacing()
		}

		return Node.Pos(prefX, prefY)
	}

	private fun findOpenPosition(
		preferred: Node.Pos,
		width: Double,
		height: Double,
		occupied: List<Rect>,
	): Node.Pos {
		fun isOpen(x: Double, y: Double): Boolean =
			occupied.none { it.overlaps(posRect(x, y, width, height)) }

		if (isOpen(preferred.x, preferred.y)) {
			return preferred
		}

		val spacing = verticalSpacing()

		// Nudge down just below whatever is blocking, instead of jumping a full block height.
		var x = preferred.x
		repeat(20) {
			var y = preferred.y
			repeat(100) {
				if (isOpen(x, y)) {
					return Node.Pos(x, y)
				}
				val blockers = occupied.filter { it.overlaps(posRect(x, y, width, height)) }
				y = contentYBelow(blockers, spacing)
			}
			x += H_GAP
		}

		val maxBottom = occupied.maxOfOrNull { it.y + it.height - V_MARGIN } ?: preferred.y
		return Node.Pos(preferred.x, maxBottom + spacing)
	}

	/** Content y for the top of a block placed below [blockers] (which use padded coordinates). */
	private fun contentYBelow(blockers: List<Rect>, spacing: Double): Double =
		blockers.maxOf { it.y + it.height - V_MARGIN } + spacing
}
