package edu.duke.bartesaghi.micromon.mongo.migrations

import com.mongodb.client.model.Filters
import com.mongodb.client.model.Projections
import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.DatabaseConnection
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.mongo.useCursor
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.toStringId
import org.bson.Document
import org.bson.types.ObjectId
import org.slf4j.Logger


private const val INPUTS = "inputs"

/**
 * A diagram link lives on the downstream job as `inputs.<inPortId> = { jobId, dataId }`,
 * where `dataId` names an output port on the upstream block. Removing an output port from a
 * [edu.duke.bartesaghi.micromon.nodes.NodeConfig] therefore orphans every saved link that
 * referenced it, and the port can't be recovered.
 *
 * Clear those entries so the database stops describing connections that can no longer exist.
 */
fun migrationStaleJobInputs(database: DatabaseConnection, log: Logger) {

	val jobs = database.db.getCollection("jobs")

	class JobInfo(val objectId: ObjectId, val configId: String?, val inputs: Document?)

	val allJobs = jobs
		.find()
		.projection(Projections.include("configId", INPUTS))
		.useCursor { cursor ->
			cursor
				.map { doc ->
					JobInfo(
						doc.getObjectId("_id"),
						doc.getString("configId"),
						doc.getDocument(INPUTS)
					)
				}
				.toList()
		}

	val configIdsByJobId = allJobs.associate { it.objectId.toStringId() to it.configId }

	val updatesByObjectId = allJobs.mapNotNull f@{ job ->

		val inputs = job.inputs
			?: return@f null

		val stale = inputs.keys.mapNotNull s@{ inPortId ->

			val input = inputs.getDocument(inPortId)
				?: return@s null
			val upstreamJobId = input.getString("jobId")
				?: return@s null
			val dataId = input.getString("dataId")
				?: return@s null

			// leave links alone when the upstream job or its block type can't be resolved:
			// only a definitively missing output port is safe to clear
			val upstreamConfigId = configIdsByJobId[upstreamJobId]
				?: return@s null
			val upstreamConfig = NodeConfigs[upstreamConfigId]
				?: return@s null

			if (upstreamConfig.findOutput(dataId) != null) {
				return@s null
			}

			Triple(inPortId, upstreamJobId, dataId)
		}

		if (stale.isEmpty()) {
			return@f null
		}

		for ((inPortId, upstreamJobId, dataId) in stale) {
			log.info(
				"Clearing stale input '$inPortId' on job ${job.objectId.toStringId()} (${job.configId}):" +
					" upstream job $upstreamJobId has no output '$dataId'"
			)
		}

		job.objectId to stale.map { (inPortId, _, _) -> Updates.unset("$INPUTS.$inPortId") }
	}

	for ((objectId, updates) in updatesByObjectId) {
		jobs.updateOne(
			Filters.eq("_id", objectId),
			Updates.combine(updates)
		)
	}

	log.info("Cleared stale inputs on ${updatesByObjectId.size} jobs successfully.")
}
