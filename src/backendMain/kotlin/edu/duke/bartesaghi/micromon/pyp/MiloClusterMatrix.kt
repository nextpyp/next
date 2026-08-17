package edu.duke.bartesaghi.micromon.pyp

import java.awt.Color
import java.awt.image.BufferedImage
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt


/** Crops one cluster row from the MiLoPYP nearest-neighbor matrix WebP. */
object MiloClusterMatrix {

	fun cropRow(
		image: BufferedImage,
		clusterNum: Int,
		numClusters: Int,
		particleCounts: List<Int> = emptyList()
	): BufferedImage {
		val n = numClusters.coerceAtLeast(1)
		val index = (clusterNum - 1).coerceIn(0, n - 1)
		val occupied = occupiedIndices(n, particleCounts)
		val expectedRows = if (occupied.isEmpty()) n else occupied.size
		val runs = resolveRuns(image, expectedRows)
		val grid = sharedTileGrid(image, runs)
		val run = pickRun(runs, image, index, n, occupied)
			?: return copyTilesOnWhite(image, 0, 0, 1, 1, grid.w, grid.h, 0, 0)
		return copyTilesOnWhite(
			src = image,
			srcX = grid.x,
			srcY = run.y,
			tileW = grid.w,
			tileH = run.h,
			canvasW = grid.w,
			canvasH = grid.h,
			padX = 0,
			padY = 0
		)
	}

	/**
	 * New PYP matrices use hspace=0, so cluster rows touch and a white-gap
	 * scan collapses into one band. Slice that flush figure into equal rows.
	 * Older figures with ~23px gutters still use the detected runs.
	 */
	private fun resolveRuns(image: BufferedImage, expected: Int): List<Box> {
		val detected = detectTileRows(image)
		if (shouldUseEqualSlices(detected, image, expected)) {
			return equalRowSlices(image, expected)
		}
		return completeRuns(detected, image, expected)
	}

	private fun shouldUseEqualSlices(runs: List<Box>, image: BufferedImage, expected: Int): Boolean {
		if (expected <= 1) {
			return false
		}
		if (runs.isEmpty()) {
			return true
		}
		if (runs.size >= expected) {
			return false
		}
		val expectedH = (image.height.toDouble() / expected).coerceAtLeast(1.0)
		return runs.any { it.h > expectedH * 1.8 }
	}

	private fun equalRowSlices(image: BufferedImage, expected: Int): List<Box> {
		val box = flushFigureBox(image)
		val count = expected.coerceAtLeast(1)
		// Same height for every row. A 155px slice on a 154.13px pitch
		// pulls in the next row's top border (the 1px seam in the UI).
		val rowH = (box.h / count).coerceAtLeast(1)
		return (0 until count).map { i ->
			Box(box.x, box.y + i * rowH, box.w, rowH)
		}
	}

	/**
	 * Vertical extent of the flush matrix, including sparse last rows that
	 * are only a few tiles (below the 0.20 fill used by [contentBox]).
	 * Drops the 1–2px antialiased halo so later rows do not start early.
	 */
	private fun flushFigureBox(image: BufferedImage): Box {
		if (image.width < 8 || image.height < 8) {
			return Box(0, 0, image.width.coerceAtLeast(1), image.height.coerceAtLeast(1))
		}
		val left = firstContentColumn(image, fromStart = true)
		val right = firstContentColumn(image, fromStart = false)
		var top = firstInkRow(image, fromStart = true)
		var bottom = firstInkRow(image, fromStart = false)
		if (left < 0 || right < 0 || top < 0 || bottom < 0 || right <= left || bottom <= top) {
			return Box(0, 0, image.width, image.height)
		}
		while (top < bottom && isHaloRow(image, top)) {
			top += 1
		}
		while (bottom > top && isHaloRow(image, bottom)) {
			bottom -= 1
		}
		return Box(left, top, right - left + 1, bottom - top + 1)
	}

	/** Pale antialiased border just outside the first/last real tile row. */
	private fun isHaloRow(image: BufferedImage, y: Int): Boolean {
		val w = image.width
		val step = if (w > 400) 2 else 1
		var ink = 0
		var pale = 0
		var x = 0
		while (x < w) {
			val rgb = image.getRGB(x, y)
			if (!isFigureBackground(rgb)) {
				ink += 1
				val r = (rgb ushr 16) and 0xff
				val g = (rgb ushr 8) and 0xff
				val b = rgb and 0xff
				if ((r + g + b) / 3 >= 210) {
					pale += 1
				}
			}
			x += step
		}
		return ink > 0 && pale * 2 >= ink
	}

	private fun firstInkRow(image: BufferedImage, fromStart: Boolean): Int {
		val w = image.width
		val h = image.height
		val step = if (w > 400) 2 else 1
		val ys = if (fromStart) 0 until h else (h - 1) downTo 0
		for (y in ys) {
			if (nonBackgroundFraction(w, step) { x -> image.getRGB(x, y) } >= 0.02) {
				return y
			}
		}
		return -1
	}

