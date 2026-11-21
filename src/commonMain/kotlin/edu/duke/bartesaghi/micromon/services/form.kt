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
