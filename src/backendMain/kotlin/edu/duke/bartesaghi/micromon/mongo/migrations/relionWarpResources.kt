package edu.duke.bartesaghi.micromon.mongo.migrations

import com.mongodb.client.model.Filters
import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.DatabaseConnection
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.mongo.useCursor
import org.bson.Document
import org.slf4j.Logger


private val RESOURCE_ARG_IDS = listOf(
	"tasks",
	"nodes",
	"memory_per_task",
	"walltime",
	"gres",
	"account",
	"queue"
)

private fun renames(legacyPrefix: String, prefix: String): Map<String,String> =
	RESOURCE_ARG_IDS.associate { "$legacyPrefix$it" to "$prefix$it" }

private val RELION_FROM_SPLIT = renames("slurm_", "slurm_relion_") +
	mapOf("relion_refine_computation_j" to "slurm_relion_j")

private val RELION_FROM_MERGE = renames("slurm_merge_", "slurm_relion_")

// Warp/M has no Slurm account arg of its own; its jobs use slurm_account
private val WARP_FROM_SPLIT = renames("slurm_", "slurm_warp_") - "slurm_account"

/**
 * Relion and Warp/M blocks used to borrow the Split or Merge resource args, whichever
 * shaped the sbatch reservation for that block. Both now have their own Resources
 * section, so saved values need to move to the new argument ids.
 */
private val RENAMES_BY_CONFIG_ID = mapOf(
	"spr_relion_refine" to RELION_FROM_SPLIT,
	"tomo_relion_refine" to RELION_FROM_SPLIT,
	"tomo_initial_refine_relion" to RELION_FROM_SPLIT,
	"spr_initial_refine_relion" to RELION_FROM_MERGE,
	"spr_class_refine" to RELION_FROM_MERGE,
	"spr_relion_extract" to RELION_FROM_MERGE,
	"spr_class_select" to RELION_FROM_MERGE,
	"spr_helix_inimodel2d" to RELION_FROM_MERGE,
	"tomo_mcore_refine" to WARP_FROM_SPLIT
)

private const val ARGS_VALUES = "values"

private fun String.argId(): String =
	substringBefore(" = ").trim()

/** Rewrites the arg ids of an `ArgValuesToml`, or returns null when nothing changed. */
internal fun renameArgValues(values: String, renames: Map<String,String>): String? {

	val lines = values.lines()
	val presentArgIds = lines
		.map { it.argId() }
		.toSet()

	var changed = false
	val renamed = lines.map { line ->
		val argId = line.argId()
		// a value already under the new id wins, so the migration can run twice safely
		val newArgId = renames[argId]
			?.takeIf { it !in presentArgIds }
			?: return@map line
		changed = true
		newArgId + line.substring(argId.length)
	}

	return if (changed) {
		renamed.joinToString("\n")
	} else {
		null
	}
}

fun migrationRelionWarpResources(database: DatabaseConnection, log: Logger) {

	val jobs = database.db.getCollection("jobs")

	val updatesByJobId = jobs
		.find(Filters.`in`("configId", RENAMES_BY_CONFIG_ID.keys))
		.useCursor { cursor ->
			cursor
				.mapNotNull f@{ doc ->
					val renames = RENAMES_BY_CONFIG_ID[doc.getString("configId")]
						?: return@f null
					val updates = listOf("finishedArgs", "nextArgs")
						.mapNotNull { key ->
							val values = doc.getDocument(key)?.getString(ARGS_VALUES)
								?: return@mapNotNull null
							renameArgValues(values, renames)
								?.let { Updates.set("$key.$ARGS_VALUES", it) }
						}
					if (updates.isEmpty()) {
						return@f null
					}
					doc.getObjectId("_id") to updates
				}
				.toList()
		}

	for ((jobId, updates) in updatesByJobId) {
		jobs.updateOne(
			Filters.eq("_id", jobId),
			Updates.combine(updates)
		)
	}

	log.info("Migrated Relion/Warp resource arguments for ${updatesByJobId.size} jobs successfully.")
}
