package edu.duke.bartesaghi.micromon.mongo

import com.mongodb.client.MongoDatabase
import com.mongodb.client.model.Aggregates
import com.mongodb.client.model.Filters
import com.mongodb.client.model.Projections
import com.mongodb.client.model.UpdateOptions
import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.cluster.logErrorPattern
import edu.duke.bartesaghi.micromon.services.ClusterJobResultType
import edu.duke.bartesaghi.micromon.toObjectIdOrNull
import edu.duke.bartesaghi.micromon.toObjectIdOrThrow
import edu.duke.bartesaghi.micromon.toStringId
import org.bson.Document
import org.bson.conversions.Bson
import java.util.NoSuchElementException


class ClusterJobs(db: MongoDatabase) {

	class Launches(db: MongoDatabase) {

		// NOTE: named "slurm___" for historical reasons
		private val collection = db.getCollection("slurmLaunch")

		init {
			// create indices to speed up common but slow operations
			// don't worry though, mongo will only actually create the index if it doesn't already exist
			collection.createIndex(Document().apply {
				this["owner"] = 1
			})
			collection.createIndex(Document().apply {
				this["name"] = 1
			})
			collection.createIndex(Document().apply {
				this["clusterName"] = 1
			})
		}

		fun clear() =
			collection.deleteMany(Document())

		fun filter(id: String) =
			id.toObjectIdEqFilterOrNone("_id")

		/**
		 * One array element's command strings, and the commands field's type.
		 *
		 * A bundle of a thousand files is one element of `commands.commands`. Projecting that element
		 * leaves the other elements on the server. [group] is null when this job's commands are not an
		 * inline grid, or when [index] is past the end.
		 */
		fun commandGroup(id: String, index: Int): Document? =
			collection.aggregate(listOf(
				Aggregates.match(filter(id)),
				Aggregates.project(Document().apply {
					this["type"] = "\$commands.type"
					this["group"] = Document("\$arrayElemAt", listOf("\$commands.commands", index))
				})
			)).firstOrNull()

		fun get(id: String, projection: Bson? = null) =
			collection.find(filter(id))
				.let { found ->
					if (projection != null) found.projection(projection) else found
				}
				.useCursor { cursor ->
					cursor.firstOrNull()
				}

		fun getMany(ids: Collection<String>, projection: Bson? = null): Map<String, Document> {
			if (ids.isEmpty()) {
				return emptyMap()
			}
			val objectIds = ids.mapNotNull { id -> id.toObjectIdOrNull() }
			if (objectIds.isEmpty()) {
				return emptyMap()
			}
			var find = collection.find(Filters.`in`("_id", objectIds))
			if (projection != null) {
				find = find.projection(projection)
			}
			return find.useCursor { cursor ->
				cursor.associateBy { it.getObjectId("_id").toStringId() }
			}
		}

		fun find(
			ownerId: String? = null,
			clusterName: String? = null,
			clusterNames: List<String>? = null,
			notClusterName: List<String>? = null
		): List<Document> {
			val predicates = mutableListOf<Bson>()
			if (ownerId != null) {
				predicates.add(Filters.eq("owner", ownerId))
			}
			if (clusterNames != null) {
				predicates.add(Filters.`in`("clusterName", clusterNames))
			} else if (clusterName != null) {
				predicates.add(Filters.eq("clusterName", clusterName))
			}
			if (notClusterName != null) {
				predicates.add(Filters.nin("clusterName", notClusterName))
			}
			val filter = Filters.and(predicates)
			return collection.find(filter).useCursor { cursor ->
				cursor.toList()
			}
		}

		fun getByOwner(ownerId: String) =
			collection.find(Filters.eq("owner", ownerId)).useCursor { cursor ->
				cursor.toList()
			}

		/** Owners are `{micromonJobId}/{runId}`; a prefix match finds every run of that job. */
		fun getByOwnerPrefix(ownerPrefix: String) =
			collection.find(Filters.regex("owner", "^$ownerPrefix")).useCursor { cursor ->
				cursor.toList()
			}

		/**
		 * Creates a new SLURM launch record and returns the id.
		 *
		 * @param id if set, uses this id for the new document instead of letting MongoDB generate one
		 */
		fun create(id: String? = null, doccer: Document.() -> Unit): String {

			val doc = Document().apply {
				if (id != null) {
					set("_id", id.toObjectIdOrThrow())
				}
				doccer()
			}

			val result = collection.insertOne(doc)

			return result.insertedId?.asObjectId()?.toStringId()
				?: id
				?: throw NoSuchElementException("inserted document had no id")
		}

		/**
		 * Appends to or overwrites part of a log document.
		 */
		fun update(id: String, vararg updates: Bson) =
			update(id, updates.toList())

