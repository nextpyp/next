package edu.duke.bartesaghi.micromon.emdb

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.io.SequenceInputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException


class EmdbException(message: String) : RuntimeException(message)


data class EmdbId(
	val emdb: String,
	val digits: String
) {
	val primaryLocalName: String get() = "emd_$digits.mrc"
}


data class EmdbMapMeta(
	val file: String,
	val dimensions: String?,
	val pixelSize: String?,
	val resolution: String?,
	val symmetry: String?,
	val intensity: String?
)

data class EmdbEntryFiles(
	val id: EmdbId,
	val title: String,
	val primaryMap: String,
	val masks: List<String>,
	val maps: List<EmdbMapMeta>,
	/** Published entry image, when a lookup confirmed it exists. */
	val thumbnail: String? = null
)

data class EmdbSearchResult(
	val id: String,
	val title: String,
	val description: String,
	val authors: String
)

data class RemoteMap(
	val body: InputStream,
	/** Compressed size from Content-Length, when the server sent one. */
	val size: Long?
)


object EmdbMaps {

	private val codePattern = Regex("""^(?:EMD-)?(\d{1,7})$""", RegexOption.IGNORE_CASE)
	private const val apiRoot = "https://www.ebi.ac.uk/emdb/api/entry"

	/** Same archive layout. wwPDB answers when ftp.ebi.ac.uk does not accept a connection. */
	private val archiveRoots = listOf(
		"https://files.wwpdb.org/pub/emdb/structures",
		"https://ftp.ebi.ac.uk/pub/databases/emdb/structures"
	)

	private val http: HttpClient by lazy {
		HttpClient.newBuilder()
			// EBI closes the HTTP/2 handshake (EOF). HTTP/1.1 matches what curl uses.
			.version(HttpClient.Version.HTTP_1_1)
			.followRedirects(HttpClient.Redirect.NORMAL)
			.connectTimeout(Duration.ofSeconds(15))
			.build()
	}

	fun parseCode(raw: String): EmdbId? {
		val digits = codePattern.matchEntire(raw.trim())?.groupValues?.get(1) ?: return null
		return EmdbId("EMD-$digits", digits)
	}

	fun requireCode(raw: String): EmdbId =
		parseCode(raw) ?: throw EmdbException("Enter an EMDB code such as EMD-12345")

	/** `12345` becomes `emd_12345.mrc`. Mask names keep their stem, with an `.mrc` suffix. */
	fun localMrcName(id: EmdbId, remoteFile: String): String {
		val base = remoteFile.substringAfterLast('/').substringAfterLast('\\')
		val stem = base
			.removeSuffix(".gz")
			.removeSuffix(".map")
			.removeSuffix(".mrc")
		if (stem.isBlank() || !stem.startsWith("emd_${id.digits}")) {
			throw EmdbException("Unexpected EMDB filename")
		}
		return "$stem.mrc"
	}

	fun sanitizeUploadName(raw: String): String {
		val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
		if (base.isEmpty()) {
			throw EmdbException("Choose a .mrc or .map file")
		}
		val cleaned = buildString {
			for (ch in base) {
				if (ch.isLetterOrDigit() || ch == '.' || ch == '_' || ch == '-' || ch == '+') {
					append(ch)
				} else {
					append('_')
				}
			}
		}.trim(' ', '.', '_')
		val lower = cleaned.lowercase()
		if (!lower.endsWith(".mrc") && !lower.endsWith(".map")) {
			throw EmdbException("Upload a .mrc or .map file")
		}
		if (cleaned.length > 180 || cleaned.contains("..")) {
			throw EmdbException("File name is not allowed")
		}
		return cleaned
	}

	fun parseEntry(id: EmdbId, json: String): EmdbEntryFiles {
		val root = try {
			Json.parseToJsonElement(json).jsonObject
		} catch (ex: Throwable) {
			throw EmdbException("EMDB returned an unreadable entry")
		}
		val title = root.obj("admin")?.text("title")?.takeIf { it.isNotBlank() } ?: id.emdb
		val primary = root.obj("map")?.text("file")
			?.let { basename(it) }
			?.takeIf { it == "emd_${id.digits}.map.gz" }
			?: "emd_${id.digits}.map.gz"
		val segmentations = root.obj("interpretation")
			?.obj("segmentation_list")
			?.get("segmentation")
			?.objects()
			.orEmpty()
		val masks = segmentations
			.mapNotNull { it.text("file")?.let { file -> basename(file) } }
			.filter { maskName(id).matches(it) }
			.distinct()
		val maps = ArrayList<EmdbMapMeta>()
		val resolution = formatResolution(root)
		val symmetry = formatSymmetry(root)
		maps.add(readMapMeta(primary, root.obj("map"), resolution, symmetry))
		for (name in masks) {
			val segmentation = segmentations.firstOrNull { basename(it.text("file").orEmpty()) == name }
			maps.add(readMapMeta(name, segmentation, resolution, symmetry))
		}
		return EmdbEntryFiles(id, title, primary, masks, maps)
	}

