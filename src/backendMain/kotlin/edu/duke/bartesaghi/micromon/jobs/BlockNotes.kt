package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.linux.Filesystem
import edu.duke.bartesaghi.micromon.linux.userprocessor.Response.Stat
import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.deleteAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.deleteDirRecursivelyAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.listFolderFastAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.readBytesAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.statAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeBytesAs
import edu.duke.bartesaghi.micromon.services.BlockNotesData
import edu.duke.bartesaghi.micromon.services.IJobsService
import io.ktor.features.BadRequestException
import io.kvision.remote.ServiceException
import java.nio.file.Path
import java.util.Base64
import java.util.UUID
import kotlin.io.path.div


/**
 * Per-block lab notes stored beside the job: Markdown is the source, PDF is a rendered copy,
 * and pasted images live in `notes-images/`.
 *
 * Wiping a block's outputs must not delete these files. [snapshot] reads them first so the
 * caller can [NotesSnapshot.restore] into the recreated job directory.
 */
object BlockNotes {

	private const val MARKDOWN = "notes.md"
	private const val UPDATED = "notes.updated"
	private const val PDF = "notes.pdf"
	private const val IMAGES = "notes-images"
	private const val MAX_MARKDOWN_CHARS = 1_000_000
	private const val MAX_HTML_CHARS = 2_000_000
	private const val MAX_IMAGE_BYTES = 6_000_000