	/**
	 * Real tile rows when the figure has white gutters. Sparse rows (1–2 tiles)
	 * only occupy the left columns, so the scan includes the left edge and uses
	 * a low fill threshold.
	 */
	private fun detectTileRows(image: BufferedImage): List<Box> {
		if (image.width < 8 || image.height < 8) {
			return emptyList()
		}
		val x0 = image.width / 40
		val x1 = image.width - (image.width / 40).coerceAtLeast(1)
		val span = (x1 - x0).coerceAtLeast(1)
		val step = if (span > 400) 2 else 1
		fun rowFrac(y: Int): Double =
			nonBackgroundFraction(span, step) { i -> image.getRGB(x0 + i, y) }
		val runs = ArrayList<Box>()
		var y = 0
		while (y < image.height) {
			if (rowFrac(y) >= 0.04) {
				val y0 = y
				while (y < image.height && rowFrac(y) >= 0.04) {
					y += 1
				}
				val h = y - y0
				if (h >= 40) {
					runs.add(Box(0, y0, 0, h))
				}
			} else {
				y += 1
			}
		}
		return runs
	}

	/**
	 * One x/width/height for every row so columns line up. Left edge uses a
	 * high threshold so the baked-in cluster labels (wider on "30" than "1")
	 * are not part of the crop.
	 */
	private fun sharedTileGrid(image: BufferedImage, runs: List<Box>): Box {
		if (runs.isEmpty()) {
			val box = contentBox(image)
			return Box(box.x, 0, box.w, (box.h / 2).coerceAtLeast(1))
		}
		val lefts = ArrayList<Int>(runs.size)
		val rights = ArrayList<Int>(runs.size)
		for (run in runs) {
			val left = firstTileColumn(image, run.y, run.h, fromStart = true)
			val right = firstTileColumn(image, run.y, run.h, fromStart = false)
			if (left >= 0 && right > left) {
				lefts.add(left)
				rights.add(right)
			}
		}
		val x = if (lefts.isEmpty()) 0 else median(lefts)
		val r = if (rights.isEmpty()) image.width - 1 else rights.maxOrNull() ?: (image.width - 1)
		val h = median(runs.map { it.h })
		return Box(x, 0, (r - x + 1).coerceAtLeast(1), h.coerceAtLeast(1))
	}

	private fun occupiedIndices(n: Int, particleCounts: List<Int>): List<Int> {
		if (particleCounts.size < n) {
			return emptyList()
		}
		val occupied = (0 until n).filter { particleCounts[it] > 0 }
		return if (occupied.isEmpty() || occupied.size == n) emptyList() else occupied
	}

	/**
	 * PYP skips empty clusters, so figure rows are only the occupied IDs in order.
	 * Never snap two cluster IDs onto the same detected run.
	 */
	private fun pickRun(
		runs: List<Box>,
		image: BufferedImage,
		index: Int,
		n: Int,
		occupied: List<Int>
	): Box? {
		if (runs.isEmpty()) {
			val box = contentBox(image)
			val y = box.y + (index * box.h.toDouble() / n).roundToInt()
			val h = (box.h.toDouble() / n).roundToInt().coerceAtLeast(1)
			return Box(box.x, y, box.w, h)
		}
		if (runs.size == n) {
			return runs.getOrNull(index)
		}
		if (occupied.isNotEmpty() && runs.size == occupied.size) {
			val pos = occupied.indexOf(index)
			return if (pos >= 0) runs[pos] else null
		}
		return runs.getOrNull(index)
	}

	/** Insert missing rows in oversized gaps when sparse tiles were still missed. */
	private fun completeRuns(runs: List<Box>, image: BufferedImage, expected: Int): List<Box> {
		if (runs.isEmpty() || expected <= 0 || runs.size >= expected) {
			return runs
		}
		val hMed = median(runs.map { it.h }).coerceAtLeast(1)
		val pitches = ArrayList<Int>()
		for (i in 1 until runs.size) {
			val pitch = runs[i].y - runs[i - 1].y
			if (pitch > 0 && pitch < hMed * 3) {
				pitches.add(pitch)
			}
		}
		val pitch = (if (pitches.isEmpty()) hMed + 22 else median(pitches)).coerceAtLeast(1)
		val out = ArrayList<Box>(expected)
		out.add(runs[0])
		for (i in 1 until runs.size) {
			val prev = out.last()
			val next = runs[i]
			val slots = ((next.y - prev.y).toDouble() / pitch).roundToInt().coerceAtLeast(1)
			val remainingDetected = runs.size - i
			val need = expected - (out.size + remainingDetected)
			val insert = min(slots - 1, need.coerceAtLeast(0))
			for (k in 1..insert) {
				out.add(Box(0, (prev.y + k * pitch).coerceIn(0, image.height - 1), 0, hMed))
			}
			out.add(next)
		}
		val last = out.last()
		val trailing = expected - out.size
		for (k in 1..trailing) {
			val y = last.y + k * pitch
			if (y + hMed / 2 >= image.height) {
				break
			}
			out.add(Box(0, y, 0, hMed))
		}
		return out
	}

