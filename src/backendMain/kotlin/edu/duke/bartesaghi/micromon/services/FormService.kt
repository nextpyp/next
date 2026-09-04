package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.allowedPathOrThrow
import edu.duke.bartesaghi.micromon.auth.allowedRoots
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.auth.dir
import edu.duke.bartesaghi.micromon.cluster.slurm.TemplateEngine
import edu.duke.bartesaghi.micromon.linux.Filesystem
import edu.duke.bartesaghi.micromon.linux.userprocessor.Response.Stat
import edu.duke.bartesaghi.micromon.linux.userprocessor.globCountAsOrNull
import edu.duke.bartesaghi.micromon.linux.userprocessor.globListAsOrNull
import edu.duke.bartesaghi.micromon.linux.userprocessor.listFolderFastAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.readStringAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.readStringHeadAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.statAs
import edu.duke.bartesaghi.micromon.pyp.MdocPreview
import edu.duke.bartesaghi.micromon.pyp.MoviePatternPreview
import edu.duke.bartesaghi.micromon.pyp.MoviePatternSuggestion
import edu.duke.bartesaghi.micromon.pyp.buildMdocPreview
import edu.duke.bartesaghi.micromon.pyp.buildMdocScopePreview
import edu.duke.bartesaghi.micromon.pyp.markMdocMoviesFound
import edu.duke.bartesaghi.micromon.pyp.parseMdocScopeHeader
import edu.duke.bartesaghi.micromon.pyp.parseMdocText
import edu.duke.bartesaghi.micromon.pyp.previewMoviePattern as previewMoviePatternFiles
import edu.duke.bartesaghi.micromon.pyp.suggestMoviePatterns as suggestMoviePatternFiles
import edu.duke.bartesaghi.micromon.mongo.Database
import io.ktor.application.*
import io.ktor.http.*
import io.ktor.request.*
import io.ktor.response.*
import io.ktor.routing.*
import io.ktor.util.pipeline.*
import io.kvision.remote.RemoteOption
import io.kvision.remote.ServiceException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.FileSystems
import java.nio.file.Path
import java.nio.file.Paths


/** How many mdocs to fully parse for Grouping Preview tabs. */
private const val MDOC_PREVIEW_PARSE_LIMIT = 24
/** Max mdoc paths collected from directory listing. */
private const val MDOC_PREVIEW_LIST_LIMIT = 2000
/** Sample size for header-only microscope-parameter reads. */
private const val MDOC_SCOPE_SAMPLE_LIMIT = 32
/** Bytes to read from each mdoc for scope headers. */
private const val MDOC_SCOPE_HEAD_BYTES = 16 * 1024
/** Movie basenames for mdoc↔movie cross-check (same-dir listing preferred). */
private const val MDOC_PREVIEW_MOVIE_LIMIT = 20000