	fun readMapMeta(
		file: String,
		node: JsonObject?,
		resolution: String? = null,
		symmetry: String? = null
	): EmdbMapMeta {
		val dimensions = node?.obj("dimensions")
		val spacing = node?.obj("pixel_spacing")
		val statistics = node?.obj("statistics")
		val pixelX = spacing.axis("x")
		val pixelY = spacing.axis("y")
		val pixelZ = spacing.axis("z")
		return EmdbMapMeta(
			file = file,
			dimensions = formatDimensions(
				dimensions.scalar("col"),
				dimensions.scalar("row"),
				dimensions.scalar("sec")
			),
			pixelSize = formatPixelSize(
				pixelX.first, pixelY.first, pixelZ.first,
				pixelX.second, pixelY.second, pixelZ.second
			),
			resolution = resolution,
			symmetry = symmetry,
			intensity = formatIntensity(statistics.scalar("minimum"), statistics.scalar("maximum"))
		)
	}

	fun formatResolution(root: JsonObject): String? {
		val estimates = finalReconstructions(root).flatMap { it.resolutionNodes() }
		val chosen = estimates.firstOrNull {
			it.scalar("res_type")?.equals("BY AUTHOR", ignoreCase = true) == true
		} ?: estimates.firstOrNull()
		return formatMeasure(chosen)
	}

	fun formatSymmetry(root: JsonObject): String? {
		val applied = finalReconstructions(root).firstNotNullOfOrNull { formatAppliedSymmetry(it.obj("applied_symmetry")) }
		if (applied != null) {
			return applied
		}
		val spaceGroup = root.obj("map")?.obj("symmetry")?.scalar("space_group")
			?.takeIf { it.isNotBlank() && it != "1" }
		return spaceGroup?.let { "space group $it" }
	}

	private fun formatAppliedSymmetry(node: JsonObject?): String? {
		val pointGroup = node?.scalar("point_group")?.takeIf { it.isNotBlank() }
		if (pointGroup != null) {
			return pointGroup
		}
		val helical = node?.obj("helical_parameters") ?: return null
		val parts = ArrayList<String>()
		helical.scalar("axial_symmetry")?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
		formatMeasure(helical.obj("delta_z"))?.let { parts.add("rise $it") }
		formatMeasure(helical.obj("delta_phi"))?.let { parts.add("twist $it") }
		return parts.joinToString(", ").ifBlank { null }
	}

	private fun formatMeasure(node: JsonObject?): String? {
		val value = node?.scalar("valueOf_") ?: return null
		return when (val unit = node.scalar("units")) {
			null, "" -> value
			"deg" -> "$value°"
			else -> "$value $unit"
		}
	}

	private fun finalReconstructions(root: JsonObject): List<JsonObject> =
		root.obj("structure_determination_list")
			?.get("structure_determination")
			?.objects()
			.orEmpty()
			.flatMap { determination ->
				determination.get("image_processing")?.objects().orEmpty()
			}
			.mapNotNull { it.obj("final_reconstruction") }

	private fun JsonObject.resolutionNodes(): List<JsonObject> =
		get("resolution")?.objects().orEmpty()

	fun formatDimensions(col: String?, row: String?, sec: String?): String? {
		val counts = listOf(col, row, sec).map { countText(it) }
		if (counts.any { it == null }) {
			return null
		}
		return counts.joinToString(" × ")
	}

