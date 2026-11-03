package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.ImageType
import edu.duke.bartesaghi.micromon.linux.userprocessor.WebCacheDir
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeBytesAs
import edu.duke.bartesaghi.micromon.pyp.Class2dStarParser
import edu.duke.bartesaghi.micromon.services.ImageSize
import edu.duke.bartesaghi.micromon.slowIOs
import edu.duke.bartesaghi.micromon.write
import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.imageio.stream.FileImageInputStream
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.readLines


enum class ExtractGalleryKind(val suffix: String) {
	StackAvg("_stack_avg.webp"),
	ZProj("_zproj.webp")
}

enum class ExtractArtifactKind {
	SpaParticles,
	TomoStacks,
	TomoSubvols
}


object ExtractGallery {

	const val LIST_NAME = "extract_gallery.txt"
	const val MONTAGE_NAME = "extract_gallery.webp"
	const val GALLERY_COUNT = 10
	const val MONTAGE_COLS = 3
	const val MONTAGE_ROWS = 2
	const val THUMB_COUNT = MONTAGE_COLS * MONTAGE_ROWS
	const val MONTAGE_GAP = 2

	fun listPath(jobDir: Path): Path =
		jobDir / "webp" / LIST_NAME

	fun montagePath(jobDir: Path): Path =
		jobDir / "webp" / MONTAGE_NAME

	fun readNames(jobDir: Path): List<String> {
		val path = listPath(jobDir)
		if (!path.exists() || !path.isRegularFile()) {
			return emptyList()
		}
		return path.readLines()
			.map { it.trim() }
			.filter { it.isNotEmpty() }
	}

	fun imagePath(jobDir: Path, name: String, kind: ExtractGalleryKind): Path =
		jobDir / "webp" / "${name}${kind.suffix}"

	fun isSafeName(name: String): Boolean =
		name.isNotEmpty() && '/' !in name && '\\' !in name && ".." !in name

	fun kindFor(job: Job): ExtractGalleryKind =
		when (job) {
			is TomographySubvolExtractJob -> ExtractGalleryKind.ZProj
			else -> ExtractGalleryKind.StackAvg
		}

	fun imageUrl(jobId: String, name: String, size: ImageSize): String =
		"/kv/jobs/$jobId/extractGallery/$name/image/${size.id}"

	fun imageUrls(jobId: String, names: List<String>, size: ImageSize = ImageSize.Small): List<String> =
		names.map { imageUrl(jobId, it, size) }

	fun listedOrDiscovered(jobDir: Path, kind: ExtractGalleryKind): List<String> {
		val listed = readNames(jobDir).filter { name ->
			imagePath(jobDir, name, kind).let { it.exists() && it.isRegularFile() }
		}
		if (listed.isNotEmpty()) {
			return listed
		}
		return discoverNames(jobDir, kind)
	}

	fun galleryNames(jobDir: Path, kind: ExtractGalleryKind): List<String> =
		listedOrDiscovered(jobDir, kind).take(GALLERY_COUNT)

	/**
	 * Particles that went into each gallery average.
	 * A per-series STAR has one row per particle. After native stack extraction merges,
	 * that file is removed and the same rows live in the combined STAR under `_rlnTomoName`.
	 * Warp stores one stack per particle.
	 */
	fun particleCounts(jobDir: Path, names: List<String>): List<Long> {
		if (JobDataLoadContext.skipFilesystemCounts) {
			return emptyList()
		}
		return names.map { particleCount(jobDir, it) }
	}

	fun particleCount(jobDir: Path, name: String): Long {
		if (!isSafeName(name)) {
			return 0
		}
		val fromSeries = countStarParticles(jobDir / "relion" / "${name}_particles.star")
		if (fromSeries > 0) {
			return fromSeries
		}
		val fromSpaExtract = countStarParticles(
			jobDir / "relion" / "Extract" / "Micrographs" / "${name}_extract.star"
		)
		if (fromSpaExtract > 0) {
			return fromSpaExtract
		}
		val fromCombined = countNamedInCombinedStars(jobDir, name)
		if (fromCombined > 0) {
			return fromCombined
		}
		val warpDir = (jobDir / "warp" / "warp_tiltseries" / "particleseries" / name).toFile()
		if (!warpDir.isDirectory) {
			return 0
		}
		return warpDir.listFiles()
			?.count { file ->
				file.isFile && file.name.startsWith("${name}_") && file.name.endsWith(".mrcs")
			}
			?.toLong()
			?: 0
	}

	/** Particles for [name] in combined relion particle STAR files, not the per-series file. */
	private fun countNamedInCombinedStars(jobDir: Path, name: String): Long {
		val relionDir = (jobDir / "relion").toFile()
		if (!relionDir.isDirectory) {
			return 0
		}
		var total = 0L
		relionDir.listFiles()?.forEach { file ->
			if (!file.isFile || !file.name.endsWith("_particles.star") || file.name == "${name}_particles.star") {
				return@forEach
			}
			total += Class2dStarParser.countParticlesNamed(file.toPath(), name).toLong()
		}
		return total
	}

