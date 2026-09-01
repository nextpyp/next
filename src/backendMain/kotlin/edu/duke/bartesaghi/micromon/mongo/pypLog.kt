package edu.duke.bartesaghi.micromon.mongo

import com.mongodb.client.MongoDatabase
import com.mongodb.client.model.Filters
import com.mongodb.client.model.IndexOptions
import com.mongodb.client.model.Projections
import org.bson.Document
import java.util.Date
import java.util.concurrent.TimeUnit


class PypLog(db: MongoDatabase) {

	companion object {
		/**
		 * Live-stream copies older than this are dropped. Finished jobs still have their
		 * cluster `.log` files, which the log panel loads once the job has ended.
		 */
		private const val EXPIRE_AFTER_DAYS = 90L
	}

	private val collection = db.getCollection("pypLog")

	init {
		// create indices to speed up common but slow operations
		// don't worry though, mongo will only actually create the index if it doesn't already exist
		collection.createIndex(Document().apply {
			this["jobId"] = 1
		})
		// so reading one array element's history doesn't scan the whole job's log
		collection.createIndex(Document().apply {
			this["jobId"] = 1
			this["arrayId"] = 1
		})
		collection.createIndex(
			Document().apply { this["created"] = 1 },
			IndexOptions().expireAfter(EXPIRE_AFTER_DAYS, TimeUnit.DAYS)
		)
	}

	fun deleteAll(jobId: String) {
		collection.deleteMany(Filters.eq("jobId", jobId))
	}

	fun add(jobId: String, doccer: Document.() -> Unit) {
		collection.insertOne(
			Document().apply {
				set("jobId", jobId)
				set("created", Date())
				doccer()
			}
		)
	}

	fun <R> getAll(jobId: String, block: (Sequence<Document>) -> R): R =
		collection.find(Filters.eq("jobId", jobId)).useCursor {
			block(it)
		}

	fun msgsContaining(jobId: String, needle: String): List<String> =
		collection.find(
			Filters.and(
				Filters.eq("jobId", jobId),
				Filters.regex("msg", needle)
			)
		)
			.projection(Projections.include("msg"))
			.useCursor { cursor ->
				cursor.mapNotNull { it.getString("msg") }.toList()
			}

	/**
	 * Reads the log of one array element.
	 *
	 * [alsoUntagged] additionally returns records with no `arrayId` at all, which is what every record
	 * written before elements were tagged looks like. Since only element 1 was ever able to log back
	 * then, folding those into element 1 is what keeps an older job's log where it has always been,
	 * rather than making it disappear from every element.
	 */
	fun <R> getElement(jobId: String, arrayId: Int, alsoUntagged: Boolean, block: (Sequence<Document>) -> R): R {
		val element =
			if (alsoUntagged) {
				Filters.or(
					Filters.eq("arrayId", arrayId),
					Filters.exists("arrayId", false),
				)
			} else {
				Filters.eq("arrayId", arrayId)
			}
		return collection.find(Filters.and(Filters.eq("jobId", jobId), element)).useCursor {
			block(it)
		}
	}

	suspend fun <R> getAllAsync(jobId: String, block: suspend (Sequence<Document>) -> R): R =
		collection.find(Filters.eq("jobId", jobId)).useCursor {
			block(it)
		}

	suspend fun <R> getElementAsync(
		jobId: String,
		arrayId: Int,
		alsoUntagged: Boolean,
		block: suspend (Sequence<Document>) -> R
	): R {
		val element =
			if (alsoUntagged) {
				Filters.or(
					Filters.eq("arrayId", arrayId),
					Filters.exists("arrayId", false),
				)
			} else {
				Filters.eq("arrayId", arrayId)
			}
		return collection.find(Filters.and(Filters.eq("jobId", jobId), element)).useCursor {
			block(it)
		}
	}
}
