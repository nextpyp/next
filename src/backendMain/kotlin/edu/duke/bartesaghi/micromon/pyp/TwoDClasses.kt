package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.jobs.JobDataLoadContext
import edu.duke.bartesaghi.micromon.jobs.storedDisplayedParticleCount
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mtime
import edu.duke.bartesaghi.micromon.mongo.getListOfDocuments
import edu.duke.bartesaghi.micromon.mongo.getListOfStrings
import edu.duke.bartesaghi.micromon.mongo.getNumberAsInt
import edu.duke.bartesaghi.micromon.services.Class2dSplitIds
import edu.duke.bartesaghi.micromon.services.TwoDClassData
import edu.duke.bartesaghi.micromon.services.TwoDClassesData
import edu.duke.bartesaghi.micromon.sessions.SingleParticleSession
import edu.duke.bartesaghi.micromon.sessions.TomographySession
import edu.duke.bartesaghi.micromon.sessions.pypNamesOrThrow
import org.bson.Document
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readAttributes


class TwoDClasses(
	val ownerId: String,
	val twoDClassesId: String,
	val created: Instant = Instant.now(),
	val classes: List<TwoDClassData> = emptyList(),
	val metadataLabels: List<String> = emptyList(),
	val splitIndex: Int? = Class2dSplitIds.parseSplitIndex(twoDClassesId),
	/** Webp path PYP sent with write_classes. Avoids probing candidate filenames. */
	val imageFile: String? = null,
	/**
	 * mtime, in epoch millis, of the data star these per-class counts were read from.
	 * [NO_PARTICLE_STAR] means that star was absent. Null means the counts have not
	 * been taken from a data star yet.
	 */
	val particleStarMillis: Long? = null
) {

	companion object {

		/** Stored when the iteration has no `run_it*_data.star`. */
		const val NO_PARTICLE_STAR = -1L

		/**
		 * True when [recordedMillis] is the data star we already counted and the
		 * class list is non-empty. A newer star, or counts that never came from
		 * one, need another read.
		 */
		fun particleCountsCurrent(recordedMillis: Long?, starMillis: Long, classCount: Int): Boolean =
			classCount > 0 && recordedMillis != null && recordedMillis == starMillis

		/**
		 * Per-class occupancy from Relion's class distribution and the particle
		 * total already stored on the block. Null when a class has no distribution,
		 * so the caller can fall back to reading the data star.
		 */
		fun countsFromClassDistribution(classes: List<TwoDClassData>, total: Long): List<TwoDClassData>? {
			if (total <= 0L || classes.isEmpty()) {
				return null
			}
			if (classes.any { it.metadata["rlnClassDistribution"] == null }) {
				return null
			}
			return classes.map { cls ->
				val fraction = cls.metadata["rlnClassDistribution"] ?: 0.0
				cls.copy(numParticles = kotlin.math.round(fraction * total).toInt())
			}
		}

		/**
		 * Soft occupancy from model metadata only — no data.star read.
		 * Prefers `rlnNrOfSignificantSamples`, then `rlnClassDistribution * total`.
		 */
		fun softParticleCounts(classes: List<TwoDClassData>, total: Long? = null): List<TwoDClassData>? {
			if (classes.isEmpty()) {
				return null
			}
			if (classes.all { it.metadata["rlnNrOfSignificantSamples"] != null }) {
				return classes.map { cls ->
					val samples = cls.metadata["rlnNrOfSignificantSamples"] ?: 0.0
					cls.copy(numParticles = kotlin.math.round(samples).toInt().coerceAtLeast(0))
				}
			}
			return total?.let { countsFromClassDistribution(classes, it) }
		}

		fun fromDoc(doc: Document): TwoDClasses {
			val twoDClassesId = doc.getString("twoDClassesId") ?: throw NoSuchElementException("2D classes document has no classes id")
			return TwoDClasses(
				ownerId = doc.getString("ownerId") ?: throw NoSuchElementException("2D classes document has no owner id"),
				twoDClassesId = twoDClassesId,
				created = Instant.ofEpochMilli(doc.getLong("timestamp") ?: throw NoSuchElementException("2D classes document has no timestamp")),
				classes = doc.getListOfDocuments("classes")?.map { classFromDoc(it) } ?: emptyList(),
				metadataLabels = doc.getListOfStrings("metadataLabels") ?: emptyList(),
				splitIndex = doc.getNumberAsInt("splitIndex") ?: Class2dSplitIds.parseSplitIndex(twoDClassesId),
				imageFile = doc.getString("imageFile"),
				particleStarMillis = (doc.get("particleStarMillis") as? Number)?.toLong()
			)
		}

		private fun classFromDoc(doc: Document): TwoDClassData {
			val metadataDoc = doc.get("metadata") as? Document
			val metadata = linkedMapOf<String, Double>()
			metadataDoc?.forEach { (key, value) ->
				when (value) {
					is Number -> metadata[key] = value.toDouble()
				}
			}
			return TwoDClassData(
				classNum = doc.getNumberAsInt("classNum") ?: 0,
				numParticles = doc.getNumberAsInt("numParticles") ?: 0,
				metadata = metadata,
				classScore = (doc.get("classScore") as? Number)?.toDouble()
			)
		}

		fun get(ownerId: String, classesId: String): TwoDClasses? =
			Database.instance.twoDClasses.get(ownerId, classesId)
				?.let { fromDoc(it) }

		fun getAll(ownerId: String): List<TwoDClasses> =
			Database.instance.twoDClasses.getAll(ownerId) { cursor ->
				cursor
					.map { fromDoc(it) }
					.toList()
			}

		/**
		 * Classes to show for a job. The database often has only the last publish,
		 * and a finished iteration can lack its collage, so also read every
		 * `run_it*_classes.webp` under `relion/Class2D` and `splitN`.
		 */
		fun forJob(job: Job): List<TwoDClasses> {
			val stored = getAll(job.idOrThrow).map { it.withSplitFromImage() }
			val storedById = indexStored(stored)
			val onDisk = iterationsOnDisk(job.idOrThrow, class2dDir(job), storedById)
			if (onDisk.isEmpty()) {
				return stored
			}
			val diskIds = onDisk.map { it.twoDClassesId }.toSet()
			val extras = stored.filter {
				Class2dSplitIds.normalizeStem(it.twoDClassesId) !in diskIds && it.splitIndex != null
			}
			return extras + onDisk
		}

		/**
		 * Index by both the normalized stem and legacy `run_it*_classes` ids so live
		 * publishes merge onto disk-discovered iterations.
		 */
		internal fun indexStored(stored: List<TwoDClasses>): Map<String, TwoDClasses> {
			val map = linkedMapOf<String, TwoDClasses>()
			fun putBest(key: String, item: TwoDClasses) {
				val prev = map[key]
				val itemHasCounts = item.classes.any { it.numParticles > 0 }
				val prevHasCounts = prev?.classes?.any { it.numParticles > 0 } == true
				if (prev == null || (!prevHasCounts && itemHasCounts)) {
					map[key] = item
				}
			}
			for (item in stored) {
				putBest(item.twoDClassesId, item)
				putBest(Class2dSplitIds.normalizeStem(item.twoDClassesId), item)
			}
			return map
		}

		/**
		 * Highest `run_itNNN`. File mtime is not iteration order: a later write of an
		 * earlier iteration must not hide the final data star the selection job filters.
		 */
		fun finalByIteration(classes: List<TwoDClasses>): TwoDClasses? =
			classes.maxWithOrNull(compareBy<TwoDClasses> {
				Class2dSplitIds.iterationNumber(it.twoDClassesId) ?: Int.MIN_VALUE
			}.thenBy { it.created })

		/**
		 * Newest iteration may recount from the data star once. Older all-zero
		 * iterations (and a still-zero final after that) use soft occupancy only.
		 */
		fun withLatestParticleCounts(job: Job, classes: List<TwoDClasses>): List<TwoDClasses> {
			val latestId = finalByIteration(classes)?.twoDClassesId
			val totalHint = job.storedDisplayedParticleCount()
				?: classes.asReversed()
					.firstOrNull { item -> item.classes.any { it.numParticles > 0 } }
					?.classes
					?.sumOf { it.numParticles.toLong() }
					?.takeIf { it > 0L }
			return classes.map { item ->
				val isFinal = item.twoDClassesId == latestId
				val enriched = when {
					item.classes.isEmpty() || isFinal ->
						withMetadata(job, item, forceParticleCounts = isFinal)
					else -> item
				}
				if (enriched.classes.isNotEmpty() && enriched.classes.all { it.numParticles == 0 }) {
					softParticleCounts(enriched.classes, totalHint)
						?.let { enriched.copy(classes = it) }
						?: enriched
				} else {
					enriched
				}
			}
		}

		fun iterationsOnDisk(
			ownerId: String,
			class2dDir: Path,
			known: Map<String, TwoDClasses> = emptyMap()
		): List<TwoDClasses> {
			if (!class2dDir.exists() || !class2dDir.isDirectory()) {
				return emptyList()
			}
			val found = ArrayList<TwoDClasses>()
			found.addAll(iterationsInDir(ownerId, class2dDir, splitIndex = null, known))
			val splitDirs = class2dDir.listDirectoryEntries()
				.filter { it.isDirectory() && it.name.matches(Regex("""split\d+""")) }
				.sortedBy { it.name.removePrefix("split").toIntOrNull() ?: 0 }
			for (dir in splitDirs) {
				val split = dir.name.removePrefix("split").toIntOrNull() ?: continue
				found.addAll(iterationsInDir(ownerId, dir, split, known))
			}
			return found
		}

		/**
		 * Newest iteration already counted for this data star. One directory
		 * listing, then the database. Misses fall through to [forJob].
		 */
		fun cachedFinal(job: Job, splitIndex: Int?): TwoDClasses? {
			if (JobDataLoadContext.skipFilesystemCounts) {
				return null
			}
			val dir = if (splitIndex != null) class2dDir(job) / "split$splitIndex" else class2dDir(job)
			if (!dir.exists() || !dir.isDirectory()) {
				return null
			}
			val webp = dir.listDirectoryEntries("run_it*_classes.webp")
				.filter { it.isRegularFile() }
				.maxWithOrNull(compareBy { Class2dSplitIds.iterationNumber(it.name) ?: Int.MIN_VALUE })
				?: return null
			val stem = webp.name.removeSuffix("_classes.webp")
			val id = if (splitIndex != null) "split${splitIndex}_$stem" else stem
			val stored = get(job.idOrThrow, id) ?: return null
			if (!particleCountsFresh(job, stored)) {
				return null
			}
			return stored
		}

		fun particleCountsFresh(job: Job, twoDClasses: TwoDClasses): Boolean =
			particleCountsCurrent(
				twoDClasses.particleStarMillis,
				dataStarMillis(job, twoDClasses),
				twoDClasses.classes.size
			)

		fun dataStarMillis(job: Job, twoDClasses: TwoDClasses): Long {
			val star = Class2dStarParser.locateStar(
				class2dDir(job, twoDClasses.twoDClassesId),
				Class2dSplitIds.fileStem(twoDClasses.twoDClassesId),
				listOf("_data.star")
			) ?: return NO_PARTICLE_STAR
			return star.mtime()?.toMillis() ?: NO_PARTICLE_STAR
		}

		private fun iterationsInDir(
			ownerId: String,
			dir: Path,
			splitIndex: Int?,
			known: Map<String, TwoDClasses>
		): List<TwoDClasses> {
			val webps = dir.listDirectoryEntries("run_it*_classes.webp")
				.filter { it.isRegularFile() }
				.sortedBy { it.name }
			return webps.map { webp ->
				val stem = webp.name.removeSuffix("_classes.webp")
				val id = if (splitIndex != null) "split${splitIndex}_$stem" else stem
				val existing = known[id]
					?: known["${id}_classes"]
					?: known[Class2dSplitIds.normalizeStem(id)]
				if (existing != null && existing.classes.isNotEmpty()) {
					val existingImage = existing.imageFile?.let { java.nio.file.Paths.get(it) }
					val existingImageOk = existingImage != null && existingImage.exists() && existingImage.isRegularFile()
					return@map existing.copy(
						twoDClassesId = id,
						imageFile = if (existingImageOk) existing.imageFile else webp.toAbsolutePath().toString(),
						splitIndex = existing.splitIndex ?: splitIndex
					)
				}
				// Model star only. Counting particles reads each data.star, which is the
				// NFS scan project load already refuses to do.
				val table = Class2dStarParser.parseClassTable(dir, stem, countParticles = false)
				val classes = table.classes.map { row ->
					TwoDClassData(
						classNum = row.classNum,
						numParticles = row.numParticles,
						metadata = row.metadata
					)
				}
				val created = webp.readAttributes<BasicFileAttributes>().lastModifiedTime().toInstant()
				TwoDClasses(
					ownerId = ownerId,
					twoDClassesId = id,
					created = created,
					classes = classes,
					metadataLabels = table.labels,
					splitIndex = splitIndex,
					imageFile = webp.toAbsolutePath().toString()
				)
			}
		}

		fun imagePath(session: SingleParticleSession, twoDClassesId: String): Path =
			storedImageOr(session.idOrThrow, twoDClassesId) {
				session.pypDir(session.newestArgs().pypNamesOrThrow()) / "class2d" / "${twoDClassesId}_classes.webp"
			}

		fun imagePath(session: TomographySession, twoDClassesId: String): Path =
			storedImageOr(session.idOrThrow, twoDClassesId) {
				session.pypDir(session.newestArgs().pypNamesOrThrow()) / "class2d" / "${twoDClassesId}_classes.webp"
			}

		/**
		 * Session contact sheets are ordered by particle count, then class number.
		 * The returned value is the 1-based tile position [Class2dMontage.cropClass] expects.
		 * An empty class list means the sheet was written in class-number order.
		 */
		fun sessionTilePosition(classes: List<TwoDClassData>, classNum: Int): Int {
			if (classes.isEmpty()) {
				return classNum
			}
			val ordered = classes.sortedWith(
				compareByDescending<TwoDClassData> { it.numParticles }.thenBy { it.classNum }
			)
			val index = ordered.indexOfFirst { it.classNum == classNum }
			return if (index >= 0) index + 1 else classNum
		}

		/** Class count from stored rows. Zero means the caller should infer it from the montage. */
		fun sessionMontageClassCount(classes: List<TwoDClassData>): Int {
			if (classes.isEmpty()) {
				return 0
			}
			return maxOf(classes.size, classes.maxOf { it.classNum })
		}

		private fun storedImageOr(ownerId: String, twoDClassesId: String, fallback: () -> Path): Path {
			val stored = get(ownerId, twoDClassesId)?.imageFile
			if (!stored.isNullOrBlank()) {
				val path = java.nio.file.Paths.get(stored)
				if (path.exists() && path.isRegularFile()) {
					return path
				}
			}
			return fallback()
		}

		fun imagePath(job: Job, twoDClassesId: String): Path {
			val stored = get(job.idOrThrow, twoDClassesId)?.imageFile
			if (!stored.isNullOrBlank()) {
				val path = java.nio.file.Paths.get(stored)
				if (path.exists() && path.isRegularFile()) {
					return path
				}
			}
			val dir = class2dDir(job, twoDClassesId)
			val stem = Class2dSplitIds.fileStem(twoDClassesId)
			val candidates = listOf(
				dir / "${stem}.webp",
				dir / "${stem}_classes.webp",
				dir / "${stem.removeSuffix("_classes")}_classes.webp",
				class2dDir(job) / "${twoDClassesId}.webp",
				class2dDir(job) / "${twoDClassesId}_classes.webp"
			)
			return candidates.firstOrNull { it.exists() && it.isRegularFile() }
				?: (dir / "${stem}.webp")
		}

		fun class2dDir(job: Job, twoDClassesId: String? = null): Path {
			val base = job.dir / "relion" / "Class2D"
			val split = twoDClassesId?.let { Class2dSplitIds.parseSplitIndex(it) }
			return if (split != null) base / "split$split" else base
		}

		fun montageClassCount(job: Job, twoDClassesId: String): Int {
			val cached = get(job.idOrThrow, twoDClassesId)
				?.let { withMetadata(job, it) }
			if (cached != null && cached.classes.isNotEmpty()) {
				return maxOf(cached.classes.size, cached.classes.maxOf { it.classNum })
			}
			val stem = Class2dSplitIds.fileStem(twoDClassesId)
			val fromHeader = Class2dStarParser.nrClasses(class2dDir(job, twoDClassesId), stem)
			if (fromHeader > 0) {
				return fromHeader
			}
			val table = Class2dStarParser.parseClassTable(
				class2dDir(job, twoDClassesId),
				stem,
				countParticles = false
			)
			return maxOf(table.classes.size, table.classes.maxOfOrNull { it.classNum } ?: 0)
		}

		/**
		 * Enrich class rows from model metadata. A full `*_data.star` scan runs only
		 * when [forceParticleCounts] is true (newest iteration on gallery load).
		 * Live publishes must call with [forceParticleCounts] false.
		 */
		fun withMetadata(job: Job, twoDClasses: TwoDClasses, forceParticleCounts: Boolean = false): TwoDClasses {
			if (JobDataLoadContext.skipFilesystemCounts) {
				return twoDClasses
			}
			// Already processed this data star. Soft-fill zeros without re-reading it.
			if (particleCountsFresh(job, twoDClasses)) {
				if (twoDClasses.classes.any { it.numParticles > 0 }) {
					return twoDClasses
				}
				val soft = softParticleCounts(twoDClasses.classes, job.storedDisplayedParticleCount())
					?: return twoDClasses
				val enriched = twoDClasses.copy(classes = soft)
				if (soft != twoDClasses.classes) {
					enriched.write()
				}
				return enriched
			}
			val needsEnrichment = forceParticleCounts
				|| twoDClasses.classes.isEmpty()
				|| twoDClasses.classes.all { it.numParticles == 0 }
			if (!needsEnrichment) {
				return twoDClasses
			}
			val soft = softParticleCounts(twoDClasses.classes, job.storedDisplayedParticleCount())
			if (soft != null) {
				val enriched = twoDClasses.copy(
					classes = soft,
					particleStarMillis = dataStarMillis(job, twoDClasses)
				)
				if (enriched.particleStarMillis != twoDClasses.particleStarMillis || soft != twoDClasses.classes) {
					enriched.write()
				}
				return enriched
			}
			// No large STAR reads on live publish / non-forced paths.
			if (!forceParticleCounts) {
				if (twoDClasses.classes.isNotEmpty()) {
					return twoDClasses
				}
				// Structure only from the model star.
				val table = Class2dStarParser.parseClassTable(
					class2dDir(job, twoDClasses.twoDClassesId),
					Class2dSplitIds.fileStem(twoDClasses.twoDClassesId),
					countParticles = false
				)
				if (table.classes.isEmpty()) {
					return twoDClasses
				}
				val enriched = twoDClasses.copy(
					classes = table.classes.map { row ->
						TwoDClassData(row.classNum, row.numParticles, row.metadata)
					},
					metadataLabels = table.labels.ifEmpty { twoDClasses.metadataLabels }
				)
				enriched.write()
				return enriched
			}
			val table = Class2dStarParser.parseClassTable(
				class2dDir(job, twoDClasses.twoDClassesId),
				Class2dSplitIds.fileStem(twoDClasses.twoDClassesId)
			)
			if (table.classes.isEmpty()) {
				return twoDClasses
			}
			val existingByNum = twoDClasses.classes.associateBy { it.classNum }
			val enriched = twoDClasses.copy(
				classes = table.classes.map { row ->
					val existing = existingByNum[row.classNum]
					TwoDClassData(
						classNum = row.classNum,
						numParticles = if (row.numParticles > 0) row.numParticles else existing?.numParticles ?: 0,
						metadata = row.metadata.ifEmpty { existing?.metadata.orEmpty() },
						classScore = existing?.classScore
					)
				},
				metadataLabels = table.labels.ifEmpty { twoDClasses.metadataLabels },
				particleStarMillis = dataStarMillis(job, twoDClasses)
			)
			enriched.write()
			return enriched
		}
	}

	fun copy(
		ownerId: String = this.ownerId,
		twoDClassesId: String = this.twoDClassesId,
		created: Instant = this.created,
		classes: List<TwoDClassData> = this.classes,
		metadataLabels: List<String> = this.metadataLabels,
		splitIndex: Int? = this.splitIndex,
		imageFile: String? = this.imageFile,
		particleStarMillis: Long? = this.particleStarMillis
	) = TwoDClasses(ownerId, twoDClassesId, created, classes, metadataLabels, splitIndex, imageFile, particleStarMillis)

	/**
	 * Iterations that only saved a montage still need one row per tile or the
	 * gallery draws nothing. The placeholders are not written back to the database.
	 */
	fun forSessionDisplay(imagePath: Path): TwoDClasses {
		if (classes.isNotEmpty()) {
			return this
		}
		if (!imagePath.exists() || !imagePath.isRegularFile()) {
			return this
		}
		val image = try {
			Class2dTileCache.readWebp(imagePath)
		} catch (_: Throwable) {
			return this
		}
		val count = Class2dMontage.inferContactSheetCount(image.width, image.height)
		if (count <= 0) {
			return this
		}
		return copy(
			classes = (1..count).map { classNum ->
				TwoDClassData(classNum = classNum, numParticles = 0)
			}
		)
	}

	fun withSplitFromImage(): TwoDClasses {
		val id = Class2dSplitIds.storageId(twoDClassesId, imageFile)
		if (id == twoDClassesId) {
			return this
		}
		return copy(
			twoDClassesId = id,
			splitIndex = Class2dSplitIds.parseSplitIndex(id)
		)
	}

	fun toDoc() = Document().apply {
		this["ownerId"] = ownerId
		this["twoDClassesId"] = twoDClassesId
		this["timestamp"] = created.toEpochMilli()
		this["metadataLabels"] = metadataLabels
		splitIndex?.let { this["splitIndex"] = it }
		imageFile?.let { this["imageFile"] = it }
		particleStarMillis?.let { this["particleStarMillis"] = it }
		this["classes"] = classes.map { cls ->
			Document().apply {
				this["classNum"] = cls.classNum
				this["numParticles"] = cls.numParticles
				this["metadata"] = Document().apply {
					cls.metadata.forEach { (key, value) -> this[key] = value }
				}
				cls.classScore?.let { this["classScore"] = it }
			}
		}
	}

	fun write() =
		Database.instance.twoDClasses.write(ownerId, twoDClassesId, toDoc())

	fun toData() =
		TwoDClassesData(
			ownerId,
			twoDClassesId,
			created.toEpochMilli(),
			classes,
			metadataLabels,
			splitIndex
		)
}
