package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.awt.image.BufferedImage


class TestClass2dMontage : FunSpec({

	fun grid(cols: Int, rows: Int, tile: Int = 32): BufferedImage =
		BufferedImage(cols * tile, rows * tile, BufferedImage.TYPE_INT_ARGB)

	test("crops a 10x14 collage to 6 rows") {
		val image = grid(10, 14)
		val cropped = Class2dMontage.cropForDiagramThumb(image, numClasses = 140)
		cropped.width shouldBe 320
		cropped.height shouldBe 192
	}

	test("crops a square 10x10 collage to 6 rows") {
		val image = grid(10, 10)
		val cropped = Class2dMontage.cropForDiagramThumb(image, numClasses = 100)
		cropped.width shouldBe 320
		cropped.height shouldBe 192
	}

	test("leaves a single-row strip unchanged") {
		val image = grid(20, 1)
		val cropped = Class2dMontage.cropForDiagramThumb(image, numClasses = 20)
		cropped.width shouldBe image.width
		cropped.height shouldBe image.height
	}

	test("cropToMaxRows keeps the first N complete rows") {
		val image = grid(8, 12, tile = 16)
		val cropped = Class2dMontage.cropToMaxRows(image, numClasses = 96, maxRows = 4)
		cropped.width shouldBe 128
		cropped.height shouldBe 64
	}

	test("cropToMaxRows is a no-op when the collage already fits") {
		val image = grid(8, 3)
		val cropped = Class2dMontage.cropToMaxRows(image, numClasses = 24, maxRows = 4)
		cropped.height shouldBe image.height
	}

	test("falls back to a short crop when class count is unknown") {
		val image = BufferedImage(200, 500, BufferedImage.TYPE_INT_ARGB)
		val cropped = Class2dMontage.cropForDiagramThumb(image, numClasses = 0)
		cropped.width shouldBe 200
		cropped.height shouldBe 120
	}
})
