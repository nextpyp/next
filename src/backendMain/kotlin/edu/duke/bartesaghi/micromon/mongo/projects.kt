package edu.duke.bartesaghi.micromon.mongo

import com.mongodb.client.MongoDatabase
import com.mongodb.client.model.Filters
import com.mongodb.client.model.Projections
import com.mongodb.client.model.ReplaceOptions
import com.mongodb.client.model.UpdateOptions
import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.services.ProjectPermission
import edu.duke.bartesaghi.micromon.services.RunStatus
import io.kvision.remote.ServiceException
import org.bson.Document
import org.bson.conversions.Bson
import java.util.NoSuchElementException
import java.util.concurrent.ConcurrentHashMap


class Projects(db: MongoDatabase) {

	private val collection = db.getCollection("projects")

	init {
		// create indices to speed up common but slow operations
		// don't worry though, mongo will only actually create the index if it doesn't already exist
		collection.createIndex(Document().apply {
			this["userId"] = 1
		})
	}

	companion object {

		fun id(userId: String, projectId: String): String =
			"$userId/$projectId"
	}


	fun clear() =
		collection.deleteMany(Document())

	fun filter(userId: String, projectId: String) =
		Filters.eq("_id", id(userId, projectId))

	fun filterRunningOrWaiting() =
		Filters.elemMatch("running", Filters.`in`("status", RunStatus.Running.id, RunStatus.Waiting.id))

	/** gets project data, all but the running field */
	fun get(userId: String, projectId: String) =
		collection.find(filter(userId, projectId))
			// don't load the (potentially large) running list when just looking at basic project info
			.projection(Projections.exclude("running"))
			.useCursor { cursor ->
				cursor.firstOrNull()
			}

	/** gets project data, but only the running field */
	fun getWithOnlyRunning(userId: String, projectId: String) =
		collection.find(filter(userId, projectId))
			.projection(Projections.include("running"))
			.useCursor { cursor ->
				cursor.firstOrNull()
			}

	fun getProject(userId: String, projectId: String) =
		get(userId, projectId)?.let { Project(it) }

	fun getProjectOrThrow(userId: String, projectId: String) =
		getProject(userId, projectId)
			?: throw NoSuchElementException("no project with userId=$userId and projectId=$projectId")

	fun exists(userId: String, projectId: String) =
		collection.countDocuments(filter(userId, projectId)) > 0

	fun countOwnedBy(userId: String): Long =
		collection.countDocuments(Filters.eq("userId", userId))

	fun <R> getAll(block: (Sequence<Document>) -> R): R =
		collection.find().useCursor(block)

	fun <R> getAllOwnedBy(userId: String, block: (Sequence<Document>) -> R): R =
		collection.find(Filters.eq("userId", userId)).useCursor(block)

	fun <R> getAllRunningOrWaitingOwnedBy(userId: String, block: (Sequence<Document>) -> R): R =
		collection.find(
			Filters.and(
				Filters.eq("userId", userId),
				filterRunningOrWaiting()
			)
		).useCursor(block)

	fun <R> getAllRunningOrWaitingReadableBy(userId: String, block: (Sequence<Document>) -> R): R =
		Database.instance.projectReaders.get(userId)
			.asSequence()
			.mapNotNull { projectId ->
				collection.find(
					Filters.and(
						Filters.eq("_id", projectId),
						filterRunningOrWaiting()
					)
				).firstOrNull()
			}
			.let { block(it) }

	fun <R> getAllReadableBy(userId: String, block: (Sequence<Document>) -> R): R =
		Database.instance.projectReaders.get(userId)
			.asSequence()
			.mapNotNull { collection.find(Filters.eq("_id", it)).firstOrNull() }
			.let { block(it) }

	fun <R> getAllRunningOrWaiting(block: (Sequence<Document>) -> R): R =
		collection.find(filterRunningOrWaiting()).useCursor(block)

	fun create(userId: String, projectId: String, doccer: Document.() -> Unit) {
		collection.replaceOne(
			filter(userId, projectId),
			Document().apply {
				set("userId", userId)
				set("projectId", projectId)
				doccer()
			},
			ReplaceOptions().upsert(true)
		)
	}

	fun update(userId: String, projectId: String, vararg updates: Bson) {
		collection.updateOne(
			filter(userId, projectId),
			Updates.combine(updates.toList())
		)
	}

	fun delete(userId: String, projectId: String) {
		collection.deleteOne(filter(userId, projectId))
	}
}


class ProjectReaders(db: MongoDatabase) {

	private val collection = db.getCollection("projectReaders")

	private fun filter(userId: String) =
		Filters.eq("_id", userId)

	/**
	 * gets the document ids in the `projects` collection that can be read by the user
	 */
	fun get(readerUserId: String): Set<String> =
		collection.find(filter(readerUserId))
			.firstOrNull()
			?.keys
			?.map { it.fromMongoSafeKey() }
			?.toSet()
			?: emptySet()

	fun set(readerUserId: String, ownerUserId: String, projectId: String) {
		collection.updateOne(
			filter(readerUserId),
			Updates.set(Projects.id(ownerUserId, projectId).toMongoSafeKey(), true),
			UpdateOptions().upsert(true)
		)
	}

