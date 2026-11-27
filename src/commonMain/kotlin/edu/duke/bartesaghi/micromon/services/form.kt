package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.div
import edu.duke.bartesaghi.micromon.pyp.MdocPreview
import edu.duke.bartesaghi.micromon.pyp.MoviePatternPreview
import edu.duke.bartesaghi.micromon.pyp.MoviePatternSuggestion
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import io.kvision.remote.RemoteOption
import kotlinx.serialization.Serializable


@KVService
interface IFormService {

	@KVBindingRoute("form/fileBrowser/init")
	suspend fun fileBrowserInit(): FileBrowserInit

	@KVBindingRoute("form/fileBrowser/folder")
	suspend fun fileBrowserFolder(path: String): FileBrowserFolder

	@KVBindingRoute("form/fileBrowser/file")
	suspend fun fileBrowserFile(path: String): FileBrowserFile

	@KVBindingRoute("form/globPicker/count")
	suspend fun globPickerCount(path: String, recursive: Boolean = false): GlobCount

	@KVBindingRoute("form/globPicker/list")
	suspend fun globPickerList(path: String, recursive: Boolean = false, limit: Int = 2000): GlobFileList

	@KVBindingRoute("form/moviePattern/preview")
	suspend fun previewMoviePattern(paths: List<MoviePreviewPath>, pattern: String): MoviePatternPreview

	@KVBindingRoute("form/moviePattern/suggest")
	suspend fun suggestMoviePatterns(paths: List<MoviePreviewPath>): List<MoviePatternSuggestion>

	@KVBindingRoute("form/mdoc/preview")
	suspend fun previewMdoc(
		moviePaths: List<MoviePreviewPath>,
		mdocPaths: List<String>,
		scopeTiltAxis: Double? = null,
		prefixWithMdoc: Boolean = false,
		prefixSeparator: String = "_"
	): MdocPreview

	/** Header-only microscope fields from mdocs (no movie listing / tilt parsing). */
	@KVBindingRoute("form/mdoc/scope")
	suspend fun previewMdocScope(
		moviePaths: List<MoviePreviewPath>,
		mdocPaths: List<String>,
		scopeTiltAxis: Double? = null
	): MdocPreview

	/**
	 * Microscope fields plus tilts per series, for pre-filling session settings.
	 * Fully parses a sample of mdoc files (no movie cross-check).
	 * When [mdocPaths] is empty, looks for *.mdoc next to [moviePaths].
	 */
	@KVBindingRoute("form/mdoc/session")
	suspend fun previewMdocSession(
		moviePaths: List<MoviePreviewPath>,
		mdocPaths: List<String>,
		scopeTiltAxis: Double? = null
	): MdocPreview

	@KVBindingRoute("form/clusterTemplates")
	suspend fun clusterTemplates(): List<TemplateData>

	@KVBindingRoute("form/users")
	suspend fun users(search: String?, initial: String?, state: String?): List<RemoteOption>

	@KVBindingRoute("form/emdb/lookup")
	suspend fun lookupEmdb(code: String): EmdbLookup

	@KVBindingRoute("form/emdb/search")
	suspend fun searchEmdb(author: String, description: String): List<EmdbSearchHit>

	@KVBindingRoute("form/emdb/download")
	suspend fun downloadEmdbMap(code: String, folder: String, filename: String, replace: Boolean): MapFileWrite

	/** Whether a map upload would overwrite a file already in [folder]. */
	@KVBindingRoute("form/map/destination")
	suspend fun mapDestination(folder: String, filename: String): MapDestination
}


@Serializable
data class FileBrowserInit(
	val dataDirs: FileBrowserEntries,
	val userDir: String,
	val osUserDir: String?
	// TODO: links to other users' shared files?
) {

	fun homeDir(): String =
		osUserDir ?: userDir

	fun projectsDir(): String =
		homeDir() / "projects"
}

@Serializable
data class FileBrowserFolder(
	val entries: FileBrowserEntries
)

@Serializable
data class FileBrowserFile(
	val type: FileBrowserType,
	val linkTarget: FileBrowserFile? = null,
	val size: Long? = null
)

/**
 * Image previews of files picked in the file browser.
 */
object FilePreview {

	/** The MRC-format extensions, then the other formats a preview can be made from. */
	val extensions = setOf("mrc", "mrcs", "map", "ccp4", "rec", "ali", "dm4", "tif", "tiff", "eer")

	/** The response header that carries a [FilePreviewInfo] as JSON alongside the image. */
	const val INFO_HEADER = "X-File-Preview"

	fun supports(filename: String): Boolean =
		filename.substringAfterLast('.', "").lowercase() in extensions
}

/**
 * What a file preview shows: the file's dimensions, and which part of it the image is.
 */
