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
import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.globCountAsOrNull
import edu.duke.bartesaghi.micromon.linux.userprocessor.globListAsOrNull
import edu.duke.bartesaghi.micromon.linux.userprocessor.listFolderFastAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.readStringAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.readStringHeadAs
import edu.duke.bartesaghi.micromon.emdb.CountingInputStream
import edu.duke.bartesaghi.micromon.emdb.EmdbException
import edu.duke.bartesaghi.micromon.emdb.EmdbMaps
import edu.duke.bartesaghi.micromon.linux.userprocessor.deleteAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.readerAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.statAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writerAs
import edu.duke.bartesaghi.micromon.use
import edu.duke.bartesaghi.micromon.pyp.MdocPreview
import edu.duke.bartesaghi.micromon.pyp.MoviePatternPreview
import edu.duke.bartesaghi.micromon.pyp.MoviePatternSuggestion
import edu.duke.bartesaghi.micromon.pyp.ParsedMdoc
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
import io.ktor.http.content.*
import io.ktor.request.*
import io.ktor.response.*
import io.ktor.routing.*
import io.ktor.util.pipeline.*
import io.ktor.utils.io.*
import io.ktor.utils.io.core.*
import io.kvision.remote.RemoteOption
import io.kvision.remote.ServiceException
import io.ktor.features.BadRequestException
import io.ktor.features.NotFoundException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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

/** Max mdoc files read for session pre-fill when there is one mdoc per tilt (small files). */
private const val MDOC_SESSION_ONE_PER_TILT_LIMIT = 500
/** Bytes to read from each mdoc for scope headers. */
private const val MDOC_SCOPE_HEAD_BYTES = 16 * 1024
/** Movie basenames for mdoc↔movie cross-check (same-dir listing preferred). */
private const val MDOC_PREVIEW_MOVIE_LIMIT = 20000