	fun previewNames(jobDir: Path, kind: ExtractGalleryKind): List<String> =
		galleryNames(jobDir, kind).take(THUMB_COUNT)

	fun discoverNames(jobDir: Path, kind: ExtractGalleryKind): List<String> {
		val dir = (jobDir / "webp").toFile()
		if (!dir.isDirectory) {
			return emptyList()
		}
		return dir.listFiles()
			?.mapNotNull { file ->
				val name = file.name
				if (file.isFile && name.endsWith(kind.suffix)) {
					name.removeSuffix(kind.suffix)
				} else {
					null
				}
			}
			?.sorted()
			?: emptyList()
	}

	fun montageUrl(jobId: String, size: ImageSize = ImageSize.Small): String =
		"/kv/jobs/$jobId/extractGalleryMontage/image/${size.id}"

	fun diagramImageUrl(jobId: String, jobDir: Path, kind: ExtractGalleryKind): String =
		diagramImageUrl(jobId, jobDir, galleryNames(jobDir, kind))

	fun diagramImageUrl(jobId: String, jobDir: Path, galleryNames: List<String>): String {
		if (hasMontage(jobDir) || galleryNames.isNotEmpty()) {
			return montageUrl(jobId)
		}
		return "img/placeholder/${ImageSize.Small.id}"
	}

	fun hasMontage(jobDir: Path): Boolean {
		val path = montagePath(jobDir)
		return path.exists() && path.isRegularFile()
	}

	fun composeTiles(images: List<BufferedImage>): BufferedImage {
		val tiles = images.take(THUMB_COUNT)
		val tileW = tiles.maxOf { it.width }
		val tileH = tiles.maxOf { it.height }
		val outW = tileW * MONTAGE_COLS + MONTAGE_GAP * (MONTAGE_COLS + 1)
		val outH = tileH * MONTAGE_ROWS + MONTAGE_GAP * (MONTAGE_ROWS + 1)
		val out = BufferedImage(outW, outH, BufferedImage.TYPE_INT_ARGB)
		val g = out.createGraphics()
		try {
			g.color = Color.BLACK
			g.fillRect(0, 0, outW, outH)
			tiles.forEachIndexed { index, img ->
				val row = index / MONTAGE_COLS
				val col = index % MONTAGE_COLS
				val x = MONTAGE_GAP + col * (tileW + MONTAGE_GAP) + (tileW - img.width) / 2
				val y = MONTAGE_GAP + row * (tileH + MONTAGE_GAP) + (tileH - img.height) / 2
				g.drawImage(img, x, y, null)
			}
		} finally {
			g.dispose()
		}
		return out
	}

	suspend fun sourceMontage(jobDir: Path, wwwDir: WebCacheDir, kind: ExtractGalleryKind): Path? {
		val ready = montagePath(jobDir)
		if (ready.exists() && ready.isRegularFile()) {
			return ready
		}
		val cached = wwwDir.path / MONTAGE_NAME
		if (cached.exists() && cached.isRegularFile()) {
			return cached
		}
		val names = previewNames(jobDir, kind)
		val images = names.mapNotNull { name ->
			val path = imagePath(jobDir, name, kind)
			if (path.exists() && path.isRegularFile()) readWebp(path) else null
		}
		if (images.isNotEmpty()) {
			try {
				wwwDir.createIfNeeded()
				cached.writeBytesAs(wwwDir.osUsername, toRgb(composeTiles(images)).write(ImageType.Webp))
				if (cached.exists() && cached.isRegularFile()) {
					return cached
				}
			} catch (_: Throwable) {
				// fall through to the first tile so the card is not blank
			}
		}
		return names.firstOrNull()
			?.let { imagePath(jobDir, it, kind) }
			?.takeIf { it.exists() && it.isRegularFile() }
	}

	private fun toRgb(image: BufferedImage): BufferedImage {
		if (image.type == BufferedImage.TYPE_INT_RGB) {
			return image
		}
		val rgb = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
		val g = rgb.createGraphics()
		try {
			g.color = Color.BLACK
			g.fillRect(0, 0, rgb.width, rgb.height)
			g.drawImage(image, 0, 0, null)
		} finally {
			g.dispose()
		}
		return rgb
	}

	private suspend fun readWebp(path: Path): BufferedImage? {
		val reader = ImageIO.getImageReadersByMIMEType(ImageType.Webp.mimeType())
			.takeIf { it.hasNext() }
			?.next()
			?: return null
		return try {
			slowIOs {
				FileImageInputStream(path.toFile()).use { stream ->
					reader.input = stream
					reader.read(0)
				}
			}
		} catch (_: Throwable) {
			null
		} finally {
			reader.dispose()
		}
	}

