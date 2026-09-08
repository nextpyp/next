package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getListOfDocuments
import edu.duke.bartesaghi.micromon.mongo.getListOfStrings
import edu.duke.bartesaghi.micromon.mongo.getNumberAsInt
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
	val metadataLabels: List<String> = emptyList()
) {

	companion object {

		fun fromDoc(doc: Document) =
			TwoDClasses(
				ownerId = doc.getString("ownerId") ?: throw NoSuchElementException("2D classes document has no owner id"),
				twoDClassesId = doc.getString("twoDClassesId") ?: throw NoSuchElementException("2D classes document has no classes id"),
				created = Instant.ofEpochMilli(doc.getLong("timestamp") ?: throw NoSuchElementException("2D classes document has no timestamp")),
				classes = doc.getListOfDocuments("classes")?.map { classFromDoc(it) } ?: emptyList(),
				metadataLabels = doc.getListOfStrings("metadataLabels") ?: emptyList()
			)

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
			val dir = class2dDir(job)
			val exact = dir / "${twoDClassesId}.webp"
			if (exact.exists() && exact.isRegularFile()) {
				return exact
			}
			val withSuffix = dir / "${twoDClassesId}_classes.webp"
			if (withSuffix.exists() && withSuffix.isRegularFile()) {
				return withSuffix
			}
			val stem = twoDClassesId.removeSuffix("_classes")
			val fromStem = dir / "${stem}_classes.webp"
			if (fromStem.exists() && fromStem.isRegularFile()) {
				return fromStem
			}
			return exact
		}

		fun class2dDir(job: Job): Path =
			job.dir / "relion" / "Class2D"

		fun withMetadata(job: Job, twoDClasses: TwoDClasses): TwoDClasses {
			val needsEnrichment = twoDClasses.classes.isEmpty()
				|| twoDClasses.classes.all { it.numParticles == 0 }
			if (!needsEnrichment) {
				return twoDClasses
			}
			val table = Class2dStarParser.parseClassTable(class2dDir(job), twoDClasses.twoDClassesId)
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
		metadataLabels: List<String> = this.metadataLabels
	) = TwoDClasses(ownerId, twoDClassesId, created, classes, metadataLabels)

	fun toDoc() = Document().apply {
		this["ownerId"] = ownerId
		this["twoDClassesId"] = twoDClassesId
		this["timestamp"] = created.toEpochMilli()
		this["metadataLabels"] = metadataLabels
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
			metadataLabels
		)
}