	private fun firstTileColumn(image: BufferedImage, y: Int, height: Int, fromStart: Boolean): Int {
		val w = image.width
		val y0 = y.coerceAtLeast(0)
		val y1 = (y + height).coerceAtMost(image.height)
		if (y1 <= y0) {
			return -1
		}
		val span = y1 - y0
		val step = if (span > 80) 2 else 1
		val xs = if (fromStart) 0 until w else (w - 1) downTo 0
		for (x in xs) {
			// Labels are sparse (~0.2); thumbnails fill the row (~0.8).
			if (nonBackgroundFraction(span, step) { i -> image.getRGB(x, y0 + i) } >= 0.45) {
				return x
			}
		}
		return -1
	}

	private fun median(values: List<Int>): Int {
		if (values.isEmpty()) {
			return 0
		}
		val sorted = values.sorted()
		return sorted[sorted.size / 2]
	}

	internal fun contentBox(image: BufferedImage): Box {
		if (image.width < 8 || image.height < 8) {
			return Box(0, 0, image.width.coerceAtLeast(1), image.height.coerceAtLeast(1))
		}
		val left = firstContentColumn(image, fromStart = true)
		val right = firstContentColumn(image, fromStart = false)
		val top = firstContentRow(image, fromStart = true)
		val bottom = firstContentRow(image, fromStart = false)
		if (left < 0 || right < 0 || top < 0 || bottom < 0 || right <= left || bottom <= top) {
			return Box(0, 0, image.width, image.height)
		}
		return Box(left, top, right - left + 1, bottom - top + 1)
	}

	private fun firstContentColumn(image: BufferedImage, fromStart: Boolean): Int {
		val w = image.width
		val h = image.height
		val step = if (h > 120) 2 else 1
		val xs = if (fromStart) 0 until w else (w - 1) downTo 0
		for (x in xs) {
			if (nonBackgroundFraction(h, step) { y -> image.getRGB(x, y) } >= 0.30) {
				return x
			}
		}
		return -1
	}

	private fun firstContentRow(image: BufferedImage, fromStart: Boolean): Int {
		val w = image.width
		val h = image.height
		val step = if (w > 400) 2 else 1
		val ys = if (fromStart) 0 until h else (h - 1) downTo 0
		for (y in ys) {
			if (nonBackgroundFraction(w, step) { x -> image.getRGB(x, y) } >= 0.20) {
				return y
			}
		}
		return -1
	}

	private inline fun nonBackgroundFraction(length: Int, step: Int, pixel: (Int) -> Int): Double {
		var nonBackground = 0
		var samples = 0
		var i = 0
		while (i < length) {
			if (!isFigureBackground(pixel(i))) {
				nonBackground += 1
			}
			samples += 1
			i += step
		}
		return if (samples == 0) 0.0 else nonBackground.toDouble() / samples
	}

	private fun isFigureBackground(rgb: Int): Boolean {
		val r = (rgb ushr 16) and 0xff
		val g = (rgb ushr 8) and 0xff
		val b = rgb and 0xff
		val mn = min(r, min(g, b))
		val mx = max(r, max(g, b))
		return mn >= 240 && mx - mn <= 20
	}

	internal data class Box(val x: Int, val y: Int, val w: Int, val h: Int)

	private fun copyTilesOnWhite(
		src: BufferedImage,
		srcX: Int,
		srcY: Int,
		tileW: Int,
		tileH: Int,
		canvasW: Int,
		canvasH: Int,
		padX: Int,
		padY: Int
	): BufferedImage {
		val width = (canvasW + 2 * padX).coerceAtLeast(1)
		val height = (canvasH + 2 * padY).coerceAtLeast(1)
		val out = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
		val g = out.createGraphics()
		g.color = Color.WHITE
		g.fillRect(0, 0, width, height)
		val x0 = srcX.coerceAtLeast(0)
		val y0 = srcY.coerceAtLeast(0)
		val copyW = min(tileW, src.width - x0)
		val copyH = min(tileH, src.height - y0)
		val destX = padX
		val destY = padY + (canvasH - tileH) / 2
		if (copyW > 0 && copyH > 0) {
			g.drawImage(src, destX, destY, destX + copyW, destY + copyH, x0, y0, x0 + copyW, y0 + copyH, null)
		}
		g.dispose()
		return out
	}
}
