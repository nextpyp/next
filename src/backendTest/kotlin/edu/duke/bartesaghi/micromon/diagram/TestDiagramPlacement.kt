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
})
