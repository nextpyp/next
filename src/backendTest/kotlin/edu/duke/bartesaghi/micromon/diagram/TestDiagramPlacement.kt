package edu.duke.bartesaghi.micromon.diagram

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe

class TestDiagramPlacement : FunSpec({

	val w = DiagramPlacement.cardWidth()
	val h = DiagramPlacement.cardHeight()
	val gap = DiagramPlacement.H_GAP

	fun block(x: Double, y: Double, width: Double = w, height: Double = h) =
		DiagramPlacement.Block(x, y, width, height)

	test("places immediately right of parent when free") {
		val parent = block(50.0, 80.0)
		val pos = DiagramPlacement.place(occupied = listOf(parent), upstream = listOf(parent))
		pos.x shouldBe (50.0 + w + gap)
		pos.y shouldBe 80.0
	}

	test("fills gap under short sibling instead of stretching far right") {
		// B8 parent in the middle row; B9 is a short placeholder to its right
		// and slightly above. B2 sits in that same column on the bottom row,
		// leaving a visible gap under B9 that fits a full card.
		val b8 = block(50.0, 200.0)
		val childX = 50.0 + w + gap
		val b9 = block(childX, 50.0, height = 180.0)
		val b13 = block(childX + w + gap, 50.0, height = 180.0)
		val b1 = block(50.0, 600.0)
		val b2 = block(childX, 600.0)
		val b7 = block(childX + w + gap, 600.0)

		val pos = DiagramPlacement.place(
			occupied = listOf(b8, b9, b13, b1, b2, b7),
			upstream = listOf(b8),
		)

		pos.x shouldBe childX
		pos.y shouldBeGreaterThan (b9.y + b9.height)
		(pos.y + h) shouldBeLessThan (b2.y + 1.0)
		pos.x shouldBeLessThan (b7.x + w)
	}

	test("prefers next column over a deep stack in the parent column") {
		val parent = block(50.0, 50.0)
		val childX = 50.0 + w + gap
		val spacing = maxOf(DiagramPlacement.V_GAP, 2 * DiagramPlacement.V_MARGIN)
		val stepY = h + spacing
		val stack = (0..3).map { i ->
			block(childX, 50.0 + i * stepY)
		}

		val pos = DiagramPlacement.place(
			occupied = listOf(parent) + stack,
			upstream = listOf(parent),
		)

		pos.x shouldBe (childX + w + gap)
		pos.y shouldBe 50.0
	}

	test("copy starts just below the original even with open space near the top") {
		val top = block(50.0, 80.0)
		val original = block(65.0, 2_000.0, height = 420.0)
		val pos = DiagramPlacement.placeCopy(occupied = listOf(top, original), source = original)

		pos shouldBe DiagramPlacement.Pos(original.x, original.y + original.height + DiagramPlacement.V_GAP)
	}

	test("repeated copies fill nearby open space") {
		val original = block(65.0, 2_000.0)
		val firstY = original.y + h + DiagramPlacement.V_GAP
		val firstCopy = block(original.x, firstY)
		val second = DiagramPlacement.placeCopy(occupied = listOf(original, firstCopy), source = original)

		second shouldBe DiagramPlacement.Pos(original.x, firstY + h + DiagramPlacement.V_GAP)
		val secondCopy = block(second.x, second.y)
		val third = DiagramPlacement.placeCopy(occupied = listOf(original, firstCopy, secondCopy), source = original)

		third shouldBe DiagramPlacement.Pos(original.x + w + gap, firstY)
	}

	test("copy reserves room for an original larger than the default card") {
		val original = block(65.0, 2_000.0, width = w + 80.0, height = h + 80.0)
		val preferredY = original.y + original.height + DiagramPlacement.V_GAP
		val blocker = block(original.x + w + 40.0, preferredY + h + 40.0)
		val pos = DiagramPlacement.placeCopy(occupied = listOf(original, blocker), source = original)

		pos shouldBe DiagramPlacement.Pos(blocker.x - gap - original.width, preferredY)
	}

	test("placeSet keeps relative offsets and sits to the right when free") {
		val a = block(50.0, 80.0)
		val b = block(50.0 + w + gap, 200.0)
		val offset = DiagramPlacement.placeSet(occupied = listOf(a, b), members = listOf(a, b))

		val copyA = DiagramPlacement.Pos(a.x + offset.x, a.y + offset.y)
		val copyB = DiagramPlacement.Pos(b.x + offset.x, b.y + offset.y)
		(copyB.x - copyA.x) shouldBe (b.x - a.x)
		(copyB.y - copyA.y) shouldBe (b.y - a.y)
		copyA.x shouldBe (b.x + w + gap)
		copyA.y shouldBe 80.0
		copyB.x shouldBe (copyA.x + w + gap)
		copyB.y shouldBe 200.0
	}

	test("placeSet of one member sits to the right") {
		val a = block(50.0, 80.0)
		val offset = DiagramPlacement.placeSet(occupied = listOf(a), members = listOf(a))
		(a.x + offset.x) shouldBe (50.0 + w + gap)
		(a.y + offset.y) shouldBe 80.0
	}

	test("import with no upstream stays at origin when canvas is empty") {
		val pos = DiagramPlacement.place(occupied = emptyList(), upstream = emptyList())
		pos.x shouldBe 50.0
		pos.y shouldBe 50.0
	}

	test("import does not take the default origin when it sits above existing blocks") {
		val existing = block(50.0, 400.0)
		val pos = DiagramPlacement.place(occupied = listOf(existing), upstream = emptyList())
		pos.x shouldBe 50.0
		pos.y shouldBeGreaterThan(existing.y + existing.height - 1.0)
	}

	test("import does not take a free cell left of a shifted graph") {
		val existing = block(400.0, 80.0)
		val pos = DiagramPlacement.place(occupied = listOf(existing), upstream = emptyList())
		pos.x shouldBeGreaterThan(399.0)
		pos.y shouldBeGreaterThan(79.0)
	}

	test("placeSet does not overlap occupied when the preferred slot is taken") {
		val a = block(50.0, 80.0)
		val b = block(50.0 + w + gap, 80.0)
		val blocker = block(b.x + w + gap, 80.0)
		val occupied = listOf(a, b, blocker)
		val offset = DiagramPlacement.placeSet(occupied = occupied, members = listOf(a, b))

		val copyA = block(a.x + offset.x, a.y + offset.y, a.width, a.height)
		val copyB = block(b.x + offset.x, b.y + offset.y, b.width, b.height)
		(copyB.x - copyA.x) shouldBe (b.x - a.x)
		(copyB.y - copyA.y) shouldBe (b.y - a.y)

		fun overlaps(left: DiagramPlacement.Block, right: DiagramPlacement.Block): Boolean =
			left.x < right.x + right.width &&
				left.x + left.width > right.x &&
				left.y < right.y + right.height &&
				left.y + left.height > right.y

		for (copy in listOf(copyA, copyB)) {
			occupied.none { overlaps(copy, it) } shouldBe true
		}
	}

	test("placeSet with preferred origin stays put on an empty canvas") {
		val a = block(50.0, 50.0)
		val b = block(50.0 + w + gap, 50.0)
		val offset = DiagramPlacement.placeSet(
			occupied = emptyList(),
			members = listOf(a, b),
			preferredOrigin = DiagramPlacement.Pos(50.0, 50.0),
		)
		offset.x shouldBe 0.0
		offset.y shouldBe 0.0
	}

	test("placeSet with preferred origin keeps relative offsets and avoids occupied") {
		val existing = block(50.0, 50.0)
		val a = block(50.0, 50.0)
		val b = block(50.0 + w + gap, 200.0)
		val offset = DiagramPlacement.placeSet(
			occupied = listOf(existing),
			members = listOf(a, b),
			preferredOrigin = DiagramPlacement.Pos(50.0, 50.0),
		)

		val copyA = block(a.x + offset.x, a.y + offset.y, a.width, a.height)
		val copyB = block(b.x + offset.x, b.y + offset.y, b.width, b.height)
		(copyB.x - copyA.x) shouldBe (b.x - a.x)
		(copyB.y - copyA.y) shouldBe (b.y - a.y)

		fun overlaps(left: DiagramPlacement.Block, right: DiagramPlacement.Block): Boolean =
			left.x < right.x + right.width &&
				left.x + left.width > right.x &&
				left.y < right.y + right.height &&
				left.y + left.height > right.y

		overlaps(copyA, existing) shouldBe false
		overlaps(copyB, existing) shouldBe false
	}

	test("imported chain sits below existing blocks, not to the right") {
		val existing = block(50.0, 80.0)
		val a = block(50.0, 50.0)
		val b = block(50.0 + w + gap, 50.0)
		val c = block(50.0 + 2 * (w + gap), 50.0)
		val members = listOf(a, b, c)
		val preferred = DiagramPlacement.originBelowOccupied(
			occupied = listOf(existing),
			members = members,
		)
		val offset = DiagramPlacement.placeSet(
			occupied = listOf(existing),
			members = members,
			preferredOrigin = preferred,
		)

		val copyA = DiagramPlacement.Pos(a.x + offset.x, a.y + offset.y)
		val copyB = DiagramPlacement.Pos(b.x + offset.x, b.y + offset.y)
		(copyB.x - copyA.x) shouldBe (b.x - a.x)
		(copyB.y - copyA.y) shouldBe (b.y - a.y)
		copyA.x shouldBe existing.x
		copyA.y shouldBeGreaterThan (existing.y + existing.height - 1.0)
		copyA.x shouldBeLessThan (existing.x + existing.width)
	}

	test("continuation chain sits to the right of the source block") {
		val source = block(50.0, 80.0)
		val a = block(50.0, 50.0)
		val b = block(50.0 + w + gap, 50.0)
		val members = listOf(a, b)
		val preferred = DiagramPlacement.originRightOf(
			anchor = source,
			members = members,
			root = a,
		)
		val offset = DiagramPlacement.placeSet(
			occupied = listOf(source),
			members = members,
			preferredOrigin = preferred,
		)

		val copyA = DiagramPlacement.Pos(a.x + offset.x, a.y + offset.y)
		val copyB = DiagramPlacement.Pos(b.x + offset.x, b.y + offset.y)
		(copyB.x - copyA.x) shouldBe (b.x - a.x)
		(copyB.y - copyA.y) shouldBe (b.y - a.y)
		copyA.x shouldBe (source.x + w + gap)
		copyA.y shouldBe source.y
	}
})