actual class FormService : IFormService, Service {

	companion object {

		fun init(routing: Routing) {

			routing.route("kv/form") {

				post("fileBrowserFolderFast") {
					call.respondExceptions {

						val path = call.receiveText()

						// NOTE: this needs to handle 100s of thousands of directories efficiently
						// this needs to stay simple and optimized!!
						val json: String = service.fileBrowserFolder(path)
							.let { Json.encodeToString(it) }

						call.respondText(json, ContentType.Application.Json)
					}
				}
			}
		}

		private val PipelineContext<Unit,ApplicationCall>.service get() =
			getService<FormService>()
	}


	@Inject
	override lateinit var call: ApplicationCall


	override suspend fun fileBrowserInit(): FileBrowserInit = sanitizeExceptions {

		val user = call.authOrThrow()

		val paths = user.allowedRoots()

		return FileBrowserInit(
			dataDirs = FileBrowserEntries(
				names = paths.map { it.toString() },
				typeIds = paths.map { FileBrowserType.Folder.ordinal }
			),
			userDir = User.dir(user.id, null).toString(),
			osUserDir = user.osUsername?.let { User.dir(user.id, it).toString() }
		)
	}

	override suspend fun fileBrowserFolder(path: String): FileBrowserFolder = sanitizeExceptions {

		val user = call.authOrThrow()
		path.allowedPathOrThrow(user)

		// query the filesystem for one folder
		// NOTE: NFS filesystems can very VEEEERY slow!
		// so use an optimized folder listing function rather than the standard Java one
		var files = Paths.get(path).listFolderFastAs(user.osUsername)
			?: throw ServiceException("File can't be opened as a folder")

		// post-process the files
		files = files
			.filter { it.name != "." && it.name != ".." }
			.sortedBy { it.name }

		// package the response to the client
		return FileBrowserFolder(
			entries = FileBrowserEntries(
				names = files.map { it.name },
				typeIds = files.map {
					when (it.type) {
						Filesystem.File.Type.Dir -> FileBrowserType.Folder
						Filesystem.File.Type.Reg -> FileBrowserType.File
						Filesystem.File.Type.Lnk -> FileBrowserType.Symlink
						else -> FileBrowserType.Other
					}.ordinal
				}
			)
		)
	}

	override suspend fun fileBrowserFile(path: String): FileBrowserFile = sanitizeExceptions {

		val user = call.authOrThrow()
		val p = path.allowedPathOrThrow(user)

		return when (val stat = p.statAs(user.osUsername)) {
			Stat.NotFound -> throw ServiceException("file not found")
			is Stat.File -> FileBrowserFile(
				type = FileBrowserType.File,
				size = stat.size.toLong()
			)
			Stat.Dir -> FileBrowserFile(FileBrowserType.Folder)
			is Stat.Symlink -> FileBrowserFile(
				type = FileBrowserType.Symlink,
				linkTarget = when (val t = stat.response) {
					Stat.Symlink.NotFound -> FileBrowserFile(FileBrowserType.BrokenSymlink)
					is Stat.Symlink.File -> FileBrowserFile(
						type = FileBrowserType.File,
						size = t.size.toLong()
					)
					Stat.Symlink.Dir -> FileBrowserFile(FileBrowserType.Folder)
					Stat.Symlink.Other -> FileBrowserFile(FileBrowserType.Other)
				}
			)
			Stat.Other -> FileBrowserFile(FileBrowserType.Other)
		}
	}

	override suspend fun globPickerCount(path: String, recursive: Boolean): GlobCount = sanitizeExceptions {

		val user = call.authOrThrow()
		val p = path.allowedPathOrThrow(user)

		return p.globCountAsOrNull(user.osUsername, recursive)
			?: GlobCount(0, 0)
	}

	override suspend fun globPickerList(path: String, recursive: Boolean, limit: Int): GlobFileList = sanitizeExceptions {
		val user = call.authOrThrow()
		val p = path.allowedPathOrThrow(user)
		return p.globListAsOrNull(user.osUsername, recursive, limit)
			?: GlobFileList(emptyList(), emptyList(), 0, false)
	}

	override suspend fun previewMoviePattern(paths: List<MoviePreviewPath>, pattern: String): MoviePatternPreview = sanitizeExceptions {
		val user = call.authOrThrow()
		val listed = listPreviewFiles(user, paths)
		return previewMoviePatternFiles(listed.names, pattern, listed.truncated)
	}

	override suspend fun suggestMoviePatterns(paths: List<MoviePreviewPath>): List<MoviePatternSuggestion> = sanitizeExceptions {
		val user = call.authOrThrow()
		val listed = listPreviewFiles(user, paths)
		return suggestMoviePatternFiles(listed.names)
	}

	override suspend fun previewMdoc(
		moviePaths: List<MoviePreviewPath>,
		mdocPaths: List<String>,
		scopeTiltAxis: Double?,
		prefixWithMdoc: Boolean,
		prefixSeparator: String
	): MdocPreview = sanitizeExceptions {
		val user = call.authOrThrow()
		val dirCache = FolderListCache(user)
		val mdocFiles = listMdocFilesCached(user, mdocPaths, moviePaths, dirCache)
		val listedMdocCount = mdocFiles.size
		val mdocFilesToRead = mdocFiles.take(MDOC_PREVIEW_PARSE_LIMIT)
		val multipleMdocs = listedMdocCount != 1
		val movies = listPreviewFilesCached(user, moviePaths, limit = MDOC_PREVIEW_MOVIE_LIMIT, dirCache)
		val movieNames = movies.names.toSet()
		val crossCheckMovies = movieNames.isNotEmpty() && !movies.truncated
		val parsed = coroutineScope {
			mdocFilesToRead.map { path ->
				async {
					val text = try {
						Paths.get(path).readStringAs(user.osUsername)
					} catch (t: Throwable) {
						return@async parseMdocText(path, "", multipleMdocs = multipleMdocs).copy(
							errors = listOf("Could not read $path")
						)
					}
					val parsedDoc = parseMdocText(path, text, multipleMdocs = multipleMdocs)
					if (crossCheckMovies) {
						markMdocMoviesFound(
							parsedDoc,
							movieNames,
							prefixWithMdoc = prefixWithMdoc,
							separator = prefixSeparator.ifBlank { "_" }
						)
					} else {
						parsedDoc
					}
				}
			}.awaitAll()
		}
		val preview = buildMdocPreview(parsed, scopeTiltAxis, listedMdocCount = listedMdocCount)
		val extraWarnings = ArrayList<String>()
		if (movies.truncated) {
			extraWarnings.add(
				"Movie list for cross-checking was truncated (${movies.matched}+ files); skipped missing-movie checks."
			)
		} else if (movieNames.isEmpty() && moviePaths.any { it.path.isNotBlank() }) {
			extraWarnings.add("No movie files found to cross-check SubFramePath names.")
		}
		if (extraWarnings.isEmpty()) {
			preview
		} else {
			preview.copy(warnings = (extraWarnings + preview.warnings).distinct())
		}
	}

	override suspend fun previewMdocScope(
		moviePaths: List<MoviePreviewPath>,
		mdocPaths: List<String>,
		scopeTiltAxis: Double?
	): MdocPreview = sanitizeExceptions {
		val user = call.authOrThrow()
		val dirCache = FolderListCache(user)
		val mdocFiles = listMdocFilesCached(user, mdocPaths, moviePaths, dirCache)
		val sampled = mdocFiles.take(MDOC_SCOPE_SAMPLE_LIMIT)
		val scopes = coroutineScope {
			sampled.map { path ->
				async {
					val text = try {
						Paths.get(path).readStringHeadAs(user.osUsername, MDOC_SCOPE_HEAD_BYTES)
					} catch (t: Throwable) {
						return@async null
					}
					parseMdocScopeHeader(text)
				}
			}.awaitAll().filterNotNull()
		}
		val warnings = ArrayList<String>()
		if (mdocFiles.size > sampled.size) {
			warnings.add("Sampled ${sampled.size} of ${mdocFiles.size} mdoc files for microscope parameters.")
		}
		if (sampled.isNotEmpty() && scopes.size < sampled.size) {
			warnings.add("Could not read ${sampled.size - scopes.size} mdoc file(s).")
		}
		buildMdocScopePreview(scopes, mdocCount = mdocFiles.size, warnings = warnings, scopeTiltAxis = scopeTiltAxis)
	}

	private suspend fun listPreviewFiles(user: User, paths: List<MoviePreviewPath>, limit: Int = 2000): GlobFileList =
		listPreviewFilesCached(user, paths, limit, FolderListCache(user))

	private suspend fun listPreviewFilesCached(
		user: User,
		paths: List<MoviePreviewPath>,
		limit: Int,
		dirCache: FolderListCache,
	): GlobFileList {
		val names = ArrayList<String>()
		val fullPaths = ArrayList<String>()
		var matched = 0
		var truncated = false
		for (entry in paths) {
			if (entry.path.isBlank()) {
				continue
			}
			val p = try {
				entry.path.allowedPathOrThrow(user)
			} catch (t: Throwable) {
				continue
			}
			val listed = if (!entry.recursive) {
				dirCache.glob(p, limit - names.size)
			} else {
				p.globListAsOrNull(user.osUsername, recursive = true, limit = limit - names.size)
			} ?: continue
			matched += listed.matched
			for (i in listed.names.indices) {
				if (names.size >= limit) {
					truncated = true
					break
				}
				names.add(listed.names[i])
				fullPaths.add(listed.paths[i])
			}
			if (listed.truncated || names.size >= limit) {
				truncated = true
				break
			}
		}
		return GlobFileList(names, fullPaths, matched, truncated)
	}

	private suspend fun listMdocFilesCached(
		user: User,
		mdocPaths: List<String>,
		moviePaths: List<MoviePreviewPath>,
		dirCache: FolderListCache,
	): List<String> {
		val found = LinkedHashSet<String>()
		for (path in mdocPaths.filter { it.isNotBlank() }) {
			val p = try {
				path.allowedPathOrThrow(user)
			} catch (t: Throwable) {
				continue
			}
			val listed = dirCache.glob(p, MDOC_PREVIEW_LIST_LIMIT - found.size) ?: continue
			found.addAll(listed.paths)
			if (found.size >= MDOC_PREVIEW_LIST_LIMIT) {
				break
			}
		}
		if (found.isEmpty()) {
			for (entry in moviePaths) {
				val parent = entry.path.substringBeforeLast('/', "")
				if (parent.isBlank()) {
					continue
				}
				val fallback = try {
					"$parent/*.mdoc".allowedPathOrThrow(user)
				} catch (t: Throwable) {
					continue
				}
				val listed = dirCache.glob(fallback, MDOC_PREVIEW_LIST_LIMIT - found.size) ?: continue
				found.addAll(listed.paths)
				if (found.size >= MDOC_PREVIEW_LIST_LIMIT) {
					break
				}
			}
		}
		return found.toList()
	}

	/**
	 * Per-request cache: one listFolder per directory, then filter globs in memory.
	 * Avoids listing a 50k-file folder twice for `*.tif` and `*.mdoc`.
	 */
	private class FolderListCache(private val user: User) {
		private val listings = HashMap<String, List<Filesystem.File>>()

		suspend fun listing(dir: Path): List<Filesystem.File>? {
			val key = dir.toString()
			listings[key]?.let { return it }
			val files = try {
				dir.listFolderFastAs(user.osUsername)
					?.filter { it.name != "." && it.name != ".." }
					?.sortedBy { it.name }
			} catch (t: Throwable) {
				Backend.log.warn("Failed to list folder for mdoc preview: $dir", t.cleanupStackTrace())
				null
			}
			if (files != null) {
				listings[key] = files
			}
			return files
		}

		suspend fun glob(globPath: Path, limit: Int): GlobFileList? {
			if (limit <= 0) {
				return GlobFileList(emptyList(), emptyList(), 0, truncated = true)
			}
			val parentDir = globPath.parent ?: return null
			val pattern = globPath.fileName?.toString() ?: return null
			val files = listing(parentDir) ?: return globPath.globListAsOrNull(user.osUsername, recursive = false, limit)
			val matcher = FileSystems.getDefault().getPathMatcher("glob:$pattern")
			val names = ArrayList<String>()
			val paths = ArrayList<String>()
			var matched = 0
			for (file in files) {
				when (file.type) {
					Filesystem.File.Type.Reg,
					Filesystem.File.Type.Lnk -> {
						if (!matcher.matches(Paths.get(file.name))) {
							continue
						}
						matched += 1
						if (names.size < limit) {
							names.add(file.name)
							paths.add(parentDir.resolve(file.name).toString())
						}
					}
					else -> {}
				}
			}
			return GlobFileList(names, paths, matched, truncated = matched > names.size)
		}
	}


	override suspend fun clusterTemplates(): List<TemplateData> = sanitizeExceptions {

		call.authOrThrow()

		val config = Config.instance.slurm
			?: return emptyList()

		return TemplateEngine.findTemplates(config)
			.mapNotNull { template ->
				try {
					template.readData()
				} catch (t: Throwable) {
					Backend.log.error("Failed to read template front matter from: ${template.absPath}", t)
					null
				}
			}
	}

	override suspend fun users(search: String?, initial: String?, state: String?): List<RemoteOption> = sanitizeExceptions {

		call.authOrThrow()

		if (search == null) {
			return emptyList()
		}

		val query = search.lowercase()
		return Database.instance.users.getAllUsers()
			.filter { user -> query in user.id.lowercase() || query in user.name.lowercase() }
			.map { user -> RemoteOption(user.id, user.name) }
	}
}