	private val imageName = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,80}$")
	private val referencedImages = Regex("""notes-images/([A-Za-z0-9][A-Za-z0-9._-]{0,80})""")

	fun isSafeImageName(name: String): Boolean =
		imageName.matches(name) && !name.contains("..")

	suspend fun read(job: Job): BlockNotesData {
		val markdown = readText(job, markdownPath(job)).orEmpty()
		val hasNotes = markdown.isNotBlank()
		return BlockNotesData(
			markdown = markdown,
			updatedMs = readUpdated(job),
			writable = false,
			hasNotes = hasNotes,
		)
	}

	/** True when `notes.md` exists and has text. An empty file is not notes. */
	suspend fun exists(job: Job): Boolean =
		!readText(job, markdownPath(job)).isNullOrBlank()

	suspend fun status(job: Job): BlockNotesData {
		val markdown = readText(job, markdownPath(job))
		return BlockNotesData(
			markdown = "",
			updatedMs = readUpdated(job),
			writable = false,
			hasNotes = !markdown.isNullOrBlank(),
		)
	}

	suspend fun write(job: Job, markdown: String): BlockNotesData {
		if (markdown.length > MAX_MARKDOWN_CHARS) {
			throw BadRequestException("Notes are too long")
		}
		val username = username(job)
		if (markdown.isBlank()) {
			deleteFiles(job)
			return BlockNotesData(markdown = "", updatedMs = null, writable = true, hasNotes = false)
		}
		job.dir.createDirsIfNeededAs(username)
		val updatedMs = System.currentTimeMillis()
		markdownPath(job).writeBytesAs(username, markdown.toByteArray(Charsets.UTF_8))
		updatedPath(job).writeBytesAs(username, updatedMs.toString().toByteArray(Charsets.UTF_8))
		deleteUnreferencedImages(job, markdown)
		return BlockNotesData(
			markdown = markdown,
			updatedMs = updatedMs,
			writable = true,
			hasNotes = true,
		)
	}

	suspend fun saveImage(job: Job, filename: String, mediaType: String, base64: String): String {
		val bytes = try {
			Base64.getMimeDecoder().decode(base64)
		} catch (t: IllegalArgumentException) {
			throw BadRequestException("Image data is not valid base64")
		}
		if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) {
			throw BadRequestException("Image must be between 1 byte and 6 MB")
		}
		val extension = extensionFor(mediaType, filename)
			?: throw BadRequestException("Unsupported image type")
		val name = "n${System.currentTimeMillis().toString(36)}-${UUID.randomUUID().toString().substring(0, 8)}.$extension"
		if (!isSafeImageName(name)) {
			throw ServiceException("Could not name the image")
		}
		val username = username(job)
		imagesDir(job).createDirsIfNeededAs(username)
		imagePath(job, name).writeBytesAs(username, bytes)
		return IJobsService.noteImageUrl(job.idOrThrow, name)
	}

	suspend fun readImage(job: Job, name: String): ByteArray {
		if (!isSafeImageName(name)) {
			throw BadRequestException("Unknown image")
		}
		val path = imagePath(job, name)
		if (!path.isFile(job)) {
			throw NoSuchElementException("image not found")
		}
		return path.readBytesAs(username(job))
	}

	suspend fun writePdf(job: Job, html: String) {
		if (html.length > MAX_HTML_CHARS) {
			throw BadRequestException("Notes are too long to export")
		}
		val username = username(job)
		val images = HashMap<String, ByteArray>()
		for (name in referencedImages.findAll(html).map { it.groupValues[1] }.toSet()) {
			val path = imagePath(job, name)
			if (isSafeImageName(name) && path.isFile(job)) {
				images[name] = path.readBytesAs(username)
			}
		}
		val pdf = try {
			NotesPdf.render(html, NotesHeader.forJob(job)) { name -> images[name] }
		} catch (t: Throwable) {
			throw ServiceException("Could not write the PDF: ${t.message ?: "unknown error"}")
		}
		job.dir.createDirsIfNeededAs(username)
		pdfPath(job).writeBytesAs(username, pdf)
	}

	suspend fun readPdf(job: Job): ByteArray? {
		val path = pdfPath(job)
		if (!path.isFile(job)) {
			return null
		}
		return path.readBytesAs(username(job))
	}

	suspend fun copy(from: Job, to: Job) {
		snapshot(from).restore(to)
	}

	suspend fun delete(job: Job) {
		deleteFiles(job)
	}

	/** Read note files into memory before a wipe renames the job directory away. */
	suspend fun snapshot(job: Job): NotesSnapshot {
		val images = mutableListOf<Pair<String, ByteArray>>()
		if (imagesDir(job).isDir(job)) {
			val listed = try {
				imagesDir(job).listFolderFastAs(username(job))
			} catch (_: Throwable) {
				null
			}
			for (file in listed.orEmpty()) {
				if (file.type != Filesystem.File.Type.Reg || !isSafeImageName(file.name)) {
					continue
				}
				images.add(file.name to imagePath(job, file.name).readBytesAs(username(job)))
			}
		}
		return NotesSnapshot(
			markdown = readBytesIfFile(job, markdownPath(job)),
			updated = readBytesIfFile(job, updatedPath(job)),
			pdf = readBytesIfFile(job, pdfPath(job)),
			images = images,
		)
	}

	fun imageContentType(name: String): String? =
		when (name.substringAfterLast('.', "").lowercase()) {
			"png" -> "image/png"
			"jpg", "jpeg" -> "image/jpeg"
			"gif" -> "image/gif"
			"webp" -> "image/webp"
			else -> null
		}

	private suspend fun deleteFiles(job: Job) {
		deleteIfExists(job, markdownPath(job))
		deleteIfExists(job, updatedPath(job))
		deleteIfExists(job, pdfPath(job))
		if (imagesDir(job).isDir(job)) {
			imagesDir(job).deleteDirRecursivelyAs(username(job))
		}
	}

	private suspend fun deleteUnreferencedImages(job: Job, markdown: String) {
		if (!imagesDir(job).isDir(job)) {
			return
		}
		val keep = referencedImages.findAll(markdown).map { it.groupValues[1] }.toSet()
		val listed = try {
			imagesDir(job).listFolderFastAs(username(job))
		} catch (_: Throwable) {
			null
		}
		for (file in listed.orEmpty()) {
			if (file.type == Filesystem.File.Type.Reg && isSafeImageName(file.name) && file.name !in keep) {
				deleteIfExists(job, imagePath(job, file.name))
			}
		}
	}

	private suspend fun readUpdated(job: Job): Long? =
		readText(job, updatedPath(job))?.trim()?.toLongOrNull()

	private suspend fun readText(job: Job, path: Path): String? =
		readBytesIfFile(job, path)?.toString(Charsets.UTF_8)

	private suspend fun readBytesIfFile(job: Job, path: Path): ByteArray? {
		if (!path.isFile(job)) {
			return null
		}
		return path.readBytesAs(username(job))
	}

	private suspend fun deleteIfExists(job: Job, path: Path) {
		if (path.isFile(job)) {
			path.deleteAs(username(job))
		}
	}

	private suspend fun Path.isFile(job: Job): Boolean =
		try {
			when (statAs(username(job))) {
				is Stat.File -> true
				else -> false
			}
		} catch (_: Throwable) {
			false
		}

	private suspend fun Path.isDir(job: Job): Boolean =
		try {
			when (statAs(username(job))) {
				Stat.Dir -> true
				else -> false
			}
		} catch (_: Throwable) {
			false
		}

	private fun username(job: Job) =
		job.projectOrThrow().osUsername

	private fun markdownPath(job: Job) = job.dir / MARKDOWN
	private fun updatedPath(job: Job) = job.dir / UPDATED
	private fun pdfPath(job: Job) = job.dir / PDF
	private fun imagesDir(job: Job) = job.dir / IMAGES
	private fun imagePath(job: Job, name: String) = imagesDir(job) / name

	private fun extensionFor(mediaType: String, filename: String): String? {
		val fromType = when (mediaType.lowercase().substringBefore(';').trim()) {
			"image/png" -> "png"
			"image/jpeg", "image/jpg" -> "jpg"
			"image/gif" -> "gif"
			"image/webp" -> "webp"
			else -> null
		}
		if (fromType != null) {
			return fromType
		}
		return when (filename.substringAfterLast('.', "").lowercase()) {
			"png", "jpg", "jpeg", "gif", "webp" ->
				if (filename.substringAfterLast('.').equals("jpeg", ignoreCase = true)) "jpg"
				else filename.substringAfterLast('.').lowercase()
			else -> null
		}
	}
}


class NotesSnapshot(
	private val markdown: ByteArray?,
	private val updated: ByteArray?,
	private val pdf: ByteArray?,
	private val images: List<Pair<String, ByteArray>>,
) {
	suspend fun restore(job: Job) {
		val text = markdown?.toString(Charsets.UTF_8)
		if (text.isNullOrBlank()) {
			return
		}
		val username = job.projectOrThrow().osUsername
		job.dir.createDirsIfNeededAs(username)
		markdown?.let { (job.dir / "notes.md").writeBytesAs(username, it) }
		updated?.let { (job.dir / "notes.updated").writeBytesAs(username, it) }
		pdf?.let { (job.dir / "notes.pdf").writeBytesAs(username, it) }
		if (images.isNotEmpty()) {
			val dir = job.dir / "notes-images"
			dir.createDirsIfNeededAs(username)
			for ((name, bytes) in images) {
				if (BlockNotes.isSafeImageName(name)) {
					(dir / name).writeBytesAs(username, bytes)
				}
			}
		}
	}
}
