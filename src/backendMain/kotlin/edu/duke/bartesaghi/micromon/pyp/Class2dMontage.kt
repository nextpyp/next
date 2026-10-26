package edu.duke.bartesaghi.micromon.pyp

import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round


/**
 * Crops one class average from a PYP Class2D collage WebP.
 *
 * PYP writes a strip of square tiles (often one row: width = N * height),
 * not a ceil(sqrt(N)) grid. Using the squared-montage formula crops two
 * neighboring classes and leaves a black seam down the middle.
 *
 * The returned image is a standalone copy. AffineTransformOp.resize on a
 * [BufferedImage.getSubimage] view samples neighboring tiles.
 */
object Class2dMontage {

	/** Diagram thumbs show only this many class rows so the node matches a landscape 3D map tile. */
	const val DIAGRAM_THUMB_MAX_ROWS = 6

	/**
	 * Class count for a PYP session contact sheet when the database has no class rows.
	 * fypd uses 10 columns. A 960×192 sheet is 10×2 cells of 96 px.
	 */
	fun inferContactSheetCount(width: Int, height: Int): Int {
		if (width < 16 || height < 16) {
			return 0
		}
		val cols = 10
		val cell = width / cols
		if (cell >= 16) {
			val rows = height / cell
			val widthSlack = abs(width - cols * cell)
			val heightSlack = abs(height - rows * cell)
			if (rows >= 1 && widthSlack <= 1 && heightSlack <= 1 && (rows >= 2 || abs(height - cell) <= 1)) {
				return cols * rows
			}
		}
		val tiles = round(width.toDouble() / height).toInt()
		if (tiles >= 2 && abs(width.toDouble() / tiles - height) / height <= 0.08) {
			return tiles
		}
		return 0
	}

	fun cropClass(image: BufferedImage, classNum: Int, numClasses: Int): BufferedImage {
		val count = numClasses.coerceAtLeast(1)
		val montage = infer(image.width, image.height, count)
		val index = (classNum - 1).coerceIn(0, (montage.tilesX * montage.tilesY) - 1)
		val x = index % montage.tilesX
		val y = index / montage.tilesX
		return copyRegion(
			image,
			x * montage.tileWidth,
			y * montage.tileHeight,
			montage.tileWidth,
			montage.tileHeight
		)
	}

	/**
	 * Keep the first [maxRows] complete class rows. Used so the diagram
	 * thumbnail stays the same height as a 3D refinement map.
	 */
	fun cropToMaxRows(image: BufferedImage, numClasses: Int, maxRows: Int): BufferedImage {
		if (maxRows <= 0 || image.height <= 0) {
			return image
		}
		val montage = infer(image.width, image.height, numClasses.coerceAtLeast(1))
		if (montage.tilesY <= maxRows) {
			return image
		}
		val height = (montage.tileHeight * maxRows).coerceAtMost(image.height).coerceAtLeast(1)
		return copyRegion(image, 0, 0, image.width, height)
	}

	/**
	 * Keep the first [DIAGRAM_THUMB_MAX_ROWS] class rows. A 10-class-wide
	 * grid then sits between a square collage and a landscape 3D map thumb.
	 */
	fun cropForDiagramThumb(image: BufferedImage, numClasses: Int): BufferedImage {
		if (numClasses <= 0) {
			val maxH = (image.width * DIAGRAM_THUMB_MAX_ROWS / 10).coerceAtLeast(1)
			if (image.height <= maxH) {
				return image
			}
			return copyRegion(image, 0, 0, image.width, maxH.coerceAtMost(image.height))
		}
		return cropToMaxRows(image, numClasses, DIAGRAM_THUMB_MAX_ROWS)
	}

	internal fun infer(width: Int, height: Int, numClasses: Int): MontageSizes {
		val count = numClasses.coerceAtLeast(1)
		val packed = squareTilePacking(width, height, count)
		if (packed != null) {
			return packed
		}
		return MontageSizes.fromSquaredMontageImage(width, height, count)
	}

	/**
	 * Find a grid of nearly-square tiles that covers [numClasses] and matches
	 * the image aspect. Handles a single row (PYP's usual layout) and wrapped rows.
	 */
	private fun squareTilePacking(width: Int, height: Int, numClasses: Int): MontageSizes? {
		if (width < 8 || height < 8) return null
		var best: MontageSizes? = null
		var bestScore = Double.POSITIVE_INFINITY

		val maxRows = min(numClasses, max(1, height / 16))
		for (tilesY in 1..maxRows) {
			val tileH = height / tilesY
			if (tileH < 16) continue
			val tilesXFromAspect = max(1, (width + tileH / 2) / tileH)
			val tilesXNeeded = ceil(numClasses.toDouble() / tilesY).toInt().coerceAtLeast(1)
			val tilesX = max(tilesXFromAspect, tilesXNeeded)
			if (tilesX * tilesY < numClasses) continue

			val leftover = abs(width - tilesX * tileH)
			if (leftover > max(4, tileH / 8)) continue

			val tileW = width / tilesX
			if (tileW < 16) continue
			val squareErr = abs(tileW - tileH).toDouble() / max(tileW, tileH)
			if (squareErr > 0.2) continue

			val extra = (tilesX * tilesY - numClasses).toDouble() / tilesX / tilesY
			val score = squareErr * 8 + leftover / tileH.toDouble() + extra
			if (score < bestScore) {
				bestScore = score
				best = MontageSizes(
					numTiles = max(numClasses, tilesX * tilesY),
					tilesX = tilesX,
					tilesY = tilesY,
					tileWidth = tileW,
					tileHeight = height / tilesY
				)
			}
		}

		// One-row strip even when class count is missing or too low
		if (best == null && width > height) {
			val tilesX = max(1, (round(width.toDouble() / height)).toInt())
			if (tilesX >= 2 && abs(width.toDouble() / tilesX - height) / height <= 0.08) {
				best = MontageSizes(
					numTiles = tilesX,
					tilesX = tilesX,
					tilesY = 1,
					tileWidth = width / tilesX,
					tileHeight = height
				)
			}
		}
		return best
	}

	private fun copyRegion(src: BufferedImage, x: Int, y: Int, width: Int, height: Int): BufferedImage {
		val x0 = x.coerceIn(0, (src.width - 1).coerceAtLeast(0))
		val y0 = y.coerceIn(0, (src.height - 1).coerceAtLeast(0))
		val w = width.coerceAtMost(src.width - x0).coerceAtLeast(1)
		val h = height.coerceAtMost(src.height - y0).coerceAtLeast(1)
		val type = when (src.type) {
			BufferedImage.TYPE_CUSTOM, 0 -> BufferedImage.TYPE_INT_ARGB
			else -> src.type
		}
		val out = BufferedImage(w, h, type)
		val g = out.createGraphics()
		g.drawImage(src, 0, 0, w, h, x0, y0, x0 + w, y0 + h, null)
		g.dispose()
		return out
	}
}
