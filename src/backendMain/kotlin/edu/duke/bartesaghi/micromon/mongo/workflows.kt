package edu.duke.bartesaghi.micromon.mongo

import com.mongodb.client.MongoDatabase
import com.mongodb.client.model.Filters
import com.mongodb.client.model.ReplaceOptions
import com.mongodb.client.model.UpdateOptions
import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.nodes.Workflow
import edu.duke.bartesaghi.micromon.services.ProjectPermission
import edu.duke.bartesaghi.micromon.workflows.UserWorkflow
import io.kvision.remote.ServiceException
import org.bson.Document
import org.bson.conversions.Bson


class UserWorkflows(db: MongoDatabase) {

	private val collection = db.getCollection("userWorkflows")

	init {
		collection.createIndex(Document().apply {
			this["userId"] = 1
		})
	}

	companion object {

		fun id(userId: String, workflowId: String): String =
			"$userId/$workflowId"
	}

	fun filter(userId: String, workflowId: String) =
		Filters.eq("_id", id(userId, workflowId))

	fun get(userId: String, workflowId: String): Document? =
		collection.find(filter(userId, workflowId)).firstOrNull()

	fun getWorkflow(userId: String, workflowId: String): UserWorkflow? =
		get(userId, workflowId)?.let { UserWorkflow(it) }

	fun getWorkflowOrThrow(userId: String, workflowId: String): UserWorkflow =
		getWorkflow(userId, workflowId)
			?: throw NoSuchElementException("no workflow with userId=$userId and workflowId=$workflowId")

	fun <R> getAllOwnedBy(userId: String, block: (Sequence<Document>) -> R): R =
		collection.find(Filters.eq("userId", userId)).useCursor(block)

	fun <R> getAllReadableBy(userId: String, block: (Sequence<Document>) -> R): R =
		Database.instance.workflowReaders.get(userId)
			.asSequence()
			.mapNotNull { collection.find(Filters.eq("_id", it)).firstOrNull() }
			.let { block(it) }

	fun create(userId: String, workflowId: String, doccer: Document.() -> Unit) {
		collection.replaceOne(
			filter(userId, workflowId),
			Document().apply {
				set("userId", userId)
				set("workflowId", workflowId)
				doccer()
			},
			ReplaceOptions().upsert(true)
		)
	}

	fun update(userId: String, workflowId: String, vararg updates: Bson) {
		collection.updateOne(
			filter(userId, workflowId),
			Updates.combine(updates.toList())
		)
	}

	fun delete(userId: String, workflowId: String) {
		collection.deleteOne(filter(userId, workflowId))
	}
}


class WorkflowReaders(db: MongoDatabase) {

	private val collection = db.getCollection("workflowReaders")

	private fun filter(userId: String) =
		Filters.eq("_id", userId)

	fun get(readerUserId: String): Set<String> =
		collection.find(filter(readerUserId))
			.firstOrNull()
			?.keys
			?.map { it.fromMongoSafeKey() }
			?.toSet()
			?: emptySet()

	fun set(readerUserId: String, ownerUserId: String, workflowId: String) {
		collection.updateOne(
			filter(readerUserId),
			Updates.set(UserWorkflows.id(ownerUserId, workflowId).toMongoSafeKey(), true),
			UpdateOptions().upsert(true)
		)
	}

	fun unset(readerUserId: String, ownerUserId: String, workflowId: String) {
		collection.updateOne(
			filter(readerUserId),
			Updates.unset(UserWorkflows.id(ownerUserId, workflowId).toMongoSafeKey())
		)
	}
}


fun User.authUserWorkflowOrThrow(permission: ProjectPermission, userId: String, workflowId: String): UserWorkflow {

	val workflow = Database.instance.userWorkflows.getWorkflow(userId, workflowId)
		?: throw ServiceException("workflow not found")

	return if (permission in permissions(workflow)) {
		workflow
	} else {
		throw AuthException("access to workflow denied")
			.withInternal("$permission requested by user $id to workflow $userId/$workflowId")
	}
}

fun User?.permissions(workflow: UserWorkflow): Set<ProjectPermission> =
	when {
		this == null -> emptySet()
		isAdmin -> setOf(ProjectPermission.Read, ProjectPermission.Write)
		id == workflow.userId -> setOf(ProjectPermission.Read, ProjectPermission.Write)
		id in workflow.readerUserIds -> setOf(ProjectPermission.Read)
		else -> emptySet()
	}


fun Workflow.BlockInstance.toDoc(): Document =
	Document().apply {
		set("instanceId", instanceId)
		set("blockId", blockId)
		set("name", name)
		set("parentInstanceId", parentInstanceId)
		set("askArgs", askArgs)
		set("argValues", argValues)
	}

fun blockInstanceFromDoc(doc: Document): Workflow.BlockInstance =
	Workflow.BlockInstance(
		instanceId = doc.getString("instanceId"),
		blockId = doc.getString("blockId"),
		name = doc.getString("name"),
		parentInstanceId = doc.getString("parentInstanceId"),
		askArgs = doc.getListOfStrings("askArgs") ?: emptyList(),
		argValues = doc.getString("argValues") ?: ""
	)