	fun formatPixelSize(
		x: String?,
		y: String?,
		z: String?,
		xUnit: String?,
		yUnit: String?,
		zUnit: String?
	): String? {
		val values = listOf(x, y, z).map { it?.trim()?.takeIf { text -> text.isNotEmpty() } }
		if (values.all { it == null }) {
			return null
		}
		val units = listOf(xUnit, yUnit, zUnit).map { it?.trim()?.takeIf { text -> text.isNotEmpty() } }
		val distinctUnits = units.filterNotNull().distinct()
		if (distinctUnits.size <= 1) {
			val body = if (values[0] != null && values.all { it == values[0] }) {
				values[0]
			} else {
				values.joinToString(" × ") { it ?: "—" }
			}
			return listOfNotNull(body, distinctUnits.firstOrNull()).joinToString(" ")
		}
		return values.mapIndexed { index, value ->
			listOfNotNull(value ?: "—", units[index]).joinToString(" ")
		}.joinToString(" × ")
	}

	fun formatIntensity(minimum: String?, maximum: String?): String? {
		val min = minimum?.trim()?.takeIf { it.isNotEmpty() }
		val max = maximum?.trim()?.takeIf { it.isNotEmpty() }
		return when {
			min != null && max != null -> "$min to $max"
			min != null -> min
			max != null -> max
			else -> null
		}
	}