		fun update(id: String, updates: List<Bson>) {
			collection.updateOne(
				filter(id),
				Updates.combine(updates)
			)
		}

		fun delete(id: String) {
			collection.deleteOne(filter(id))
		}
	}
	val launches = Launches(db)

	class Log(db: MongoDatabase) {

		// NOTE: named "slurm___" for historical reasons
		private val collection = db.getCollection("slurmLog")

		companion object {

			fun id(clusterJobId: String, arrayId: Int?): String =
				if (arrayId == null) {
					clusterJobId
				} else {
					"$clusterJobId/$arrayId"
				}

			fun parseId(id: String): Pair<String,Int?> =
				id.split("/").let { parts ->
					when (parts.size) {
						1 -> parts[0] to null
						2 -> parts[0] to (parts[1].toIntOrNull() ?: throw IllegalArgumentException("can't parse array id: ${parts[1]}"))
						else -> throw IllegalArgumentException("doesn't look like a log id: $id")
					}
				}
		}

		fun filter(clusterJobId: String, arrayId: Int? = null) =
			Filters.eq("_id", id(clusterJobId, arrayId))

		fun get(clusterJobId: String, arrayId: Int? = null) =
			collection.find(filter(clusterJobId, arrayId)).useCursor { cursor ->
				cursor.firstOrNull()
			}

		fun getMany(clusterJobIds: Collection<String>): Map<String, Document> {
			if (clusterJobIds.isEmpty()) {
				return emptyMap()
			}
			return collection.find(Filters.`in`("_id", clusterJobIds.toList())).useCursor { cursor ->
				cursor.associateBy { it.getString("_id") }
			}
		}

		fun findArrayIdsByResultType(clusterJobId: String, resultType: ClusterJobResultType): List<Int> {
			// Log ids are either in the form `<clusterJobId>` or the form `<clusterJobId>/<arrayId>`.
			// Here, we want to match all logs with an array id, so we match the `<clusterJobId>/` prefix of the id.
			// NOTE: Sadly, we didn't have the foresight to add explicit clusterJobId and arrayId fields in log documents.
			//       So to match array jobs (and not their parent jobs) with a filter, we need to use a regex filter.
			//       Normally, a general regex filter would be pretty slow on a large collection like the cluster logs,
			//       but the Mongo docs assure us if we form the regex as a case-sensitive prefix match (eg /^foo/),
			//       then the DMBS can optimize that case with the index and give pretty good query performance.
			//       See: https://www.mongodb.com/docs/manual/reference/operator/query/regex/#index-use
			val idAndType = Filters.and(
				Filters.regex("_id", "^$clusterJobId\\/"),
				Filters.eq("result.type", resultType.id),
			)
			// Only the id comes back. A bundle's combined output is many megabytes, and returning those
			// documents is what made opening this log fail.
			if (resultType == ClusterJobResultType.Failure) {
				try {
					return idsOf(Filters.and(idAndType, Filters.regex("result.out", logErrorPattern)))
				} catch (t: Throwable) {
					// The pattern match can fail on a huge output. The log must still open.
					org.slf4j.LoggerFactory.getLogger("ClusterLog")
						.warn("Could not match error text in logs of $clusterJobId", t)
				}
			}
			return idsOf(idAndType)
		}

		private fun idsOf(filter: Bson): List<Int> =
			collection.find(filter)
				.projection(Projections.include("_id"))
				.useCursor { cursor ->
					cursor
						.mapNotNull { doc ->
							val (_, arrayId) = parseId(doc.getString("_id"))
							arrayId
						}
						.toList()
				}

		fun findParentsWithoutResult(): List<Document> =
			collection.find(
				Filters.and(
					Filters.exists("result", false),
					Filters.not(Filters.regex("_id", "/"))
				)
			).projection(
				Projections.include("_id", "sbatch", "arrayProgress", "history", "submitFailure")
			).useCursor { cursor ->
				cursor.toList()
			}

		/**
		 * Creates a new log record.
		 */
		fun create(clusterJobId: String, arrayId: Int? = null, doccer: Document.() -> Unit) {
			collection.insertOne(
				Document().apply {
					set("_id", id(clusterJobId, arrayId))
					doccer()
				}
			)
		}

		/**
		 * Appends to or overwrites part of a log document.
		 */
		fun update(clusterJobId: String, arrayId: Int?, vararg updates: Bson) =
			update(clusterJobId, arrayId, updates.toList())

		fun update(clusterJobId: String, arrayId: Int? = null, updates: List<Bson>) {
			collection.updateOne(
				filter(id(clusterJobId, arrayId)),
				Updates.combine(updates),
				UpdateOptions().upsert(true)
			)
		}

		fun delete(clusterJobId: String, arrayId: Int? = null) {
			collection.deleteOne(filter(clusterJobId, arrayId))
		}
	}
	val log = Log(db)
}