	fun unset(readerUserId: String, ownerUserId: String, projectId: String) {
		collection.updateOne(
			filter(readerUserId),
			Updates.unset(Projects.id(ownerUserId, projectId).toMongoSafeKey())
		)
	}
}


fun User.authProjectOrThrow(permission: ProjectPermission, userId: String, projectId: String): Project {

	val project = Database.instance.projects.getProject(userId, projectId)
		?: throw ServiceException("project not found")

	return if (permission in permissions(project)) {
		project
	} else {
		throw AuthException("access to project denied")
			.withInternal("$permission requested by user $id to project $userId/$projectId")
	}
}

fun User?.permissions(project: Project): Set<ProjectPermission> =
	when {
		// not logged in? you get nothing
		this == null -> emptySet()

		// admins and owners can do everything
		isAdmin -> setOf(ProjectPermission.Read, ProjectPermission.Write)

		// owners can do everything
		id == project.userId -> setOf(ProjectPermission.Read, ProjectPermission.Write)

		// readers can only read
		id in project.readerUserIds -> setOf(ProjectPermission.Read)

		else -> emptySet()
	}


class Jobs(db: MongoDatabase) {

	companion object {
		private val jobNumberLocks = ConcurrentHashMap<String, Any>()

		private fun jobNumberLock(userId: String, projectId: String): Any =
			jobNumberLocks.getOrPut("$userId/$projectId") { Any() }
	}

	private val collection = db.getCollection("jobs")

	init {
		// create indices to speed up common but slow operations
		// don't worry though, mongo will only actually create the index if it doesn't already exist
		collection.createIndex(Document().apply {
			this["projectId"] = 1
		})
		collection.createIndex(Document().apply {
			this["userId"] = 1
			this["projectId"] = 1
		})
	}

	fun filter(jobId: String) =
		Filters.eq("_id", jobId.toObjectId())

	fun filterInProject(userId: String, projectId: String) =
		Filters.and(
			Filters.eq("userId", userId),
			Filters.eq("projectId", projectId)
		)

	fun get(jobId: String) =
		collection.find(filter(jobId)).useCursor { cursor ->
			cursor.firstOrNull()
		}

	fun getMany(jobIds: Collection<String>): Map<String, Document> {
		if (jobIds.isEmpty()) {
			return emptyMap()
		}
		val objectIds = jobIds.mapNotNull { id ->
			try {
				id.toObjectId()
			} catch (_: Throwable) {
				null
			}
		}
		if (objectIds.isEmpty()) {
			return emptyMap()
		}
		return collection.find(Filters.`in`("_id", objectIds))
			.projection(Projections.include("_id", "userId", "projectId", "name"))
			.useCursor { cursor ->
				cursor.associateBy { it.getObjectId("_id").toStringId() }
			}
	}

	fun <R> getAllInProject(userId: String, projectId: String, block: (Sequence<Document>) -> R): R =
		collection.find(filterInProject(userId, projectId)).useCursor(block)

	/**
	 * Creates a new job and returns the id and number.
	 */
	fun create(userId: String, projectId: String, doccer: Document.() -> Unit): Pair<String,Int> {

		// assign the job a per-project auto-incrementing number
		synchronized(jobNumberLock(userId, projectId)) {
			// serialize creates in this project so two blocks cannot share a number;
			// other projects are not blocked

			// get an auto-incrementing number for the job
			val jobNumber = getAllInProject(userId, projectId) { docs ->
				docs
					.maxOfOrNull { it.getInteger("jobNumber") ?: 0 }
					?.let { highestJobNumber -> highestJobNumber + 1 }
					?: 1
			}

			val result = collection.insertOne(
				Document().apply {
					doccer()
					set("jobNumber", jobNumber)
				}
			)

			val jobId = result.insertedId?.asObjectId()?.value?.toStringId()
				?: throw NoSuchElementException("inserted document had no id")

			return jobId to jobNumber
		}
	}

	/**
	 * Insert prepared job documents, assigning each the next per-project job number.
	 * Each document must already have its `_id`.
	 */
	fun insertNumbered(userId: String, projectId: String, docs: List<Document>) {
		if (docs.isEmpty()) {
			return
		}
		synchronized(jobNumberLock(userId, projectId)) {
			var jobNumber = getAllInProject(userId, projectId) { cursor ->
				cursor.maxOfOrNull { it.getInteger("jobNumber") ?: 0 } ?: 0
			}
			for (doc in docs) {
				jobNumber += 1
				doc["jobNumber"] = jobNumber
				doc["userId"] = userId
				doc["projectId"] = projectId
				collection.insertOne(doc)
			}
		}
	}

	fun update(jobId: String, vararg updates: Bson) =
		update(jobId, updates.toList())

	fun update(jobId: String, updates: List<Bson>) {
		collection.updateOne(
			filter(jobId),
			Updates.combine(updates)
		)
	}

	fun delete(jobId: String) {
		collection.deleteOne(filter(jobId))
	}

	fun deleteAllInProject(userId: String, projectId: String) {
		collection.deleteMany(filterInProject(userId, projectId))
	}
}

fun User.authJobOrThrow(permission: ProjectPermission, jobId: String): Job {
	val job = Job.fromIdOrThrow(jobId)
	authProjectOrThrow(permission, job.userId, job.projectId)
	return job
}