	/** Lucene query for EBI Search. Null when both fields are blank. */
	fun searchQuery(author: String, description: String): String? {
		val authorTerm = searchTerm(author)
		val descriptionTerm = searchTerm(description)
		val authorClause = authorTerm?.let { """authors:"$it"""" }
		val descriptionClause = descriptionTerm?.let { """(name:"$it" OR description:"$it")""" }
		return listOfNotNull(authorClause, descriptionClause).joinToString(" AND ").ifBlank { null }
	}

	fun parseSearch(json: String): List<EmdbSearchResult> {
		val root = try {
			Json.parseToJsonElement(json).jsonObject
		} catch (ex: Throwable) {
			throw EmdbException("EMDB search returned an unreadable response")
		}
		val entries = root["entries"] as? JsonArray ?: return emptyList()
		return entries.mapNotNull { element ->
			val entry = element as? JsonObject ?: return@mapNotNull null
			val id = entry.text("id") ?: return@mapNotNull null
			val fields = entry.obj("fields")
			EmdbSearchResult(
				id = id,
				title = fields.first("name") ?: id,
				description = fields.first("description").orEmpty(),
				authors = fields.first("authors").orEmpty()
			)
		}
	}

	fun search(author: String, description: String): List<EmdbSearchResult> {
		val query = searchQuery(author, description)
			?: throw EmdbException("Enter an author, a description, or both")
		val url = "https://www.ebi.ac.uk/ebisearch/ws/rest/emdb?" + listOf(
			"query" to query,
			"format" to "json",
			"size" to "20",
			"fields" to "id,name,description,authors"
		).joinToString("&") { (key, value) ->
			"$key=${URLEncoder.encode(value, Charsets.UTF_8)}"
		}
		val request = HttpRequest.newBuilder(URI.create(url))
			.timeout(Duration.ofSeconds(45))
			.header("Accept", "application/json")
			.header("User-Agent", "nextpyp")
			.GET()
			.build()
		val response = try {
			http.send(request, HttpResponse.BodyHandlers.ofString())
		} catch (ex: IOException) {
			throw EmdbException("Could not reach EMDB${ex.message?.let { " ($it)" } ?: ""}")
		} catch (ex: InterruptedException) {
			Thread.currentThread().interrupt()
			throw EmdbException("EMDB search was interrupted")
		}
		return when (response.statusCode()) {
			in 200..299 -> parseSearch(response.body())
			else -> throw EmdbException("EMDB search failed (${response.statusCode()})")
		}
	}

	private fun searchTerm(raw: String): String? {
		val cleaned = raw
			.replace(Regex("""["\\]"""), " ")
			.replace(Regex("""\s+"""), " ")
			.trim()
		return cleaned.take(80).ifBlank { null }
	}

	private fun JsonObject?.first(name: String): String? =
		(this?.get(name) as? JsonArray)
			?.firstOrNull()
			?.let { (it as? JsonPrimitive)?.contentOrNull }
			?.takeIf { it.isNotBlank() }

	fun lookup(code: String): EmdbEntryFiles {
		val id = requireCode(code)
		val request = HttpRequest.newBuilder(URI.create("$apiRoot/${id.emdb}"))
			.timeout(Duration.ofSeconds(45))
			.header("Accept", "application/json")
			.header("User-Agent", "nextpyp")
			.GET()
			.build()
		val response = try {
			http.send(request, HttpResponse.BodyHandlers.ofString())
		} catch (ex: IOException) {
			throw EmdbException("Could not reach EMDB${ex.message?.let { " ($it)" } ?: ""}")
		} catch (ex: InterruptedException) {
			Thread.currentThread().interrupt()
			throw EmdbException("EMDB lookup was interrupted")
		}
		return when (response.statusCode()) {
			404 -> throw EmdbException("No EMDB entry ${id.emdb}")
			in 200..299 -> {
				val entry = parseEntry(id, response.body())
				entry.copy(thumbnail = availableThumbnail(entry.id))
			}
			else -> throw EmdbException("EMDB lookup failed (${response.statusCode()})")
		}
	}

	/**
	 * Same layout as the EMDB website: `em/12/1234/...` for four digits,
	 * and `em/11/6/11638/...` when the id is longer.
	 */
	fun thumbnailUrl(id: EmdbId): String {
		val numId = id.digits.padStart(4, '0')
		val middle = if (numId.length == 4) "" else "/${numId[2]}"
		val subpath = "${numId.substring(0, 2)}$middle/$numId"
		return "https://www.ebi.ac.uk/emdb/static/em/$subpath/images/400_$numId.gif"
	}

	private fun availableThumbnail(id: EmdbId): String? {
		val url = thumbnailUrl(id)
		val request = HttpRequest.newBuilder(URI.create(url))
			.timeout(Duration.ofSeconds(15))
			.method("HEAD", HttpRequest.BodyPublishers.noBody())
			.header("User-Agent", "nextpyp")
			.build()
		val response = try {
			http.send(request, HttpResponse.BodyHandlers.discarding())
		} catch (ex: IOException) {
			return null
		} catch (ex: InterruptedException) {
			Thread.currentThread().interrupt()
			return null
		}
		if (response.statusCode() !in 200..299) {
			return null
		}
		val type = response.headers().firstValue("content-type").orElse("")
		return if (type.isBlank() || type.startsWith("image/")) url else null
	}

	/**
	 * Relative FTP path for a filename that lookup reported.
	 * Primary maps live in `map/`; deposited masks live in `masks/`.
	 */
	fun relativePath(entry: EmdbEntryFiles, filename: String): String {
		val base = basename(filename)
		return when (base) {
			entry.primaryMap -> "map/$base"
			in entry.masks -> "masks/$base"
			else -> throw EmdbException("That file is not the primary map or a deposited mask for ${entry.id.emdb}")
		}
	}

	fun openDownload(entry: EmdbEntryFiles, filename: String): RemoteMap {
		val relative = "${entry.id.emdb}/${relativePath(entry, filename)}"
		var last: String? = null
		for (root in archiveRoots) {
			try {
				return openDownload("$root/$relative")
			} catch (ex: InterruptedException) {
				Thread.currentThread().interrupt()
				throw EmdbException("EMDB download was interrupted")
			} catch (ex: EmdbException) {
				last = ex.message
			}
		}
		throw EmdbException(last ?: "Could not download the EMDB map")
	}

	private fun openDownload(url: String): RemoteMap {
		val request = HttpRequest.newBuilder(URI.create(url))
			.timeout(Duration.ofHours(2))
			.header("User-Agent", "nextpyp")
			.GET()
			.build()
		val response = try {
			http.send(request, HttpResponse.BodyHandlers.ofInputStream())
		} catch (ex: IOException) {
			throw EmdbException("Could not download the EMDB map${ex.message?.let { " ($it)" } ?: ""}")
		}
		if (response.statusCode() !in 200..299) {
			response.body().close()
			throw EmdbException("EMDB download failed (${response.statusCode()})")
		}
		val length = response.headers().firstValueAsLong("Content-Length")
		val size = if (length.isPresent && length.asLong >= 0) length.asLong else null
		return RemoteMap(response.body(), size)
	}

	/**
	 * Inflate gzip when the payload starts with a gzip header. Either way, require a
	 * little-endian MRC/CCP4 header before any further bytes are consumed.
	 */
	fun openDecoded(raw: InputStream): InputStream {
		val push = PushbackInputStream(raw, 2)
		val b0 = push.read()
		val b1 = push.read()
		if (b0 < 0 || b1 < 0) {
			throw EmdbException("EMDB file is empty")
		}
		push.unread(b1)
		push.unread(b0)
		val source = if (b0 == 0x1f && b1 == 0x8b) {
			try {
				GZIPInputStream(push)
			} catch (ex: ZipException) {
				throw EmdbException("EMDB file is not gzip")
			}
		} else {
			push
		}
		val header = ByteArray(1024)
		var off = 0
		while (off < header.size) {
			val n = source.read(header, off, header.size - off)
			if (n < 0) {
				throw EmdbException("EMDB file is shorter than an MRC header")
			}
			off += n
		}
		if (!isLittleEndianMrc(header)) {
			throw EmdbException("EMDB file is not a little-endian MRC map")
		}
		return SequenceInputStream(ByteArrayInputStream(header), source)
	}

	fun isLittleEndianMrc(header: ByteArray): Boolean {
		if (header.size < 1024) {
			return false
		}
		val stampLittle = header[212] == 0x44.toByte()
			&& (header[213] == 0x41.toByte() || header[213] == 0x44.toByte())
			&& header[214] == 0.toByte()
			&& header[215] == 0.toByte()
		val stampBig = (header[212] == 0x11.toByte() && header[213] == 0x11.toByte() && header[214] == 0.toByte() && header[215] == 0.toByte())
			|| (header[212] == 0.toByte() && header[213] == 0.toByte() && header[214] == 0x11.toByte() && header[215] == 0x11.toByte())
		if (stampBig) {
			return false
		}
		val mode = intLe(header, 12)
		val dimsOk = intLe(header, 0) in 1..100_000
			&& intLe(header, 4) in 1..100_000
			&& intLe(header, 8) in 1..100_000
		val modeOk = mode == 0 || mode == 1 || mode == 2 || mode == 6 || mode == 12
		if (!dimsOk || !modeOk) {
			return false
		}
		if (stampLittle) {
			return true
		}
		val modeBe = intBe(header, 12)
		val beModeOk = modeBe == 0 || modeBe == 1 || modeBe == 2 || modeBe == 6 || modeBe == 12
		return !beModeOk
	}

	private fun maskName(id: EmdbId) =
		Regex("""emd_${Regex.escape(id.digits)}_msk_\d+\.map(\.gz)?""")

	private fun basename(path: String) =
		path.substringAfterLast('/').substringAfterLast('\\')

	private fun JsonObject.obj(name: String): JsonObject? =
		this[name] as? JsonObject

	private fun JsonObject.text(name: String): String? =
		(this[name] as? JsonPrimitive)?.contentOrNull

	private fun JsonObject?.scalar(name: String): String? =
		(this?.get(name) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

	private fun JsonObject?.axis(name: String): Pair<String?, String?> {
		val node = this?.get(name) ?: return null to null
		val obj = node as? JsonObject
		return if (obj != null) {
			obj.scalar("valueOf_") to obj.scalar("units")
		} else {
			node.textValue() to null
		}
	}

	private fun JsonElement.textValue(): String? =
		(this as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

	private fun countText(raw: String?): String? {
		val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
		val value = text.toDoubleOrNull() ?: return null
		if (value <= 0.0 || value > 100_000.0) {
			return null
		}
		return if (value % 1.0 == 0.0) value.toLong().toString() else text
	}

	private fun JsonElement.objects(): List<JsonObject> =
		when (this) {
			is JsonArray -> mapNotNull { it as? JsonObject }
			is JsonObject -> listOf(this)
			else -> emptyList()
		}

	private fun intLe(header: ByteArray, offset: Int): Int =
		(header[offset].toInt() and 0xff) or
			((header[offset + 1].toInt() and 0xff) shl 8) or
			((header[offset + 2].toInt() and 0xff) shl 16) or
			((header[offset + 3].toInt() and 0xff) shl 24)

	private fun intBe(header: ByteArray, offset: Int): Int =
		((header[offset].toInt() and 0xff) shl 24) or
			((header[offset + 1].toInt() and 0xff) shl 16) or
			((header[offset + 2].toInt() and 0xff) shl 8) or
			(header[offset + 3].toInt() and 0xff)
}

/** Counts bytes read from an upstream stream. Used to report EMDB download progress. */
class CountingInputStream(private val upstream: InputStream) : InputStream() {
	var readBytes: Long = 0
		private set

	override fun read(): Int {
		val value = upstream.read()
		if (value >= 0) {
			readBytes += 1
		}
		return value
	}

	override fun read(b: ByteArray, off: Int, len: Int): Int {
		val n = upstream.read(b, off, len)
		if (n > 0) {
			readBytes += n
		}
		return n
	}

	override fun close() {
		upstream.close()
	}
}
