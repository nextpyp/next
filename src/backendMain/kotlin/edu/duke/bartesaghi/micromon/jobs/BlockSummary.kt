package edu.duke.bartesaghi.micromon.jobs

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import edu.duke.bartesaghi.micromon.getArray
import edu.duke.bartesaghi.micromon.getBool
import edu.duke.bartesaghi.micromon.getInt
import edu.duke.bartesaghi.micromon.getObject
import edu.duke.bartesaghi.micromon.getStrings
import edu.duke.bartesaghi.micromon.services.ImageSize
import edu.duke.bartesaghi.micromon.services.RelionPolishPlot
import org.bson.Document


/**
 * Facts PYP already knew when a Relion block finished.
 * [Job.data] reads this instead of scanning STAR files and job directories.
 * Missing fields mean the block finished before this was recorded.
 */
data class BlockSummary(
	val classCount: Int? = null,
	val splitIndexes: List<Int>? = null,
	val selectedClassNums: List<Int>? = null,
	val selectedBySplit: Map<Int, List<Int>>? = null,
	val classScores: Map<Int, Double>? = null,
	val galleryNames: List<String>? = null,
	val galleryParticleCounts: List<Long>? = null,
	val hasMontage: Boolean? = null,
	val plots: List<String>? = null
) {

	fun hasSelection(): Boolean =
		selectedClassNums != null || selectedBySplit != null || classScores != null

	/** Overlay fields PYP sent. Absent fields keep the previous value. */
	fun merge(incoming: BlockSummary): BlockSummary =
		BlockSummary(
			classCount = incoming.classCount ?: classCount,
			splitIndexes = incoming.splitIndexes ?: splitIndexes,
			selectedClassNums = incoming.selectedClassNums ?: selectedClassNums,
			selectedBySplit = incoming.selectedBySplit ?: selectedBySplit,
			classScores = incoming.classScores ?: classScores,
			galleryNames = incoming.galleryNames ?: galleryNames,
			galleryParticleCounts = incoming.galleryParticleCounts ?: galleryParticleCounts,
			hasMontage = incoming.hasMontage ?: hasMontage,
			plots = incoming.plots ?: plots
		)

	fun toDoc(): Document = Document().also { doc ->
		classCount?.let { doc["classCount"] = it }
		splitIndexes?.let { doc["splitIndexes"] = it }
		selectedClassNums?.let { doc["selectedClassNums"] = it }
		selectedBySplit?.let { bySplit ->
			doc["selectedBySplit"] = Document().also { nested ->
				bySplit.forEach { (split, nums) -> nested[split.toString()] = nums }
			}
		}
		classScores?.let { scores ->
			doc["classScores"] = Document().also { nested ->
				scores.forEach { (classNum, score) -> nested[classNum.toString()] = score }
			}
		}
		galleryNames?.let { doc["galleryNames"] = it }
		galleryParticleCounts?.let { doc["galleryParticleCounts"] = it }
		hasMontage?.let { doc["hasMontage"] = it }
		plots?.let { doc["plots"] = it }
	}

	fun polishPlots(): List<RelionPolishPlot> =
		plots.orEmpty().map { id ->
			when (id) {
				"bfactors" -> RelionPolishPlot(id, "B-factors", "summary")
				"scalefactors" -> RelionPolishPlot(id, "Scale factors", "summary")
				else -> if (id.startsWith("track-")) {
					RelionPolishPlot(id, id.removePrefix("track-"), "track")
				} else {
					RelionPolishPlot(id, id, "summary")
				}
			}
		}

	companion object {

		fun fromDoc(doc: Document?): BlockSummary? {
			if (doc == null || doc.isEmpty()) {
				return null
			}
			return BlockSummary(
				classCount = (doc.get("classCount") as? Number)?.toInt(),
				splitIndexes = doc.intList("splitIndexes"),
				selectedClassNums = doc.intList("selectedClassNums"),
				selectedBySplit = (doc.get("selectedBySplit") as? Document)?.let { nested ->
					nested.mapNotNull { (key, value) ->
						val split = key.toIntOrNull() ?: return@mapNotNull null
						val nums = (value as? List<*>)?.mapNotNull { (it as? Number)?.toInt() } ?: emptyList()
						split to nums
					}.toMap().ifEmpty { null }
				},
				classScores = (doc.get("classScores") as? Document)?.let { nested ->
					nested.mapNotNull { (key, value) ->
						val classNum = key.toIntOrNull() ?: return@mapNotNull null
						val score = (value as? Number)?.toDouble() ?: return@mapNotNull null
						classNum to score
					}.toMap().ifEmpty { null }
				},
				galleryNames = (doc.get("galleryNames") as? List<*>)?.mapNotNull { it as? String },
				galleryParticleCounts = (doc.get("galleryParticleCounts") as? List<*>)?.mapNotNull { (it as? Number)?.toLong() },
				hasMontage = doc.get("hasMontage") as? Boolean,
				plots = (doc.get("plots") as? List<*>)?.mapNotNull { it as? String }
			).takeUnless { it.isEmpty() }
		}

		fun fromRpc(params: ObjectNode): BlockSummary {
			val selection = params.getObject("selection")
			val gallery = params.getObject("gallery")
			return BlockSummary(
				classCount = params.getInt("class_count"),
				splitIndexes = params.intList("split_indexes"),
				selectedClassNums = selection?.intList("selected_class_nums"),
				selectedBySplit = selection?.intKeyIntListMap("selected_by_split"),
				classScores = selection?.intKeyDoubleMap("class_scores"),
				galleryNames = gallery?.getStrings("names"),
				galleryParticleCounts = gallery?.longList("particle_counts"),
				hasMontage = gallery?.getBool("has_montage"),
				plots = params.getStrings("plots")
			)
		}

		private fun BlockSummary.isEmpty(): Boolean =
			classCount == null && splitIndexes == null && selectedClassNums == null
				&& selectedBySplit == null && classScores == null && galleryNames == null
				&& galleryParticleCounts == null && hasMontage == null && plots == null

		private fun Document.intList(key: String): List<Int>? =
			(get(key) as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }

		private fun ObjectNode.intList(key: String): List<Int>? {
			val array = getArray(key) ?: return null
			return array.map { node -> node.intValueOrNull() ?: 0 }
		}

		private fun ObjectNode.longList(key: String): List<Long>? {
			val array = getArray(key) ?: return null
			return array.map { node -> node.longValueOrNull() ?: 0L }
		}

		private fun ObjectNode.intKeyIntListMap(key: String): Map<Int, List<Int>>? {
			val obj = getObject(key) ?: return null
			val out = linkedMapOf<Int, List<Int>>()
			val fields = obj.fields()
			while (fields.hasNext()) {
				val (name, value) = fields.next()
				val split = name.toIntOrNull() ?: continue
				if (!value.isArray) {
					continue
				}
				out[split] = value.map { it.intValueOrNull() ?: 0 }
			}
			return out
		}

		private fun ObjectNode.intKeyDoubleMap(key: String): Map<Int, Double>? {
			val obj = getObject(key) ?: return null
			val out = linkedMapOf<Int, Double>()
			val fields = obj.fields()
			while (fields.hasNext()) {
				val (name, value) = fields.next()
				val classNum = name.toIntOrNull() ?: continue
				if (!value.isNumber) {
					continue
				}
				out[classNum] = value.doubleValue()
			}
			return out
		}

		private fun JsonNode.intValueOrNull(): Int? =
			if (isIntegralNumber) intValue() else null

		private fun JsonNode.longValueOrNull(): Long? =
			if (isIntegralNumber) longValue() else null
	}
}


fun Job.summaryGalleryDiagramUrl(): String {
	val names = summary?.galleryNames.orEmpty()
	return if (summary?.hasMontage == true || names.isNotEmpty()) {
		ExtractGallery.montageUrl(idOrThrow)
	} else {
		"img/placeholder/${ImageSize.Small.id}"
	}
}
