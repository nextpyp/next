package edu.duke.bartesaghi.micromon.mongo.migrations

import com.mongodb.client.MongoCollection
import com.mongodb.client.model.Filters
import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.DatabaseConnection
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.mongo.useCursor
import edu.duke.bartesaghi.micromon.nodes.TomographyPreprocessingNodeConfig
import edu.duke.bartesaghi.micromon.services.TomographySessionData
import org.bson.Document
import org.bson.conversions.Bson
import org.slf4j.Logger


/**
 * Tomography sessions and pre-processing blocks used to denoise and segment whenever the chosen
 * method could run: topaz, noise2map or easymode, or a method whose trained model was set.
 * Both steps now run only when their new switch is on ("Denoise tomograms", "Segment tomograms"),
 * which is off by default. Turn the switch on wherever the old rule would have run the step,
 * so upgrading doesn't silently stop it.
 */
internal object DenoiseSegmentEnable {

	const val DENOISE_ENABLE = "tomo_denoise_enable"
	const val SEGMENT_ENABLE = "tomo_mem_enable"

	private val DENOISE_WITHOUT_MODEL = setOf("topaz", "noise2map", "easymode")
	private val DENOISE_MODEL_ARGS = mapOf(
		"isonet" to "tomo_denoise_isonet_model",
		"isonet2" to "tomo_denoise_isonet2_predict_model",
		"cryocare" to "tomo_denoise_cryocare_model"
	)
	// pyp's defaults when the values don't set them
	private const val DENOISE_DEFAULT_METHOD = "isonet"
	private const val SEGMENT_DEFAULT_METHOD = "membrain"

	/** Parses the flat `id = value` lines of an `ArgValuesToml`, with string values unquoted. */
	private fun parse(values: String): Map<String,String> =
		values.lines()
			.mapNotNull { line ->
				val i = line.indexOf('=')
					.takeIf { it > 0 }
					?: return@mapNotNull null
				val id = line.substring(0, i).trim()
				val value = line.substring(i + 1).trim()
					.removeSurrounding("\"")
					.removeSurrounding("'")
				id to value
			}
			.toMap()

	private fun String?.isSet(): Boolean =
		!isNullOrBlank() && this != "None"

	/** Adds the switches the old rule implies, or returns null when nothing changed. */
	fun migrate(values: String): String? {

		val args = parse(values)
		val add = ArrayList<String>()

		if (DENOISE_ENABLE !in args) {
			val method = args["tomo_denoise_method"] ?: DENOISE_DEFAULT_METHOD
			val denoised = method in DENOISE_WITHOUT_MODEL
				|| DENOISE_MODEL_ARGS[method]?.let { args[it].isSet() } == true
			if (denoised) {
				add.add("$DENOISE_ENABLE = true")
			}
		}

		if (SEGMENT_ENABLE !in args) {
			// the model was checked whatever the method, then the chosen method ran
			val method = args["tomo_mem_method"] ?: SEGMENT_DEFAULT_METHOD
			if (method == "easymode" || args["tomo_mem_model"].isSet()) {
				add.add("$SEGMENT_ENABLE = true")
			}
		}

		if (add.isEmpty()) {
			return null
		}
		return (listOf(values.trimEnd()) + add)
			.filter { it.isNotEmpty() }
			.joinToString("\n")
	}

	/** Migrates `finishedArgs.values` and `nextArgs.values` of the matching documents. */
	fun migrateCollection(collection: MongoCollection<Document>, filter: Bson): Int {

		val updatesById = collection
			.find(filter)
			.useCursor { cursor ->
				cursor
					.mapNotNull f@{ doc ->
						val updates = listOf("finishedArgs", "nextArgs")
							.mapNotNull { key ->
								val values = doc.getDocument(key)?.getString("values")
									?: return@mapNotNull null
								migrate(values)
									?.let { Updates.set("$key.values", it) }
							}
						if (updates.isEmpty()) {
							return@f null
						}
						doc.getObjectId("_id") to updates
					}
					.toList()
			}

		for ((id, updates) in updatesById) {
			collection.updateOne(Filters.eq("_id", id), Updates.combine(updates))
		}

		return updatesById.size
	}
}


fun migrationDenoiseSegmentEnable(database: DatabaseConnection, log: Logger) {

	val numSessions = DenoiseSegmentEnable.migrateCollection(
		database.db.getCollection("sessions"),
		Filters.eq("type", TomographySessionData.ID)
	)

	val numJobs = DenoiseSegmentEnable.migrateCollection(
		database.db.getCollection("jobs"),
		Filters.eq("configId", TomographyPreprocessingNodeConfig.ID)
	)

	log.info("Turned on denoising/segmentation switches for $numSessions tomography sessions and $numJobs pre-processing blocks.")
}
