package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.jobs.JobDataLoadContext
import edu.duke.bartesaghi.micromon.mongo.Database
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
import java.time.Instant
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile


class TwoDClasses(
	val ownerId: String,
	val twoDClassesId: String,
	val created: Instant = Instant.now(),
	val classes: List<TwoDClassData> = emptyList(),
	val metadataLabels: List<String> = emptyList(),
	val splitIndex: Int? = Class2dSplitIds.parseSplitIndex(twoDClassesId),
	/** Webp path PYP sent with write_classes. Avoids probing candidate filenames. */
	val imageFile: String? = null
) {

	companion object {

		fun fromDoc(doc: Document): TwoDClasses {
			val twoDClassesId = doc.getString("twoDClassesId") ?: throw NoSuchElementException("2D classes document has no classes id")
			return TwoDClasses(
				ownerId = doc.getString("ownerId") ?: throw NoSuchElementException("2D classes document has no owner id"),
				twoDClassesId = twoDClassesId,
				created = Instant.ofEpochMilli(doc.getLong("timestamp") ?: throw NoSuchElementException("2D classes document has no timestamp")),
				classes = doc.getListOfDocuments("classes")?.map { classFromDoc(it) } ?: emptyList(),
				metadataLabels = doc.getListOfStrings("metadataLabels") ?: emptyList(),
				splitIndex = doc.getNumberAsInt("splitIndex") ?: Class2dSplitIds.parseSplitIndex(twoDClassesId),
				imageFile = doc.getString("imageFile")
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

		fun imagePath(session: SingleParticleSession, twoDClassesId: String): Path =
			session.pypDir(session.newestArgs().pypNamesOrThrow()) / "class2d" / "${twoDClassesId}_classes.webp"

		fun imagePath(session: TomographySession, twoDClassesId: String): Path =
			session.pypDir(session.newestArgs().pypNamesOrThrow()) / "class2d" / "${twoDClassesId}_classes.webp"

		fun imagePath(job: Job, twoDClassesId: String): Path {
			val stored = get(job.idOrThrow, twoDClassesId)?.imageFile
			if (!stored.isNullOrBlank()) {
				return java.nio.file.Paths.get(stored)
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
			val table = Class2dStarParser.parseClassTable(
				class2dDir(job, twoDClassesId),
				Class2dSplitIds.fileStem(twoDClassesId)
			)
			return maxOf(table.classes.size, table.classes.maxOfOrNull { it.classNum } ?: 0)
		}

		fun withMetadata(job: Job, twoDClasses: TwoDClasses): TwoDClasses {
			val needsEnrichment = twoDClasses.classes.isEmpty()
				|| twoDClasses.classes.all { it.numParticles == 0 }
			if (!needsEnrichment || JobDataLoadContext.skipFilesystemCounts) {
				return twoDClasses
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
				metadataLabels = table.labels.ifEmpty { twoDClasses.metadataLabels }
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
		imageFile: String? = this.imageFile
	) = TwoDClasses(ownerId, twoDClassesId, created, classes, metadataLabels, splitIndex, imageFile)

	fun toDoc() = Document().apply {
		this["ownerId"] = ownerId
		this["twoDClassesId"] = twoDClassesId
		this["timestamp"] = created.toEpochMilli()
		this["metadataLabels"] = metadataLabels
		splitIndex?.let { this["splitIndex"] = it }
		imageFile?.let { this["imageFile"] = it }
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