@Serializable
data class FilePreviewInfo(
	val format: String,
	val nx: Int,
	val ny: Int,
	val nz: Int = 1,
	/** "single" image, the middle "slice" of a volume, or the "average" of a movie's frames */
	val mode: String = MODE_SINGLE,
	/** the zero-based slice shown, for a slice */
	val section: Int? = null,
	/** the axis the slice is taken across: "x", "y", or "z" (or absent) for an ordinary XY slice */
	val axis: String? = null,
	/** how many frames were averaged, for an average */
	val frames: Int? = null,
	/** the zero-based first frame averaged: averages are of frames from the middle of the movie */
	val firstFrame: Int? = null,
	/** true when the average stopped early, before reading every frame it meant to */
	val partial: Boolean = false,
	val pixelA: Double? = null
) {

	companion object {
		const val MODE_SINGLE = "single"
		const val MODE_SLICE = "slice"
		const val MODE_AVERAGE = "average"
	}

	/** One line describing the image, eg "4096 × 4096 × 40 · average of 40 frames" */
	fun caption(): String {
		val parts = ArrayList<String>()
		parts.add(if (nz > 1) "$nx × $ny × $nz" else "$nx × $ny")
		when (mode) {
			MODE_SLICE -> section?.let {
				val plane = when (axis) {
					"x" -> "YZ slice"
					"y" -> "XZ slice"
					else -> "slice"
				}
				parts.add("$plane ${it + 1}")
			}
			MODE_AVERAGE -> frames?.let { count ->
				val first = firstFrame
				parts.add(when {
					// from a preview tool that averaged from the start
					first == null -> if (partial) "average of the first $count frames" else "average of $count frames"
					count == 1 -> "frame ${first + 1}"
					else -> "average of frames ${first + 1}–${first + count}"
				} + if (partial && first != null) ", stopped early" else "")
			}
		}
		pixelA?.takeIf { it > 0 }?.let {
			// two decimals, without String.format, which Kotlin/JS lacks
			val hundredths = kotlin.math.round(it * 100).toLong()
			parts.add("${hundredths / 100}.${(hundredths % 100).toString().padStart(2, '0')} Å/px")
		}
		return parts.joinToString(" · ")
	}
}

@Serializable
data class GlobCount(
	val matched: Int,
	val total: Int
)

@Serializable
data class GlobFileList(
	val names: List<String>,
	val paths: List<String>,
	val matched: Int,
	val truncated: Boolean
)

@Serializable
data class MoviePreviewPath(
	val path: String,
	val recursive: Boolean = false
)


/**
 * Performance here is actually important, so prefer struct-of-arrays
 * over array-of-structs, to speed up json serialization/deserialization
 */
@Serializable
data class FileBrowserEntries(
	val names: List<String>,
	val typeIds: List<Int>
) {
	init {
		if (names.size != typeIds.size) {
			throw IllegalArgumentException("wrong sizes")
		}
	}

	val size: Int get() = names.size

	fun type(i: Int): FileBrowserType =
		FileBrowserType.values()[typeIds[i]]
}

enum class FileBrowserType {
	Folder,
	File,
	Symlink,
	BrokenSymlink,
	Other
}


@Serializable
data class TemplateData(
	val path: String,
	val title: String,
	val description: String?
)

@Serializable
data class EmdbMapInfo(
	val file: String,
	/** `256 × 256 × 256` when the entry deposited all three axis sizes. */
	val dimensions: String? = null,
	/** Pixel spacing, for example `1.05 Å`. */
	val pixelSize: String? = null,
	/** Author-reported resolution, for example `1.22 Å`. */
	val resolution: String? = null,
	/** Applied point group or helical symmetry. */
	val symmetry: String? = null,
	/** Deposited minimum and maximum density, when both or either is present. */
	val intensity: String? = null
)

@Serializable
data class EmdbLookup(
	val id: String,
	val title: String,
	/** Remote primary-map filename, for example `emd_12345.map.gz`. */
	val primaryMap: String,
	/** Remote mask filenames deposited with the entry. */
	val masks: List<String>,
	/** Primary map, then each deposited mask, in that order. */
	val maps: List<EmdbMapInfo> = emptyList(),
	/** Entry image, when EMDB published one. */
	val thumbnail: String? = null
)

@Serializable
data class EmdbSearchHit(
	val id: String,
	val title: String,
	val description: String,
	val authors: String
)

@Serializable
data class MapFileWrite(
	val path: String,
	/** False when the destination already existed and replace was not requested. */
	val written: Boolean
)

@Serializable
data class MapDestination(
	val path: String,
	val exists: Boolean
)

@Serializable
data class EmdbDownloadStart(
	val id: String
)

@Serializable
data class EmdbDownloadRequest(
	val code: String,
	val folder: String,
	val filename: String,
	val replace: Boolean
)

/** One line of an EMDB download. [done] is the final line. Sizes are doubles so the browser can read them. */
@Serializable
data class MapTransferEvent(
	val loaded: Double = 0.0,
	val total: Double? = null,
	val done: Boolean = false,
	val path: String? = null,
	val written: Boolean? = null,
	val error: String? = null,
	val cancelled: Boolean = false
)
