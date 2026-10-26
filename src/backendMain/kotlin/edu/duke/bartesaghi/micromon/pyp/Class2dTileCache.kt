package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.ImageType
import edu.duke.bartesaghi.micromon.linux.userprocessor.WebCacheDir
import edu.duke.bartesaghi.micromon.linux.userprocessor.deleteAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeBytesAs
import edu.duke.bartesaghi.micromon.mtime
import edu.duke.bartesaghi.micromon.resize
import edu.duke.bartesaghi.micromon.services.ImageSize
import edu.duke.bartesaghi.micromon.slowIOs
import edu.duke.bartesaghi.micromon.write
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.awt.image.BufferedImage
import java.nio.file.Path
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import javax.imageio.stream.FileImageInputStream
import kotlin.io.path.div


/**
 * One collage decode is shared by every class tile. A 100-class gallery used to
 * decode the same WebP once per tile.
 */
object Class2dTileCache {

	private data class Decoded(val mtimeMillis: Long, val image: BufferedImage)

	private val decoded = object : LinkedHashMap<String, Decoded>(4, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Decoded>?) = size > 2
	}
	private val decodedLock = Any()
	private val gates = ConcurrentHashMap<String, Mutex>()

	suspend fun tile(
		wwwDir: WebCacheDir,
		imagePath: Path,
		twoDClassesId: String,
		classNum: Int,
		numClasses: Int,
		size: ImageSize,
		tileIndex: Int = classNum,
	): Path? {
		val srcMtime = imagePath.mtime() ?: return null
		val cache = cachePath(wwwDir, twoDClassesId, classNum, size)
		val cacheMtime = cache.mtime()
		if (cacheMtime != null && cacheMtime > srcMtime) {
			return cache
		}
		val montage = montage(imagePath, srcMtime.toMillis())
		val count = if (numClasses > 0) {
			numClasses
		} else {
			Class2dMontage.inferContactSheetCount(montage.width, montage.height)
		}
		if (count <= 0) {
			return null
		}
		val bytes = Class2dMontage.cropClass(montage, tileIndex, count)
			.resize(size.approxWidth)
			.write(ImageType.Webp)
		wwwDir.createIfNeeded()
		if (cacheMtime != null) {
			cache.deleteAs(wwwDir.osUsername)
		}
		cache.writeBytesAs(wwwDir.osUsername, bytes)
		return cache
	}

	private suspend fun montage(imagePath: Path, mtimeMillis: Long): BufferedImage {
		val key = imagePath.toString()
		synchronized(decodedLock) {
			decoded[key]?.takeIf { it.mtimeMillis == mtimeMillis }?.image
		}?.let { return it }
		val gate = gates.computeIfAbsent(key) { Mutex() }
		return gate.withLock {
			synchronized(decodedLock) {
				decoded[key]?.takeIf { it.mtimeMillis == mtimeMillis }?.image
			}?.let { return@withLock it }
			val image = slowIOs { readWebp(imagePath) }
			synchronized(decodedLock) {
				decoded[key] = Decoded(mtimeMillis, image)
			}
			image
		}
	}

	private fun cachePath(wwwDir: WebCacheDir, twoDClassesId: String, classNum: Int, size: ImageSize): Path {
		val key = WebCacheDir.Keys.twodClasses.parameterized("$twoDClassesId-class-$classNum-v3")
		return wwwDir.path / "${key.id}.${size.id}.${ImageType.Webp.extension}"
	}

	internal fun readWebp(path: Path): BufferedImage {
		val reader = ImageIO.getImageReadersByMIMEType(ImageType.Webp.mimeType())
			.takeIf { it.hasNext() }
			?.next()
			?: throw UnsupportedOperationException("ImageIO doesn't know how to read WebP at $path")
		try {
			FileImageInputStream(path.toFile()).use { input ->
				reader.input = input
				return reader.read(0)
			}
		} finally {
			reader.dispose()
		}
	}
}
