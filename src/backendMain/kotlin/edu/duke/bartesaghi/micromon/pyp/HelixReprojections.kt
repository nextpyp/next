package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.ImageType
import edu.duke.bartesaghi.micromon.linux.userprocessor.WebCacheDir
import edu.duke.bartesaghi.micromon.linux.userprocessor.deleteAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.readBytesAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeBytesAs
import edu.duke.bartesaghi.micromon.mtime
import edu.duke.bartesaghi.micromon.resize
import edu.duke.bartesaghi.micromon.services.HelixReprojectionKind
import edu.duke.bartesaghi.micromon.services.ImageSize
import edu.duke.bartesaghi.micromon.slowIOs
import edu.duke.bartesaghi.micromon.write
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name


/**
 * Little-endian MRC mode-2 (float32) stacks. Relion's helix inimodel2d writes
 * class averages and reprojections in this form.
 */
object MrcStack {

	const val HEADER_BYTES = 1024
	const val MODE_FLOAT = 2

	data class Header(
		val nx: Int,
		val ny: Int,
		val nz: Int,
		val mode: Int,
		val nsymbt: Int,
	)

	fun header(bytes: ByteArray): Header {
		if (bytes.size < HEADER_BYTES) {
			throw IllegalArgumentException("MRC file is shorter than the header")
		}
		// 0x11 0x11 is the CCP4 big-endian machine stamp. These stacks are little-endian.
		if (bytes.size >= 214 && bytes[212] == 0x11.toByte() && bytes[213] == 0x11.toByte()) {
			throw IllegalArgumentException("MRC file is big-endian")
		}
		val buf = ByteBuffer.wrap(bytes, 0, HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
		val nx = buf.int
		val ny = buf.int
		val nz = buf.int
		val mode = buf.int
		buf.position(92)
		val nsymbt = buf.int
		if (mode != MODE_FLOAT) {
			throw IllegalArgumentException("MRC mode $mode is not float32")
		}
		if (nx <= 0 || ny <= 0 || nz <= 0) {
			throw IllegalArgumentException("MRC dimensions are empty")
		}
		if (nsymbt < 0) {
			throw IllegalArgumentException("MRC extended header length is negative")
		}
		return Header(nx, ny, nz, mode, nsymbt)
	}

	/** One slice, row-major `ny * nx`, first stored row first. [index] is 0-based. */
	fun slice(bytes: ByteArray, index: Int): FloatArray {
		val header = header(bytes)
		if (index !in 0 until header.nz) {
			throw IndexOutOfBoundsException("slice $index of ${header.nz}")
		}
		val pixels = header.nx.toLong() * header.ny
		if (pixels <= 0L || pixels > Int.MAX_VALUE) {
			throw IllegalArgumentException("MRC slice is too large")
		}
		val start = HEADER_BYTES.toLong() + header.nsymbt + index.toLong() * pixels * 4L
		val bytesNeeded = pixels * 4L
		if (start < 0 || start > Int.MAX_VALUE || start + bytesNeeded > bytes.size) {
			throw IllegalArgumentException("MRC slice $index is past the end of the file")
		}
		val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
		buf.position(start.toInt())
		return FloatArray(pixels.toInt()) { buf.float }
	}

	/** Contrast-stretch finite pixels to 8-bit gray, ignoring the outer 1% at each end. */
	fun toImage(pixels: FloatArray, nx: Int, ny: Int): BufferedImage {
		val image = BufferedImage(nx, ny, BufferedImage.TYPE_INT_RGB)
		val finite = ArrayList<Float>(pixels.size)
		for (value in pixels) {
			if (value.isFinite()) {
				finite.add(value)
			}
		}
		if (finite.isEmpty()) {
			return image
		}
		val sorted = finite.toFloatArray()
		sorted.sort()
		val lo = percentile(sorted, 0.01)
		val hi = percentile(sorted, 0.99)
		val span = hi - lo
		for (y in 0 until ny) {
			for (x in 0 until nx) {
				val value = pixels[y * nx + x]
				val unit = if (!value.isFinite() || span <= 0f) {
					0.5f
				} else {
					((value - lo) / span).coerceIn(0f, 1f)
				}
				val gray = (unit * 255f).toInt().coerceIn(0, 255)
				image.setRGB(x, y, (gray shl 16) or (gray shl 8) or gray)
			}
		}
		return image
	}

	private fun percentile(sorted: FloatArray, fraction: Double): Float {
		if (sorted.isEmpty()) {
			return 0f
		}
		val rank = fraction * (sorted.size - 1)
		val lo = rank.toInt().coerceIn(0, sorted.lastIndex)
		val hi = (lo + 1).coerceAtMost(sorted.lastIndex)
		val weight = (rank - lo).toFloat()
		return sorted[lo] * (1f - weight) + sorted[hi] * weight
	}
}


/**
 * `relion/HelixInimodel2d/run_itNNN_summed_classes.mrcs` and the matching
 * `run_itNNN_reprojections.mrcs`. The iteration is the highest summed-classes stack.
 */
object HelixReprojections {

	const val SUBDIR = "HelixInimodel2d"

	private val summedName = Regex("""run_it(\d+)_summed_classes\.mrcs""")