actual class FormService : IFormService, Service {

	companion object {

		fun init(routing: Routing) {

			routing.route("kv/form") {

				get("mapFile") {
					call.respondExceptions {
						service.respondMapFile()
					}
				}

				get("filePreview") {
					call.respondExceptions {
						service.respondFilePreview()
					}
				}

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

				post("mapUpload") {
					call.respondExceptions {
						val json = Json.encodeToString(service.receiveMapUpload())
						call.respondText(json, ContentType.Application.Json)
					}
				}

				post("emdbDownload") {
					call.respondExceptions {
						val svc = service
						val user = svc.call.authOrThrow()
						val request = Json.decodeFromString(EmdbDownloadRequest.serializer(), call.receiveText())
						val job = EmdbDownloadJobs.create(user.id)
						Backend.instance.scope.launch(Dispatchers.IO) {
							try {
								val result = svc.writeEmdbMap(
									user,
									request.code,
									request.folder,
									request.filename,
									request.replace,
									onProgress = { bytes, size ->
										job.loaded = bytes.toDouble()
										job.total = size?.toDouble()
									},
									isCancelled = { job.cancelRequested }
								)
								job.path = result.path
								job.written = result.written
							} catch (ex: DownloadCancelled) {
								job.cancelled = true
							} catch (ex: Throwable) {
								job.error = when (ex) {
									is ServiceException -> ex.message
									is EmdbException -> ex.message
									else -> ex.message?.takeIf { it.isNotBlank() } ?: ex.javaClass.simpleName
								} ?: "Download failed"
							} finally {
								job.done = true
							}
						}
						call.respondText(Json.encodeToString(EmdbDownloadStart(job.id)), ContentType.Application.Json)
					}
				}

				get("emdbDownload/{id}") {
					call.respondExceptions {
						val user = service.call.authOrThrow()
						val id = call.parameters["id"] ?: throw NotFoundException()
						val event = EmdbDownloadJobs.status(user.id, id) ?: throw NotFoundException()
						call.respondText(Json.encodeToString(event), ContentType.Application.Json)
					}
				}

				post("emdbDownload/{id}/cancel") {
					call.respondExceptions {
						val user = service.call.authOrThrow()
						val id = call.parameters["id"] ?: throw NotFoundException()
						EmdbDownloadJobs.cancel(user.id, id)
						call.respondOk()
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

		// the user's folder is otherwise made only with their first project,
		// so make it here, or the home button opens a folder that doesn't exist
		user.dir().createDirsIfNeededAs(user.osUsername)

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

	/** Stream an MRC file, under any of its usual extensions, that the signed-in user is allowed to read. */
	suspend fun respondMapFile() {
		val user = call.authOrThrow()
		val raw = call.request.queryParameters["path"]?.trim().orEmpty()
		if (raw.isEmpty()) throw BadRequestException("missing path")
		val path = raw.allowedPathOrThrow(user)
		val ext = path.fileName?.toString()?.substringAfterLast('.', "")?.lowercase() ?: ""
		if (ext !in setOf("mrc", "map", "rec", "ccp4")) {
			throw BadRequestException("Choose an MRC, MAP, REC, or CCP4 file")
		}
		val size = when (val stat = path.statAs(user.osUsername)) {
			is Stat.File -> stat.size.toLong()
			is Stat.Symlink -> when (val target = stat.response) {
				is Stat.Symlink.File -> target.size.toLong()
				else -> throw NotFoundException()
			}
			else -> throw NotFoundException()
		}
		call.response.header("MRC-FILE-SIZE", size.toString())
		call.disableDefaultCompression()
		path.readerAs(user.osUsername).use { reader ->
			call.respondBytesWriter(contentType = ContentType.Application.OctetStream) {
				while (true) {
					val chunk = reader.read() ?: break
					writeFully(chunk, 0, chunk.size)
				}
			}
		}
	}

	/**
	 * Respond with a small image of an MRC, DM4, TIFF or EER file the signed-in user is allowed to read.
	 * The image is made as the user's own account, so the file's permissions still apply.
	 */
	suspend fun respondFilePreview() {
		val user = call.authOrThrow()
		val raw = call.request.queryParameters["path"]?.trim().orEmpty()
		if (raw.isEmpty()) throw BadRequestException("missing path")
		val path = raw.allowedPathOrThrow(user)
		if (!FilePreview.supports(path.fileName?.toString() ?: "")) {
			throw BadRequestException("Previews are not available for this type of file")
		}
		val size = when (val stat = path.statAs(user.osUsername)) {
			is Stat.File -> stat.size.toLong()
			is Stat.Symlink -> when (val target = stat.response) {
				is Stat.Symlink.File -> target.size.toLong()
				else -> throw NotFoundException()
			}
			else -> throw NotFoundException()
		}
		when (val outcome = FilePreviews.get(user, path, size)) {
			is FilePreviews.Outcome.Ok -> {
				val preview = outcome.preview
				call.response.header(FilePreview.INFO_HEADER, preview.infoJson)
				call.disableDefaultCompression()
				call.respondCacheControlled(preview.etag) {
					call.respondBytes(preview.image, ContentType.Image.WebP)
				}
			}
			// the reason is the response: the browser shows it in place of the image
			is FilePreviews.Outcome.Unavailable ->
				call.respondText(outcome.reason, ContentType.Text.Plain, HttpStatusCode.UnprocessableEntity)
			FilePreviews.Outcome.Superseded ->
				call.respondText("", ContentType.Text.Plain, HttpStatusCode.Conflict)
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

	override suspend fun previewMdocSession(
		moviePaths: List<MoviePreviewPath>,
		mdocPaths: List<String>,
		scopeTiltAxis: Double?
	): MdocPreview = sanitizeExceptions {
		val user = call.authOrThrow()
		val dirCache = FolderListCache(user)
		val mdocFiles = listMdocFilesCached(user, mdocPaths, moviePaths, dirCache)
		val multipleMdocs = mdocFiles.size != 1

		suspend fun parse(paths: List<String>): List<ParsedMdoc> = coroutineScope {
			paths.map { path ->
				async {
					try {
						parseMdocText(path, Paths.get(path).readStringAs(user.osUsername), multipleMdocs = multipleMdocs)
					} catch (t: Throwable) {
						null
					}
				}
			}.awaitAll().filterNotNull()
		}

		// A sample of one-mdoc-per-series files is enough for consistent fields and tilt counts.
		// With one mdoc per tilt, every file of a series is needed to count its tilts, so read more.
		var read = mdocFiles.take(MDOC_PREVIEW_PARSE_LIMIT)
		var parsed = parse(read)
		val onePerTilt = parsed.size > 1 && parsed.count { it.tilts.size <= 1 } >= parsed.size / 2
		if (onePerTilt && mdocFiles.size > read.size) {
			val more = mdocFiles.subList(read.size, minOf(mdocFiles.size, MDOC_SESSION_ONE_PER_TILT_LIMIT))
			parsed = parsed + parse(more)
			read = read + more
		}

		val warnings = ArrayList<String>()
		if (read.size < mdocFiles.size) {
			warnings.add("Read ${read.size} of ${mdocFiles.size} mdoc files.")
		}
		if (parsed.size < read.size) {
			warnings.add("Could not read ${read.size - parsed.size} mdoc file(s).")
		}
		val preview = buildMdocPreview(parsed, scopeTiltAxis, listedMdocCount = mdocFiles.size)
		// The per-series parse errors are for the Grouping tab; keep only general warnings here.
		val seriesErrors = preview.series.flatMap { it.errors }.toSet()
		preview.copy(
			series = emptyList(),
			warnings = (warnings + preview.warnings.filter { it !in seriesErrors }).distinct()
		)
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

	override suspend fun lookupEmdb(code: String): EmdbLookup = sanitizeExceptions {
		call.authOrThrow()
		val entry = try {
			EmdbMaps.lookup(code)
		} catch (ex: EmdbException) {
			throw ServiceException(ex.message ?: "EMDB request failed")
		}
		return EmdbLookup(
			id = entry.id.emdb,
			title = entry.title,
			primaryMap = entry.primaryMap,
			masks = entry.masks,
			maps = entry.maps.map {
				EmdbMapInfo(it.file, it.dimensions, it.pixelSize, it.resolution, it.symmetry, it.intensity)
			},
			thumbnail = entry.thumbnail
		)
	}

	override suspend fun searchEmdb(author: String, description: String): List<EmdbSearchHit> = sanitizeExceptions {
		call.authOrThrow()
		val hits = try {
			EmdbMaps.search(author, description)
		} catch (ex: EmdbException) {
			throw ServiceException(ex.message ?: "EMDB search failed")
		}
		return hits.map {
			EmdbSearchHit(it.id, it.title, it.description, it.authors)
		}
	}

	override suspend fun downloadEmdbMap(code: String, folder: String, filename: String, replace: Boolean): MapFileWrite = sanitizeExceptions {
		writeEmdbMap(call.authOrThrow(), code, folder, filename, replace, onProgress = null)
	}

	override suspend fun mapDestination(folder: String, filename: String): MapDestination = sanitizeExceptions {
		val user = call.authOrThrow()
		val name = try {
			EmdbMaps.sanitizeUploadName(filename)
		} catch (ex: EmdbException) {
			throw ServiceException(ex.message ?: "Choose a .mrc or .map file")
		}
		val folderPath = requireFolder(folder, user)
		val dest = folderPath.resolve(name)
		dest.toString().allowedPathOrThrow(user)
		MapDestination(dest.toString(), exists = fileBlocksWrite(dest, user))
	}

	suspend fun writeEmdbMap(
		user: User,
		code: String,
		folder: String,
		filename: String,
		replace: Boolean,
		onProgress: (suspend (loaded: Long, total: Long?) -> Unit)?,
		isCancelled: () -> Boolean = { false }
	): MapFileWrite {
		val folderPath = requireFolder(folder, user)
		val entry = try {
			EmdbMaps.lookup(code)
		} catch (ex: EmdbException) {
			throw ServiceException(ex.message ?: "EMDB request failed")
		}
		val relative = try {
			EmdbMaps.relativePath(entry, filename)
		} catch (ex: EmdbException) {
			throw ServiceException(ex.message ?: "EMDB request failed")
		}
		val localName = try {
			EmdbMaps.localMrcName(entry.id, filename)
		} catch (ex: EmdbException) {
			throw ServiceException(ex.message ?: "EMDB request failed")
		}
		val dest = folderPath.resolve(localName)
		dest.toString().allowedPathOrThrow(user)
		if (fileBlocksWrite(dest, user)) {
			if (!replace) {
				return MapFileWrite(dest.toString(), written = false)
			}
			dest.deleteAs(user.osUsername)
		}
		val remote = try {
			EmdbMaps.openDownload(entry, filename)
		} catch (ex: EmdbException) {
			throw ServiceException(ex.message ?: "EMDB request failed")
		}
		val raw = remote.body
		check(relative.isNotBlank())
		val counted = CountingInputStream(raw)
		var finished = false
		try {
			val decoded = try {
				EmdbMaps.openDecoded(counted)
			} catch (ex: EmdbException) {
				throw ServiceException(ex.message ?: "EMDB file is not a map")
			}
			try {
				dest.writerAs(user.osUsername).use { writer ->
					val buf = ByteArray(32 * 1024)
					var reported = 0L
					onProgress?.invoke(0, remote.size)
					while (true) {
						if (isCancelled()) {
							throw DownloadCancelled()
						}
						val n = decoded.read(buf)
						if (n < 0) {
							break
						}
						if (n == 0) {
							continue
						}
						writer.write(if (n == buf.size) buf else buf.copyOf(n))
						val loaded = counted.readBytes
						if (onProgress != null && loaded - reported >= 64 * 1024) {
							reported = loaded
							onProgress(loaded, remote.size)
						}
					}
				}
			} finally {
				decoded.close()
			}
			onProgress?.invoke(counted.readBytes, remote.size)
			finished = true
		} finally {
			raw.close()
			if (!finished) {
				try {
					dest.deleteAs(user.osUsername)
				} catch (t: Throwable) {
					// The failed download should not hide the original error.
				}
			}
		}
		return MapFileWrite(dest.toString(), written = true)
	}

	private class DownloadCancelled : RuntimeException()

	suspend fun receiveMapUpload(): MapFileWrite {
		val user = call.authOrThrow()
		val multipart = call.receiveMultipart()
		var folder: String? = null
		var replace = false
		var expectedBytes: Long? = null
		var filePart: PartData.FileItem? = null
		while (true) {
			val part = multipart.readPart() ?: break
			when (part) {
				is PartData.FormItem -> {
					when (part.name) {
						"folder" -> folder = part.value
						"replace" -> replace = part.value.equals("true", ignoreCase = true)
						"size" -> expectedBytes = part.value.toLongOrNull()?.takeIf { it >= 0 }
					}
					part.dispose()
				}
				is PartData.FileItem -> {
					filePart = part
					break
				}
				else -> part.dispose()
			}
		}
		val upload = filePart ?: throw ServiceException("Choose a .mrc or .map file")
		try {
			val name = try {
				EmdbMaps.sanitizeUploadName(upload.originalFileName ?: "")
			} catch (ex: EmdbException) {
				throw ServiceException(ex.message ?: "Choose a .mrc or .map file")
			}
			val folderPath = requireFolder(folder ?: throw ServiceException("Choose a destination folder"), user)
			val dest = folderPath.resolve(name)
			dest.toString().allowedPathOrThrow(user)
			val input = upload.provider()
			if (fileBlocksWrite(dest, user)) {
				if (!replace) {
					input.discard(Long.MAX_VALUE)
					input.close()
					return MapFileWrite(dest.toString(), written = false)
				}
				dest.deleteAs(user.osUsername)
			}
			var finished = false
			try {
				dest.writerAs(user.osUsername).use { writer ->
					var received = 0L
					while (true) {
						var buf = ByteArray(32 * 1024)
						val n = input.readAvailable(buf)
						if (n <= 0) {
							break
						} else if (n < buf.size) {
							buf = buf.copyOf(n)
						}
						writer.write(buf)
						received += buf.size
					}
					val expected = expectedBytes
					finished = expected == null || received == expected
				}
			} finally {
				input.close()
				if (!finished) {
					try {
						dest.deleteAs(user.osUsername)
					} catch (t: Throwable) {
						// Keep the upload error.
					}
				}
			}
			return MapFileWrite(dest.toString(), written = true)
		} finally {
			upload.dispose()
		}
	}

	private suspend fun requireFolder(folder: String, user: User): Path {
		val path = folder.allowedPathOrThrow(user)
		when (val stat = path.statAs(user.osUsername)) {
			Stat.Dir -> Unit
			is Stat.Symlink -> if (stat.response != Stat.Symlink.Dir) {
				throw ServiceException("Choose a folder")
			}
			else -> throw ServiceException("Choose a folder that exists")
		}
		return path
	}

	private suspend fun fileBlocksWrite(path: Path, user: User): Boolean =
		when (val stat = path.statAs(user.osUsername)) {
			Stat.NotFound -> false
			Stat.Dir -> throw ServiceException("A folder already exists at ${path.fileName}")
			is Stat.Symlink -> when (stat.response) {
				Stat.Symlink.Dir -> throw ServiceException("A folder already exists at ${path.fileName}")
				Stat.Symlink.NotFound -> false
				else -> true
			}
			else -> true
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