	fun countLines(path: Path): Long {
		if (!path.exists() || !path.isRegularFile()) {
			return 0
		}
		return path.readLines().count { it.trim().isNotEmpty() }.toLong()
	}

	fun countStarParticles(starFile: Path): Long =
		Class2dStarParser.countParticleRows(starFile).toLong()

	/**
	 * Particle rows in frealign/{job}_original_volumes.txt.
	 * One file, one row per extracted sub-volume. Null when that file is not written yet.
	 */
	fun countVolumeRows(jobDir: Path): Long? {
		val frealign = (jobDir / "frealign").toFile()
		if (!frealign.isDirectory) {
			return null
		}
		val volumes = frealign.listFiles()
			?.filter { it.isFile && it.name.endsWith("_original_volumes.txt") }
			?.maxByOrNull { it.lastModified() }
			?: return null
		var count = 0L
		volumes.bufferedReader().use { reader ->
			while (true) {
				val line = reader.readLine() ?: break
				val trimmed = line.trim()
				if (trimmed.isEmpty() || trimmed.startsWith("number", ignoreCase = true)) {
					continue
				}
				count++
			}
		}
		return count
	}

	/**
	 * Particle rows written by tomography stack extraction.
	 * Warp export puts `{job}_particles.star` in `relion/`, not `relion/stacks/particles.star`.
	 */
	fun countStackParticles(jobDir: Path): Long {
		val stars = mutableListOf<Path>()
		stars.add(jobDir / "relion" / "stacks" / "particles.star")
		val relionDir = (jobDir / "relion").toFile()
		if (relionDir.isDirectory) {
			relionDir.listFiles()
				?.filter { it.name.endsWith("_particles.star") }
				?.forEach { stars.add(it.toPath()) }
		}
		jobDir.toFile().listFiles()
			?.filter { it.name.endsWith("_particles.star") }
			?.forEach { stars.add(it.toPath()) }
		stars.forEach { star ->
			val count = countStarParticles(star)
			if (count > 0) {
				return count
			}
		}
		val stacks = jobDir / "relion" / "stacks"
		if (!stacks.exists()) {
			return 0
		}
		return stacks.toFile().listFiles()
			?.count { it.name.endsWith("_stack.mrcs") }
			?.toLong()
			?: 0
	}

	/**
	 * Bytes in the image products this block wrote.
	 * Null on a project-wide load, which does not walk the filesystem.
	 * Symlinks are skipped so linked micrographs are not counted as extracts.
	 */
	fun artifactBytes(jobDir: Path, kind: ExtractArtifactKind): Long? {
		if (JobDataLoadContext.skipFilesystemCounts) {
			return null
		}
		return measureArtifactBytes(jobDir, kind)
	}

	/** Directory listing of image products. Does not read file contents. */
	fun measureArtifactBytes(jobDir: Path, kind: ExtractArtifactKind): Long =
		when (kind) {
			ExtractArtifactKind.SpaParticles -> sumMatching(
				jobDir / "relion" / "Extract" / "Micrographs"
			) { name -> name.endsWith(".mrcs") || name.endsWith(".mrc") }
			ExtractArtifactKind.TomoStacks ->
				sumMatching(jobDir / "relion" / "stacks") { name ->
					name.endsWith("_stack.mrcs") || name.endsWith("_stack.mrc")
				} + sumNestedMatching(
					jobDir / "warp" / "warp_tiltseries" / "particleseries"
				) { name -> name.endsWith(".mrcs") }
			ExtractArtifactKind.TomoSubvols -> sumMatching(jobDir / "sva") { name ->
				"_spk" in name && name.endsWith(".rec")
			}
		}

	private fun sumMatching(dir: Path, include: (String) -> Boolean): Long {
		val folder = dir.toFile()
		if (!folder.isDirectory) {
			return 0
		}
		var total = 0L
		folder.listFiles()?.forEach { file ->
			if (file.isFile && !Files.isSymbolicLink(file.toPath()) && include(file.name)) {
				total += file.length()
			}
		}
		return total
	}

	private fun sumNestedMatching(dir: Path, include: (String) -> Boolean): Long {
		val folder = dir.toFile()
		if (!folder.isDirectory) {
			return 0
		}
		var total = 0L
		folder.listFiles()?.forEach { child ->
			if (child.isDirectory && !Files.isSymbolicLink(child.toPath())) {
				total += sumMatching(child.toPath(), include)
			}
		}
		return total
	}

	/** Tilt-series represented by a `.films` list, including a final line with no newline. */
	fun countFilms(jobDir: Path): Long? {
		val films = jobDir.toFile().listFiles()?.firstOrNull { it.name.endsWith(".films") }
			?: return null
		return countLines(films.toPath())
	}
}