	data class Located(
		val iteration: Int?,
		val summed: Path?,
		val reprojections: Path?,
	) {
		companion object {
			val EMPTY = Located(null, null, null)
		}
	}

	fun dir(jobDir: Path): Path =
		jobDir / "relion" / SUBDIR

	private val reprojectionsName = Regex("""run_it(\d+)_reprojections\.mrcs""")

	/** Every iteration that has a summed-classes or reprojections stack, lowest first. */
	fun iterations(dir: Path): List<Located> {
		if (!dir.exists() || !dir.isDirectory()) {
			return emptyList()
		}
		val files = try {
			dir.listDirectoryEntries("run_it*_*.mrcs")
		} catch (_: Throwable) {
			return emptyList()
		}
		val byIteration = sortedMapOf<Int, Located>()
		for (path in files) {
			if (!path.isRegularFile()) {
				continue
			}
			val summed = summedName.matchEntire(path.name)
			val reprojections = reprojectionsName.matchEntire(path.name)
			val digits = summed?.groupValues?.get(1) ?: reprojections?.groupValues?.get(1) ?: continue
			val iteration = digits.toIntOrNull() ?: continue
			val current = byIteration[iteration] ?: Located(iteration, null, null)
			byIteration[iteration] = when {
				summed != null -> current.copy(summed = path)
				else -> current.copy(
					reprojections = path.takeIf { it.exists() && it.isRegularFile() }
				)
			}
		}
		return byIteration.values.toList()
	}

	/** Highest iteration that has a summed-classes stack. */
	fun locate(dir: Path): Located =
		iterations(dir)
			.filter { it.summed != null }
			.maxByOrNull { it.iteration ?: Int.MIN_VALUE }
			?: Located.EMPTY

	fun iterationOf(name: String): Int? =
		summedName.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()
}


/**
 * One decoded stack is shared by the slice-count call and every tile of that file.
 */
object HelixReprojectionImages {

	private data class Loaded(val mtimeMillis: Long, val bytes: ByteArray)

	private val loaded = object : LinkedHashMap<String, Loaded>(4, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Loaded>?) = size > 2
	}
	private val loadedLock = Any()
	private val gates = ConcurrentHashMap<String, Mutex>()

	data class StackInfo(val count: Int, val width: Int, val height: Int)

	suspend fun info(path: Path, username: String?): StackInfo? =
		try {
			val header = MrcStack.header(bytes(path, username))
			StackInfo(header.nz, header.nx, header.ny)
		} catch (_: Throwable) {
			null
		}

	suspend fun slice(
		wwwDir: WebCacheDir,
		path: Path,
		username: String?,
		cacheId: String,
		index: Int,
		size: ImageSize,
	): Path? {
		val srcMtime = path.mtime() ?: return null
		val cache = cachePath(wwwDir, cacheId, index, size)
		val cacheMtime = cache.mtime()
		if (cacheMtime != null && cacheMtime > srcMtime) {
			return cache
		}
		val fileBytes = try {
			bytes(path, username)
		} catch (_: Throwable) {
			return null
		}
		val header = try {
			MrcStack.header(fileBytes)
		} catch (_: Throwable) {
			return null
		}
		if (index !in 0 until header.nz) {
			return null
		}
		val image = try {
			slowIOs {
				MrcStack.toImage(MrcStack.slice(fileBytes, index), header.nx, header.ny)
					.fitLongEdge(size.approxWidth)
					.write(ImageType.Webp)
			}
		} catch (_: Throwable) {
			return null
		}
		wwwDir.createIfNeeded()
		if (cacheMtime != null) {
			cache.deleteAs(wwwDir.osUsername)
		}
		cache.writeBytesAs(wwwDir.osUsername, image)
		return cache
	}

	private suspend fun bytes(path: Path, username: String?): ByteArray {
		val srcMtime = path.mtime()?.toMillis()
			?: throw NoSuchElementException("missing MRC stack: $path")
		val key = path.toString()
		synchronized(loadedLock) {
			loaded[key]?.takeIf { it.mtimeMillis == srcMtime }?.bytes
		}?.let { return it }
		val gate = gates.computeIfAbsent(key) { Mutex() }
		return gate.withLock {
			synchronized(loadedLock) {
				loaded[key]?.takeIf { it.mtimeMillis == srcMtime }?.bytes
			}?.let { return@withLock it }
			val data = path.readBytesAs(username)
			synchronized(loadedLock) {
				loaded[key] = Loaded(srcMtime, data)
			}
			data
		}
	}

	private fun cachePath(wwwDir: WebCacheDir, cacheId: String, index: Int, size: ImageSize): Path {
		val key = WebCacheDir.Keys.helixReprojections.parameterized("$cacheId-$index-v2")
		return wwwDir.path / "${key.id}.${size.id}.${ImageType.Webp.extension}"
	}
}

/** Scale so the longer side is [edge]. Helical class images are much taller than they are wide. */
private fun BufferedImage.fitLongEdge(edge: Int): BufferedImage {
	val longEdge = maxOf(width, height)
	if (longEdge <= 0 || longEdge == edge) {
		return this
	}
	val fittedWidth = (width.toDouble() * edge / longEdge).toInt().coerceAtLeast(1)
	return resize(fittedWidth)
}
