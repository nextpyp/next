package edu.duke.bartesaghi.micromon.diagram

import edu.duke.bartesaghi.micromon.diagram.nodes.Node

/**
 * Positions new diagram nodes without moving existing ones.
 *
 * Connected blocks prefer a spot immediately downstream of their upstream(s),
 * vertically aligned with a single parent or centered among several. If that
 * spot is occupied, the nearest open slot is chosen with a bias toward the
 * parent's child column — so a gap under a sibling (right of the parent)
 * wins over stretching the graph several columns to the right. Connected
 * children are never placed to the left of or above their upstream block(s).
 * New import / source blocks are never placed to the left of or above
 * existing blocks.
 *
 * The block being placed always reserves a full card. Occupied blocks use
 * their painted size when known, so a short placeholder sibling does not
 * swallow the visible gap beneath it. Unsized cards (hidden diagram, first
 * paint) fall back to the canonical size so placement still cannot overlap.
 */
object DiagramLayout {

	const val H_MARGIN = DiagramPlacement.H_MARGIN
	const val V_MARGIN = DiagramPlacement.V_MARGIN
	const val H_GAP = DiagramPlacement.H_GAP
	const val V_GAP = DiagramPlacement.V_GAP

	/** Ignore tiny/bogus measurements; treat those cards as still unsized. */
	private const val MIN_OCCUPIED_MEASURE = 80.0

	private fun cardWidth(): Double =
		DiagramPlacement.cardWidth()

	private fun cardHeight(): Double =
		DiagramPlacement.cardHeight()

	/** Never smaller than the canonical card; larger if the painted node is wider. */
	private fun occupiedWidth(node: Node): Double {
		val measured = node.model.width.toDouble()
		return if (measured.isFinite() && measured > cardWidth()) measured else cardWidth()
	}

	/**
	 * Painted height when the card has been measured, otherwise a full card.
	 * Placeholder siblings are much shorter than a thumbnail card; using the
	 * full height for them covers the empty gap the new block should occupy.
	 */
	private fun occupiedHeight(node: Node): Double {
		val measured = node.model.height.toDouble()
		return if (
			node.model.hasSize &&
			measured.isFinite() &&
			measured >= MIN_OCCUPIED_MEASURE
		) {
			measured + DiagramPlacement.SIZE_SAFETY
		} else {
			cardHeight()
		}
	}

	private fun Node.toBlock(): DiagramPlacement.Block =
		DiagramPlacement.Block(
			x = layoutX,
			y = layoutY,
			width = occupiedWidth(this),
			height = occupiedHeight(this),
		)

	fun place(
		node: Node,
		others: Iterable<Node>,
		upstream: List<Node>,
	): Node.Pos {
		val pos = DiagramPlacement.place(
			occupied = others.filter { it !== node }.map { it.toBlock() },
			upstream = upstream.map { it.toBlock() },
		)
		return Node.Pos(pos.x, pos.y)
	}

	fun placeNear(
		node: Node,
		others: Iterable<Node>,
		preferred: Node.Pos,
	): Node.Pos {
		val pos = DiagramPlacement.placeNear(
			occupied = others.filter { it !== node }.map { it.toBlock() },
			preferred = DiagramPlacement.Pos(preferred.x, preferred.y),
		)
		return Node.Pos(pos.x, pos.y)
	}

	fun placeCopy(node: Node, others: Iterable<Node>, source: Node): Node.Pos {
		val pos = DiagramPlacement.placeCopy(
			occupied = others.filter { it !== node }.map { it.toBlock() },
			source = source.toBlock(),
		)
		return Node.Pos(pos.x, pos.y)
	}

	/**
	 * Translation that places [sources] as a rigid set against [occupied].
	 * Apply the same (dx, dy) to every copy so relative positions stay put.
	 * When [preferredOrigin] is set, try that top-left for the set instead
	 * of the default slot to the right of [sources].
	 */
	fun placeSet(
		sources: List<Node>,
		occupied: Iterable<Node>,
		preferredOrigin: Node.Pos? = null,
	): Node.Pos {
		val pos = DiagramPlacement.placeSet(
			occupied = occupied.map { it.toBlock() },
			members = sources.map { it.toBlock() },
			preferredOrigin = preferredOrigin?.let { DiagramPlacement.Pos(it.x, it.y) },
		)
		return Node.Pos(pos.x, pos.y)
	}

	/** Top-left for [placeNewSet]: below existing cards, or the standalone origin if none. */
	fun originBelowOccupied(occupied: Iterable<Node>, members: List<Node>): Node.Pos {
		val pos = DiagramPlacement.originBelowOccupied(
			occupied = occupied.map { it.toBlock() },
			members = members.map { it.toBlock() },
		)
		return Node.Pos(pos.x, pos.y)
	}

	/** Top-left so [root] sits immediately to the right of [anchor]. */
	fun originRightOf(anchor: Node, members: List<Node>, root: Node): Node.Pos {
		val pos = DiagramPlacement.originRightOf(
			anchor = anchor.toBlock(),
			members = members.map { it.toBlock() },
			root = root.toBlock(),
		)
		return Node.Pos(pos.x, pos.y)
	}
}
