package edu.duke.bartesaghi.micromon.transfers

import com.mongodb.client.MongoCollection
import com.mongodb.client.model.Filters
import com.mongodb.client.model.ReplaceOptions
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.useCursor
import org.bson.Document
import org.bson.types.ObjectId
import java.util.regex.Pattern


/**
 * Every Mongo collection whose documents belong to one block.
 *
 * Documents are found by `jobId`, `ownerId`, an `_id` equal to the job id,
 * or an `_id` that starts with `jobId/`. Copying rewrites those ids so the
 * rows belong to the new block. This is the generic form of the per-type
 * `copyAll` helpers used by tomography picking.
 */
object JobScopedCollections {

	const val PYP_LOG = "pypLog"

	val names: List<String> = listOf(
		"parameters",
		"micrographs",
		"micrographs-avgrot",
		"preprocessing-filters",
		"tiltSeries",
		"tiltSeries-avgrot",
		"tiltSeries-driftmetadata",
		"reconstructions",
		"refinements",
		"refinementBundles",
		"twoDClasses",
		"particles",
		"particleLists",
		"tiltExclusions",
		"tomoDrgnConvergence",
		PYP_LOG
	)

	fun names(includeLogs: Boolean): List<String> =
		if (includeLogs) names else names.filter { it != PYP_LOG }

	fun find(collectionName: String, jobId: String): List<Document> =
		collection(collectionName)
			.find(filter(jobId))
			.useCursor { it.map { doc -> Document(doc) }.toList() }

	fun copy(
		srcJobId: String,
		dstJobId: String,
		ctx: Remap.Context,
		includeLogs: Boolean = false,
		keepGoing: () -> Boolean = { true }
	) {
		check(dstJobId.isNotEmpty())
		for (name in names(includeLogs)) {
			if (!keepGoing()) return
			copyCollection(name, srcJobId, ctx, keepGoing)
		}
	}

	/**
	 * Stream one collection. An unchanged `_id` is dropped so the copy cannot
	 * replace the source row; ids that were rewritten (they contain the old job
	 * id) are inserted under the new id.
	 */
	fun copyCollection(
		collectionName: String,
		srcJobId: String,
		ctx: Remap.Context,
		keepGoing: () -> Boolean = { true }
	) {
		val collection = collection(collectionName)
		collection.find(filter(srcJobId)).useCursor { seq ->
			var seen = 0
			for (doc in seq) {
				if (seen % 500 == 0 && !keepGoing()) return@useCursor
				seen++
				insertOne(collection, doc, ctx)
			}
		}
	}

	fun insertRewritten(collectionName: String, docs: List<Document>, ctx: Remap.Context) {
		val collection = collection(collectionName)
		for (doc in docs) {
			insertOne(collection, doc, ctx)
		}
	}

	private fun insertOne(collection: MongoCollection<Document>, doc: Document, ctx: Remap.Context) {
		val originalId = doc.get("_id")
		val rewritten = Remap.rewriteDocument(doc, ctx)
		val id = rewritten.get("_id")
		// ObjectIds are server-assigned. Reusing one would overwrite the source
		// row. A string id that rewrite did not change would do the same.
		if (id == null || id is ObjectId || id == originalId) {
			rewritten.remove("_id")
			collection.insertOne(rewritten)
		} else {
			collection.replaceOne(
				Filters.eq("_id", id),
				rewritten,
				ReplaceOptions().upsert(true)
			)
		}
	}

	private fun collection(name: String) =
		Database.instance.db.getCollection(name)

	private fun filter(jobId: String) =
		Filters.or(
			Filters.eq("jobId", jobId),
			Filters.eq("ownerId", jobId),
			Filters.eq("_id", jobId),
			Filters.regex("_id", "^" + Pattern.quote(jobId) + "/")
		)
}
