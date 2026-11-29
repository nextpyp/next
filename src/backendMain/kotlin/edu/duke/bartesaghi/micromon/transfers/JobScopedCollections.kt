package edu.duke.bartesaghi.micromon.transfers

import com.mongodb.client.FindIterable
import com.mongodb.client.MongoCollection
import com.mongodb.client.model.Filters
import com.mongodb.client.model.ReplaceOptions
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.useCursor
import org.bson.Document
import org.bson.conversions.Bson
import org.bson.types.ObjectId


/**
 * Every Mongo collection whose documents belong to one block.
 *
 * Documents are found by `jobId`, `ownerId`, an `_id` equal to the job id,
 * or an `_id` that starts with `jobId/`. Copying rewrites those ids so the
 * rows belong to the new block. This is the generic form of the per-type
 * `copyAll` helpers used by tomography picking.
 *
 * Each collection is read with index-backed queries only (see [queries]).
 * One `$or` over `jobId`, `ownerId` and `_id` cannot use an index, because no
 * collection has an index on both fields, so it read the whole collection
 * once for every block.
 */
object JobScopedCollections {

	const val PYP_LOG = "pypLog"

	/**
	 * The field that holds the block's id in each collection, and that the
	 * collection has an index on (created in `mongo/metadb.kt`, `particles.kt`
	 * and `pypLog.kt`). Null where the block is only named by the `_id`.
	 */
	private val blockFields: Map<String, String?> = linkedMapOf(
		"parameters" to null,
		"micrographs" to "jobId",
		"micrographs-avgrot" to "ownerId",
		"preprocessing-filters" to "jobId",
		"tiltSeries" to "jobId",
		"tiltSeries-avgrot" to "ownerId",
		"tiltSeries-driftmetadata" to "ownerId",
		"reconstructions" to "jobId",
		"refinements" to "jobId",
		"refinementBundles" to "jobId",
		"twoDClasses" to "ownerId",
		"particles" to "ownerId",
		"particleLists" to "ownerId",
		"tiltExclusions" to null,
		"tomoDrgnConvergence" to "jobId",
		PYP_LOG to "jobId"
	)

	val names: List<String> = blockFields.keys.toList()

	fun names(includeLogs: Boolean): List<String> =
		if (includeLogs) names else names.filter { it != PYP_LOG }

	fun find(collectionName: String, jobId: String): List<Document> =
		queries(collectionName, jobId).flatMap { query ->
			query.useCursor { it.map { doc -> Document(doc) }.toList() }
		}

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
		var seen = 0
		for (query in queries(collectionName, srcJobId)) {
			val finished = query.useCursor { seq ->
				for (doc in seq) {
					if (seen % 500 == 0 && !keepGoing()) return@useCursor false
					seen++
					insertOne(collection, doc, ctx)
				}
				true
			}
			if (!finished) return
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

	/**
	 * The queries that together return every document of one block, each
	 * document once. Every query is answered from an index:
	 *
	 * 1. the documents whose block field is the job id, in the order of that
	 *    field's index, which is the order they were written in;
	 * 2. the documents whose `_id` is the job id or starts with `jobId/`,
	 *    without those the first query returned. This finds the documents
	 *    that have no block field.
	 *
	 * The hints keep MongoDB from choosing another plan, and they keep the order
	 * of the results: several collections also have a compound index that starts
	 * with the same field, and that index would return the documents in another
	 * order (pipeline logs are imported in the order read). Do not drop them.
	 * The indexes they name are created when the website starts.
	 */
	private fun queries(collectionName: String, jobId: String): List<FindIterable<Document>> {
		val collection = collection(collectionName)
		if (collectionName !in blockFields) {
			// not a collection this object knows: no index is known, match everything
			return listOf(collection.find(Filters.or(
				Filters.eq("jobId", jobId),
				Filters.eq("ownerId", jobId),
				byId(jobId)
			)))
		}
		val field = blockFields[collectionName]
			?: return listOf(collection.find(byId(jobId)).hint(Document("_id", 1)))
		return listOf(
			collection.find(Filters.eq(field, jobId)).hint(Document(field, 1)),
			collection.find(Filters.and(byId(jobId), Filters.ne(field, jobId))).hint(Document("_id", 1))
		)
	}

	/**
	 * `_id` equal to the job id, or starting with `jobId/`. The prefix is a
	 * range, which is a plain scan of the `_id` index: strings compare byte
	 * by byte and `0` is the character after `/`, so the strings from
	 * `jobId/` up to `jobId0` are those that start with `jobId/`.
	 */
	private fun byId(jobId: String): Bson =
		Filters.or(
			Filters.eq("_id", jobId),
			Filters.and(
				Filters.gte("_id", "$jobId/"),
				Filters.lt("_id", "${jobId}0")
			)
		)
}
