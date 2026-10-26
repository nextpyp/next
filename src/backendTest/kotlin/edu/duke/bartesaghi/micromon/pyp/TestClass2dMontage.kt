package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.services.TwoDClassData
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

	test("single-particle 256px classes crop on a 258px cell") {
		val image = grid(10, 4, tile = 258)
		image.width shouldBe 2580
		image.height shouldBe 1032
		Class2dMontage.inferContactSheetCount(image.width, image.height) shouldBe 40
		val cropped = Class2dMontage.cropClass(image, classNum = 1, numClasses = 40)
		cropped.width shouldBe 258
		cropped.height shouldBe 258
	}

	test("single-particle contact sheets infer 10 columns") {
		Class2dMontage.inferContactSheetCount(2580, 516) shouldBe 20
		Class2dMontage.inferContactSheetCount(2580, 1032) shouldBe 40
	}

	test("20-class contact sheet crops a 96px cell") {
		val image = grid(10, 2, tile = 96)
		Class2dMontage.inferContactSheetCount(image.width, image.height) shouldBe 20
		val cropped = Class2dMontage.cropClass(image, classNum = 1, numClasses = 20)
		cropped.width shouldBe 96
		cropped.height shouldBe 96
	}

	test("session montage rank puts the fuller class first") {
		val classes = listOf(
			TwoDClassData(classNum = 1, numParticles = 10),
			TwoDClassData(classNum = 2, numParticles = 50),
			TwoDClassData(classNum = 3, numParticles = 10),
		)
		TwoDClasses.sessionTilePosition(classes, 2) shouldBe 1
		TwoDClasses.sessionTilePosition(classes, 1) shouldBe 2
		TwoDClasses.sessionTilePosition(classes, 3) shouldBe 3
		TwoDClasses.sessionTilePosition(emptyList(), 4) shouldBe 4
	}
})
