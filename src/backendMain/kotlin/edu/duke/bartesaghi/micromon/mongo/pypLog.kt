package edu.duke.bartesaghi.micromon.mongo

import com.mongodb.client.MongoDatabase
import com.mongodb.client.model.Filters
import org.bson.Document


class PypLog(db: MongoDatabase) {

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
	}

	fun add(jobId: String, doccer: Document.() -> Unit) {
		collection.insertOne(
			Document().apply {
				set("jobId", jobId)
				doccer()
			}
		)
	}

	fun <R> getAll(jobId: String, block: (Sequence<Document>) -> R): R =
		collection.find(Filters.eq("jobId", jobId)).useCursor {
			block(it)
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
}
