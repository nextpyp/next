package edu.duke.bartesaghi.micromon.transfers

import com.mongodb.client.model.Filters
import com.mongodb.client.model.Indexes
import com.mongodb.client.model.ReplaceOptions
import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.auth.allowedPathOrThrow
import edu.duke.bartesaghi.micromon.Config
import edu.duke.bartesaghi.micromon.LinkTree
import edu.duke.bartesaghi.micromon.User
import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.jobs.BlockNotes
import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.jobs.TomographyPickingJob
import edu.duke.bartesaghi.micromon.linux.userprocessor.Response.Stat
import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.deleteAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.deleteDirRecursivelyAs
import kotlinx.coroutines.delay
import edu.duke.bartesaghi.micromon.linux.userprocessor.readStringAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.statAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeStringAs
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.toObjectIdEqFilterOrNone
import edu.duke.bartesaghi.micromon.mongo.toObjectIdEqFilterOrThrow
import edu.duke.bartesaghi.micromon.mongo.useCursor
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.pyp.Pyp
import edu.duke.bartesaghi.micromon.pyp.TomoPickMethod
import edu.duke.bartesaghi.micromon.pyp.toArgValues
import edu.duke.bartesaghi.micromon.pyp.tomoPickMethod
import edu.duke.bartesaghi.micromon.services.ClusterJobResultType
import edu.duke.bartesaghi.micromon.services.ClonedJob
import edu.duke.bartesaghi.micromon.services.ParticlesList
import edu.duke.bartesaghi.micromon.services.ProjectCloneRequest
import edu.duke.bartesaghi.micromon.services.ProjectCloneResult
import edu.duke.bartesaghi.micromon.services.ProjectExportPreview
import edu.duke.bartesaghi.micromon.services.ProjectExportRequest
import edu.duke.bartesaghi.micromon.services.ProjectImportPreview
import edu.duke.bartesaghi.micromon.services.ProjectImportRequest
import edu.duke.bartesaghi.micromon.services.ProjectImportResult
import edu.duke.bartesaghi.micromon.services.ProjectTransferData
import edu.duke.bartesaghi.micromon.services.ProjectTransferKind
import edu.duke.bartesaghi.micromon.services.ProjectTransferMode
import edu.duke.bartesaghi.micromon.services.ProjectTransferProgress
import edu.duke.bartesaghi.micromon.services.ProjectTransferStatus
import edu.duke.bartesaghi.micromon.services.TomographyPickingArgs
import edu.duke.bartesaghi.micromon.services.TransferBlockPreview
import edu.duke.bartesaghi.micromon.slowIOs
import edu.duke.bartesaghi.micromon.toObjectIdOrThrow
import edu.duke.bartesaghi.micromon.toStringId
import io.kvision.remote.ServiceException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.bson.Document
import org.bson.types.ObjectId
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.div


/**
 * One export, import, or in-instance clone.
 *
 * Metadata is written by the website. The bulk file copy is a cluster job
 * running as the project's OS user; [ended] finishes the transfer when it stops.
 */
class ProjectTransfer(
	val id: String,
	val kind: ProjectTransferKind,
	val userId: String,
	val projectId: String,
	var status: ProjectTransferStatus,
	val created: Long,
	var progress: ProjectTransferProgress,
	val trackedJobIds: List<String>,
	val label: String,
	var clusterJobId: String?,
	var bundlePath: String?,
	var error: String?,
	val osUsername: String?,
	var progressPath: String?,
	var workDir: String?,
	var finish: TransferFinish
) {

	val ownerId: String get() = OWNER_PREFIX + id

	fun isActive(): Boolean =
		status.isActive()

	fun toData() = ProjectTransferData(
		transferId = id,
		kind = kind,
		userId = userId,
		projectId = projectId,
		status = status,
		created = created,
		progress = progress,
		jobIds = trackedJobIds,
		label = label,
		clusterJobId = clusterJobId,
		bundlePath = bundlePath,
		error = error
	)

	/**
	 * @return false when a newer terminal status is already stored. A progress poll
	 * often still holds Preparing/Running after the user has canceled, and replacing
	 * the document would turn that cancel into a failure.
	 */
	fun save(): Boolean {
		val kept = collection.find(id.toObjectIdEqFilterOrThrow("_id"))
			.useCursor { it.firstOrNull() }
		if (clusterJobId.isNullOrBlank()) {
			val existingId = kept?.getString("clusterJobId")
			if (!existingId.isNullOrBlank()) {
				clusterJobId = existingId
			}
		}
		val stored = kept?.getString("status")?.let { name ->
			runCatching { ProjectTransferStatus.valueOf(name) }.getOrNull()
		}
		if (stored != null && stored != status && !stored.isActive()) {
			return false
		}
		collection.replaceOne(
			id.toObjectIdEqFilterOrThrow("_id"),
			toDoc(),
			ReplaceOptions().upsert(true)
		)
		return true
	}

	private fun toDoc() = Document().apply {
		this["_id"] = id.toObjectIdOrThrow()
		this["kind"] = kind.name
		this["userId"] = userId
		this["projectId"] = projectId
		this["status"] = status.name
		this["created"] = created
		this["progress"] = json.encodeToString(progress)
		this["trackedJobIds"] = trackedJobIds
		this["label"] = label
		this["clusterJobId"] = clusterJobId
		this["bundlePath"] = bundlePath
		this["error"] = error
		this["osUsername"] = osUsername
		this["progressPath"] = progressPath
		this["workDir"] = workDir
		this["finish"] = json.encodeToString(finish)
	}

	companion object : ClusterJob.OwnerListener {

		const val OWNER_PREFIX = "xfer:"
		override val id = "project-transfer"

		private val collection get() = Database.instance.db.getCollection("projectTransfers")
		private val gates = ConcurrentHashMap<String, Mutex>()
		private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

		private fun mutex(transferId: String) = gates.getOrPut(transferId) { Mutex() }

		fun init() {
			ClusterJob.ownerListeners.add(this)
			collection.createIndex(Indexes.ascending("userId", "projectId"))
			collection.createIndex(Indexes.ascending("status"))
			for (transfer in listActive()) {
				Backend.instance.scope.launch {
					try {
						transfer.recoverAfterRestart()
					} catch (t: Throwable) {
						Backend.log.error("Could not recover transfer ${transfer.id} after restart", t)
					}
				}
			}
		}

		fun get(transferId: String): ProjectTransfer? =
			collection.find(transferId.toObjectIdEqFilterOrNone("_id"))
				.useCursor { it.firstOrNull() }
				?.let { fromDoc(it) }

		fun listForProject(userId: String, projectId: String): List<ProjectTransfer> =
			collection.find(Filters.and(Filters.eq("userId", userId), Filters.eq("projectId", projectId)))
				.useCursor { it.map { doc -> fromDoc(doc) }.toList() }
				.sortedByDescending { it.created }

		fun listActive(): List<ProjectTransfer> =
			collection.find(Filters.`in`(
				"status",
				listOf(ProjectTransferStatus.Preparing.name, ProjectTransferStatus.Running.name)
			)).useCursor { it.map { doc -> fromDoc(doc) }.toList() }

		private fun fromDoc(doc: Document) = ProjectTransfer(
			id = doc.getObjectId("_id").toStringId(),
			kind = ProjectTransferKind.valueOf(doc.getString("kind")),
			userId = doc.getString("userId"),
			projectId = doc.getString("projectId"),
			status = ProjectTransferStatus.valueOf(doc.getString("status")),
			created = doc.getLong("created") ?: 0L,
			progress = doc.getString("progress")?.let { json.decodeFromString(it) } ?: ProjectTransferProgress(),
			trackedJobIds = doc.getList("trackedJobIds", String::class.java) ?: emptyList(),
			label = doc.getString("label") ?: "Transfer",
			clusterJobId = doc.getString("clusterJobId"),
			bundlePath = doc.getString("bundlePath"),
			error = doc.getString("error"),
			osUsername = doc.getString("osUsername"),
			progressPath = doc.getString("progressPath"),
			workDir = doc.getString("workDir"),
			finish = doc.getString("finish")?.let { json.decodeFromString(it) } ?: TransferFinish()
		)

		private fun insert(transfer: ProjectTransfer) {
			collection.insertOne(transfer.toDoc())
		}

		override suspend fun ended(ownerId: String, resultType: ClusterJobResultType) {
			if (!ownerId.startsWith(OWNER_PREFIX)) {
				return
			}
			val transfer = get(ownerId.removePrefix(OWNER_PREFIX)) ?: return
			when (resultType) {
				ClusterJobResultType.Success -> transfer.succeed()
				ClusterJobResultType.Failure -> transfer.fail(transfer.error ?: "The file copy failed. Open the cluster log for the reason.")
				ClusterJobResultType.Canceled -> transfer.fail("The file copy was canceled.", ProjectTransferStatus.Canceled)
			}
		}

		suspend fun previewExport(userId: String, projectId: String, jobIds: List<String>): ProjectExportPreview {
			val project = Project.getOrThrow(userId, projectId)
			val jobs = loadJobs(userId, projectId)
			val selected = selectJobs(jobs, jobIds)
			val selectedIds = selected.map { it.jobId() }.toSet()
			val upstream = jobs.filter { job ->
				job.jobId() !in selectedIds && job.jobId() in selected.flatMap { it.inputJobIds() }
			}
			val warnings = ArrayList<String>()
			if (upstream.isNotEmpty()) {
				warnings.add("Some blocks read from blocks that are not in this export. Those inputs are dropped unless you add the upstream blocks.")
			}
			if (selected.any { "\"sessionId\"" in it.toJson() }) {
				warnings.add("Session Data blocks keep their session id. The session itself is not exported.")
			}
			return ProjectExportPreview(
				blocks = selected.map { it.toPreview() },
				upstream = upstream.map { it.toPreview() },
				externalRefs = externalRefs(selected, project.dir.toString()),
				warnings = warnings
			)
		}

		suspend fun startExport(request: ProjectExportRequest): ProjectTransfer {
			val project = Project.getOrThrow(request.userId, request.projectId)
			val selected = selectJobs(loadJobs(request.userId, request.projectId), request.jobIds)
			val rootName = bundleRootName(request.name)
			val dest = Paths.get(request.destDir)
			val bundleDir = dest / rootName
			val tarPath = if (request.packTar) dest / "$rootName.tbz" else null
			ensureAbsent(bundleDir, project.osUsername)
			if (tarPath != null) ensureAbsent(tarPath, project.osUsername)

			val transfer = newTransfer(
				kind = ProjectTransferKind.Export,
				project = project,
				trackedJobIds = selected.map { it.jobId() },
				label = "Export ${project.name}",
				bundlePath = (tarPath ?: bundleDir).toString(),
				workDir = (dest / ".$rootName.staging").toString()
			)
			transfer.finish = TransferFinish(deletePaths = listOfNotNull(bundleDir.toString(), tarPath?.toString()))
			insert(transfer)
			// Return before the metadata dump and the file copy. Both can outlive
			// the HTTP request; progress and failures arrive on the websocket.
			transfer.runLater {
				TransferWebsiteQueue.run(transfer) {
					bundleDir.createDirsIfNeededAs(project.osUsername)
					writeBundleDatabase(bundleDir, project, selected, request, rootName, transfer)
					if (get(transfer.id)?.isActive() != true) {
						transfer.removeExportArtifacts()
						return@run
					}
					val planJobs = selected.mapNotNull { job ->
						val src = project.dir / job.dirName()
						if (!src.isDirectory(project.osUsername)) return@mapNotNull null
						BundlePlanJob(src.toString(), (bundleDir / "files" / job.dirName()).toString(), job.dirName(), job.dirName())
					}
					markTracked(transfer)
					val plan = BundlePlan(
						mode = BundleManifest.mode(request.mode),
						jobs = planJobs,
						light = if (request.mode == ProjectTransferMode.Light) LightRules() else null,
						bundleDir = bundleDir.toString(),
						tarPath = tarPath?.toString(),
						tarRoot = rootName,
						removeAfterTar = if (request.packTar) bundleDir.toString() else null
					)
					if (planJobs.isEmpty()) transfer.succeed() else {
						TransferLauncher.launch(transfer, plan, project.osUsername, request.userId, request.slurmValues)
					}
				}
			}
			return transfer
		}

		suspend fun previewImport(path: String, osUsername: String?): ProjectImportPreview {
			val manifest = BundleIO.readManifest(Paths.get(path), osUsername)
			if (manifest.format > BundleManifest.FORMAT) {
				throw ServiceException("This bundle was written by a newer nextPYP (format ${manifest.format}).")
			}
			val unknown = manifest.blocks.map { it.configId }.distinct().filter { NodeConfigs[it] == null }
			val warnings = manifest.warnings.toMutableList()
			if (unknown.isNotEmpty()) {
				warnings.add("This instance has no block type for: ${unknown.joinToString(", ")}")
			}
			return ProjectImportPreview(
				bundleName = manifest.bundleRoot,
				sourceProjectName = manifest.project.name,
				mode = manifest.mode,
				blocks = manifest.blocks.map { TransferBlockPreview(it.jobId, it.configId, it.name, it.jobNumber, it.dirName) },
				unknownBlockTypes = unknown,
				externalRefs = manifest.externalRefs,
				warnings = warnings
			)
		}

		suspend fun startImport(user: User, request: ProjectImportRequest): ProjectImportResult {
			val manifest = BundleIO.readManifest(Paths.get(request.sourcePath), user.osUsername)
			if (manifest.format > BundleManifest.FORMAT) {
				throw ServiceException("This bundle was written by a newer nextPYP (format ${manifest.format}).")
			}
			val unknown = manifest.blocks.map { it.configId }.distinct().filter { NodeConfigs[it] == null }
			if (unknown.isNotEmpty()) {
				throw ServiceException("Cannot import. Unknown block types: ${unknown.joinToString(", ")}")
			}
			val sources = manifest.jobDocuments.map { Document.parse(it) }
			if (sources.isEmpty()) {
				throw ServiceException("This bundle has no blocks.")
			}
			val createdProject = request.targetProjectId.isNullOrBlank()
			val project = if (createdProject) {
				val name = request.newProjectName?.trim().orEmpty().ifEmpty {
					throw ServiceException("Choose a name for the new project.")
				}
				val projectPath = request.projectPath?.trim()?.takeIf { it.isNotEmpty() }
				projectPath?.allowedPathOrThrow(user)
				createProject(user, name, projectPath)
			} else {
				Project.getOrThrow(request.targetUserId ?: user.id, request.targetProjectId!!)
			}
			Database.instance.projects.update(project.userId, project.projectId, Updates.set("importing", true))

			val sourcePath = Paths.get(request.sourcePath)
			val isTar = request.sourcePath.isBundleArchive()
			val work = project.dir / ".transfer-${ObjectId().toStringId()}"
			val extractedRoot = if (isTar) work / "extract" / manifest.bundleRoot else sourcePath
			val prepared = prepareCopies(
				sources = sources,
				project = project,
				copyFiles = true,
				attachJobId = request.attachJobId,
				attachDataId = request.attachDataId,
				oldDirs = manifest.blocks.associate { it.jobId to it.sourceDir },
				oldProjectDir = manifest.project.dir
			)
			Database.instance.jobs.insertNumbered(project.userId, project.projectId, prepared.docs)
			val newJobs = realizeJobs(project, prepared.newIds)
			val transfer = newTransfer(
				kind = ProjectTransferKind.Import,
				project = project,
				trackedJobIds = prepared.newIds,
				label = "Import ${manifest.project.name}",
				bundlePath = sourcePath.toString(),
				workDir = work.toString()
			)
			transfer.finish = TransferFinish(
				dbDir = (extractedRoot / "db").toString(),
				includeLogs = manifest.includeLogs,
				jobIds = prepared.idMap,
				pathRewrites = prepared.pathRewrites,
				dirRenames = prepared.dirRenames,
				trackedJobIds = prepared.newIds,
				attachJobId = request.attachJobId,
				attachDataId = request.attachDataId,
				createdProject = createdProject,
				projectJson = (extractedRoot / "db" / "project.json").toString()
			)
			insert(transfer)
			markTracked(transfer)
			newJobs.forEach { it.transferId = transfer.id }
			val jobs = try {
				newJobs.map { it.data().serialize() }
			} catch (t: Throwable) {
				transfer.fail(userMessage(t))
				throw ServiceException(userMessage(t))
			}
			transfer.runLater {
				val plan = BundlePlan(
					mode = manifest.mode,
					jobs = manifest.blocks.mapNotNull { block ->
						val newId = prepared.idMap[block.jobId] ?: return@mapNotNull null
						BundlePlanJob(
							src = (extractedRoot / "files" / block.dirName).toString(),
							dst = (project.dir / "${block.configId}-$newId").toString(),
							oldDirName = block.dirName,
							newDirName = "${block.configId}-$newId"
						)
					},
					pathRewrites = prepared.pathRewrites,
					renames = prepared.dirRenames,
					light = if (manifest.mode == "light") LightRules() else null,
					extractTar = if (isTar) sourcePath.toString() else null,
					extractDir = if (isTar) (work / "extract").toString() else null
				)
				if (plan.jobs.isEmpty()) transfer.succeed() else {
					TransferLauncher.launch(transfer, plan, project.osUsername, user.id, request.slurmValues)
				}
			}
			return ProjectImportResult(
				transfer = transfer.toData(),
				project = Project.getOrThrow(project.userId, project.projectId).toData(user),
				jobs = jobs
			)
		}

		suspend fun startClone(request: ProjectCloneRequest): ProjectCloneResult = expose {
			val project = Project.getOrThrow(request.userId, request.projectId)
			val selected = selectJobs(loadJobs(request.userId, request.projectId), request.jobIds)
			// Upstream blocks that stay in this project keep their links. Clearing
			// them makes data() throw ("no input configured") and the copy never
			// reaches the progress bar.
			val prepared = prepareCopies(
				sources = selected,
				project = project,
				copyFiles = request.copyFiles,
				attachJobId = null,
				attachDataId = null,
				oldDirs = selected.associate { it.jobId() to (project.dir / it.dirName()).toString() },
				oldProjectDir = project.dir.toString(),
				preserveExternalInputs = true
			)
			Database.instance.jobs.insertNumbered(project.userId, project.projectId, prepared.docs)
			val newJobs = realizeJobs(project, prepared.newIds)
			val pairs = selected.zip(newJobs)
			if (!request.copyFiles) {
				for ((source, created) in pairs) {
					Job.fromId(source.jobId())?.let { BlockNotes.copy(it, created) }
				}
				return@expose ProjectCloneResult(null, pairs.map { (source, created) ->
					ClonedJob(source.jobId(), created.data().serialize())
				})
			}
			val ctx = Remap.Context(
				jobIds = prepared.idMap,
				pathRewrites = prepared.pathRewrites.map { it.old to it.new },
				dirRenames = prepared.dirRenames.map { it.old to it.new }
			)
			val transfer = newTransfer(
				kind = ProjectTransferKind.Clone,
				project = project,
				trackedJobIds = prepared.newIds,
				label = "Copy ${selected.size} block" + if (selected.size == 1) "" else "s",
				bundlePath = null,
				workDir = (project.dir / ".transfer-${ObjectId().toStringId()}").toString()
			)
			transfer.finish = TransferFinish(
				jobIds = prepared.idMap,
				pathRewrites = prepared.pathRewrites,
				dirRenames = prepared.dirRenames,
				trackedJobIds = prepared.newIds
			)
			insert(transfer)
			markTracked(transfer)
			newJobs.forEach { it.transferId = transfer.id }
			val copied = try {
				pairs.map { (source, created) ->
					ClonedJob(source.jobId(), created.data().serialize())
				}
			} catch (t: Throwable) {
				transfer.fail(userMessage(t))
				throw ServiceException(userMessage(t))
			}
			transfer.runLater {
				TransferWebsiteQueue.run(transfer) {
					val names = JobScopedCollections.names(false)
					var done = 0L
					val total = (prepared.idMap.size.toLong() * names.size).coerceAtLeast(1)
					for ((old, _) in prepared.idMap) {
						if (get(transfer.id)?.isActive() != true) return@run
						for (name in names) {
							slowIOs {
								JobScopedCollections.copyCollection(name, old, ctx) {
									get(transfer.id)?.isActive() == true
								}
							}
							if (get(transfer.id)?.isActive() != true) return@run
							done++
							transfer.progress = transfer.progress.copy(
								phase = "metadata",
								docsDone = done,
								docsTotal = total,
								message = "Copying block records"
							)
							if (!transfer.save()) return@run
							ProjectTransferEvents.fire(transfer.toData())
						}
					}
					if (get(transfer.id)?.isActive() != true) return@run
					if (request.copyParticlesToManual) {
						newJobs.forEach { makePickedParticlesManual(it) }
					}
					transfer.refreshTrackedJobs()
					val planJobs = pairs.mapNotNull { (source, created) ->
						val src = project.dir / source.dirName()
						if (!src.isDirectory(project.osUsername)) return@mapNotNull null
						BundlePlanJob(
							src.toString(),
							created.dir.toString(),
							source.dirName(),
							"${created.baseConfig.id}-${created.idOrThrow}"
						)
					}
					val plan = BundlePlan(
						mode = "full",
						jobs = planJobs,
						pathRewrites = prepared.pathRewrites,
						renames = prepared.dirRenames
					)
					if (planJobs.isEmpty()) transfer.succeed() else {
						TransferLauncher.launch(transfer, plan, project.osUsername, request.userId, request.slurmValues)
					}
				}
			}
			ProjectCloneResult(transfer.toData(), copied)
		}

		suspend fun cancel(transferId: String): ProjectTransferData {
			val transfer = get(transferId) ?: throw ServiceException("Transfer not found")
			when {
				!transfer.isActive() -> Unit
				// The copy already finished. Stop must not delete that export.
				transfer.copyAlreadyFinished() -> transfer.succeed()
				else -> transfer.cancel()
			}
			val saved = get(transferId) ?: transfer
			val data = saved.toData()
			ProjectTransferEvents.fire(data)
			return data
		}

		private suspend fun <T> expose(block: suspend () -> T): T =
			try {
				block()
			} catch (t: ServiceException) {
				throw t
			} catch (t: Throwable) {
				Backend.log.error("Transfer request failed", t)
				throw ServiceException(userMessage(t))
			}
	}

	private suspend fun succeed() {
		// Wait for the website queue before taking the transfer lock. Stop has to
		// be able to mark this canceled while another transfer still holds the slot.
		if (kind == ProjectTransferKind.Import) {
			try {
				val admitted = TransferWebsiteQueue.run(this) {
					val current = get(id) ?: return@run
					if (!current.isActive()) return@run
					current.progress = current.progress.copy(
						phase = "database",
						message = "Importing block records"
					)
					if (!current.save()) return@run
					ProjectTransferEvents.fire(current.toData())
					current.importDatabase()
				}
				if (!admitted) return
			} catch (t: Throwable) {
				Backend.log.error("Transfer $id failed while importing records", t)
				fail(userMessage(t))
				return
			}
		}
		mutex(id).withLock {
			val current = get(id) ?: return
			if (!current.isActive()) return
			try {
				if (current.kind == ProjectTransferKind.Import) {
					current.importRepresentativeImages()
				}
				if (current.kind == ProjectTransferKind.Clone) {
					current.copyRepresentativeImageKeys()
				}
				current.clearTracked()
				current.setImporting(false)
				current.status = ProjectTransferStatus.Finished
				current.progress = current.progress.copy(phase = "done", message = "Finished")
				current.error = null
				if (!current.save()) return
			} catch (t: Throwable) {
				Backend.log.error("Transfer $id failed while finishing", t)
				val failed = get(id) ?: return
				if (!failed.isActive() && failed.status != ProjectTransferStatus.Finished) return
				failed.status = ProjectTransferStatus.Failed
				failed.error = userMessage(t)
				failed.clearTracked()
				failed.setImporting(false)
				if (!failed.save()) return
				ProjectTransferEvents.fire(failed.toData())
				return
			}
			val saved = get(id) ?: return
			ProjectTransferEvents.fire(saved.toData())
			try {
				saved.refreshTrackedJobs()
			} catch (t: Throwable) {
				Backend.log.warn("Could not refresh blocks after transfer $id", t)
			}
			saved.removeScratch()
		}
	}

	private suspend fun fail(message: String, asStatus: ProjectTransferStatus = ProjectTransferStatus.Failed) {
		mutex(id).withLock {
			val current = get(id) ?: return
			if (!current.isActive()) return
			current.status = asStatus
			current.error = message
			val phase = if (asStatus == ProjectTransferStatus.Canceled) "canceled" else "failed"
			current.progress = current.progress.copy(phase = phase, message = message)
			current.clearTracked()
			current.setImporting(false)
			if (!current.save()) return
			ProjectTransferEvents.fire(current.toData())
			current.refreshTrackedJobs()
		}
	}

	private fun runLater(block: suspend () -> Unit) {
		val transfer = this
		Backend.instance.scope.launch {
			try {
				block()
			} catch (t: Throwable) {
				val current = get(transfer.id)
				if (current == null || !current.isActive()) {
					// Stopping an export deletes the bundle while this dump is still
					// writing it. That missing file is the cancel, not a new failure.
					Backend.log.info("Transfer ${transfer.id} stopped (${current?.status}) while working", t)
					if (transfer.kind == ProjectTransferKind.Export) {
						transfer.removeExportArtifacts()
					}
					return@launch
				}
				Backend.log.error("Transfer ${transfer.id} failed", t)
				transfer.fail(userMessage(t))
			}
		}
	}

	private suspend fun refreshTrackedJobs() {
		for (jobId in trackedJobIds) {
			val job = Job.fromId(jobId) ?: continue
			val data = try {
				job.data()
			} catch (t: Throwable) {
				Backend.log.warn("Could not refresh block $jobId after transfer $id", t)
				continue
			}
			Backend.instance.projectEventListeners.getAll(userId, projectId)
				.forEach { it.onJobUpdate(data) }
		}
	}

	/**
	 * The file copy has already produced its result, even if this record still
	 * says it is running. Stop uses this so it does not delete a finished export.
	 */
	internal suspend fun copyAlreadyFinished(): Boolean {
		if (readProgressPhase() == "done") {
			return true
		}
		if (kind == ProjectTransferKind.Export && finishedArchiveExists()) {
			return true
		}
		return clusterOutcome() == ClusterJobResultType.Success
	}

	private fun clusterOutcome(): ClusterJobResultType? {
		val jobId = clusterJobId?.takeIf { it.isNotBlank() }
			?: ClusterJob.getByOwner(ownerId).firstOrNull()?.id
		if (jobId.isNullOrBlank()) {
			return null
		}
		val log = ClusterJob.getLog(jobId) ?: return null
		if (!log.isTerminal()) {
			return null
		}
		return log.result?.type ?: log.resultTypeFromHistory()
	}

	private suspend fun readProgressPhase(): String? {
		val path = progressPath?.takeIf { it.isNotBlank() } ?: return null
		val text = try {
			Paths.get(path).readStringAs(osUsername)
		} catch (_: Throwable) {
			return null
		}
		return try {
			json.decodeFromString<ToolProgressPhase>(text).phase
		} catch (_: Throwable) {
			null
		}
	}

	private suspend fun finishedArchiveExists(): Boolean {
		for (raw in finish.deletePaths) {
			val name = Paths.get(raw).fileName?.toString() ?: continue
			if (!name.endsWith(".tbz") && !name.endsWith(".tar.bz2") && !name.endsWith(".tar")) {
				continue
			}
			if (Paths.get(raw).statAs(osUsername) is Stat.File) {
				return true
			}
		}
		return false
	}

	private suspend fun cancel() {
		val data = mutex(id).withLock {
			val current = get(id) ?: return
			if (!current.isActive()) return
			current.status = ProjectTransferStatus.Canceled
			current.error = "Canceled"
			current.progress = current.progress.copy(phase = "canceled", message = "Canceled")
			current.clearTracked()
			current.setImporting(false)
			if (!current.save()) return
			current.toData()
		}
		// Tell the page immediately. Cleanup can take a while, and the dying
		// copy must not be what the user sees next.
		ProjectTransferEvents.fire(data)
		Pyp.cancel(ownerId)
		when (kind) {
			ProjectTransferKind.Export -> removeExportArtifacts()
			ProjectTransferKind.Import -> if (finish.createdProject) {
				Project[userId, projectId]?.delete()
			} else {
				deleteTrackedJobs()
			}
			ProjectTransferKind.Clone -> deleteTrackedJobs()
		}
	}

	private suspend fun importDatabase() {
		val dbDir = finish.dbDir?.let { Paths.get(it) } ?: return
		val ctx = finish.context()
		for (name in JobScopedCollections.names(finish.includeLogs)) {
			for (oldId in finish.jobIds.keys) {
				val text = try {
					(dbDir / name / "$oldId.jsonl").readStringAs(osUsername)
				} catch (_: Throwable) {
					continue
				}
				val docs = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.map { Document.parse(it) }.toList()
				if (docs.isNotEmpty()) {
					JobScopedCollections.insertRewritten(name, docs, ctx)
				}
			}
		}
	}

	private suspend fun importRepresentativeImages() {
		val path = finish.projectJson?.let { Paths.get(it) } ?: return
		val text = try {
			path.readStringAs(osUsername)
		} catch (_: Throwable) {
			return
		}
		val rep = Document.parse(text).get("repImages") as? Document ?: return
		Database.instance.projects.update(
			userId, projectId,
			Updates.set("repImages", Remap.rewriteDocument(rep, finish.context()))
		)
	}

	private fun copyRepresentativeImageKeys() {
		val rep = Database.instance.projects.get(userId, projectId)?.get("repImages") as? Document ?: return
		var changed = false
		for (value in rep.values) {
			val typeDoc = value as? Document ?: continue
			for ((old, new) in finish.jobIds) {
				val existing = typeDoc.get(old) as? Document ?: continue
				if (typeDoc.get(new) == null) {
					typeDoc[new] = Document(existing)
					changed = true
				}
			}
		}
		if (changed) {
			Database.instance.projects.update(userId, projectId, Updates.set("repImages", rep))
		}
	}

	private fun clearTracked() {
		for (jobId in trackedJobIds) {
			Database.instance.jobs.update(jobId, Updates.set("transferId", null))
		}
	}

	private suspend fun deleteTrackedJobs() {
		for (jobId in trackedJobIds) {
			try {
				Job.fromId(jobId)?.delete()
			} catch (t: Throwable) {
				Backend.log.warn("Failed to remove block $jobId from canceled transfer $id", t)
			}
		}
	}

	private fun setImporting(value: Boolean) {
		Database.instance.projects.update(userId, projectId, Updates.set("importing", value))
	}

	/**
	 * Export writes the bundle, a packed `.tbz`, its manifest sidecar, a `.partial`
	 * archive, and a hidden staging directory. Stop has to remove all of them, and
	 * only after the copy process has actually exited, or that process creates the
	 * files again behind the delete.
	 */
	/**
	 * The website process died mid-transfer. A cluster copy that is still running
	 * is left to finish. Anything else will never complete, so its partial files
	 * are removed instead of kept.
	 */
	private suspend fun recoverAfterRestart() {
		val job = clusterJobId?.let { ClusterJob.get(it) }
			?: ClusterJob.getByOwner(ownerId).firstOrNull()
		if (job != null) {
			if (clusterJobId.isNullOrBlank()) {
				clusterJobId = job.id
				save()
			}
			val log = job.id?.let { ClusterJob.getLog(it) }
			if (log != null && log.isTerminal()) {
				val result = log.result?.type ?: log.resultTypeFromHistory()
				ended(ownerId, result)
				if (result != ClusterJobResultType.Success) {
					discardPartialWork()
				}
				return
			}
			TransferLauncher.watch(id)
			return
		}
		if (copyAlreadyFinished()) {
			succeed()
			return
		}
		abandonInterrupted()
	}

	private suspend fun abandonInterrupted() {
		mutex(id).withLock {
			val current = get(id) ?: return
			if (!current.isActive()) return
			val message = "The website restarted before this transfer finished."
			current.status = ProjectTransferStatus.Failed
			current.error = message
			current.progress = current.progress.copy(phase = "failed", message = message)
			current.clearTracked()
			current.setImporting(false)
			if (!current.save()) return
			ProjectTransferEvents.fire(current.toData())
		}
		discardPartialWork()
	}

	private suspend fun discardPartialWork() {
		when (kind) {
			ProjectTransferKind.Export -> removeExportArtifacts()
			ProjectTransferKind.Import -> {
				if (finish.createdProject) {
					Project[userId, projectId]?.delete()
				} else {
					deleteTrackedJobs()
				}
				workDir?.let { deleteExportPath(Paths.get(it)) }
			}
			ProjectTransferKind.Clone -> {
				deleteTrackedJobs()
				workDir?.let { deleteExportPath(Paths.get(it)) }
			}
		}
	}

	/**
	 * The staging directory (and an import or copy's `.transfer-` directory) only
	 * holds the script, plan, and progress file. The export itself is the bundle
	 * or the `.tbz`, so this leaves those in place.
	 */
	private suspend fun removeScratch() {
		val dir = workDir?.takeIf { it.isNotBlank() }
		if (dir != null) {
			try {
				deleteExportPath(Paths.get(dir))
			} catch (t: Throwable) {
				Backend.log.warn("Could not remove scratch $dir after transfer $id", t)
			}
		}
		if (kind != ProjectTransferKind.Export) {
			return
		}
		for (raw in finish.deletePaths) {
			val name = Paths.get(raw).fileName?.toString() ?: continue
			if (!name.endsWith(".tbz") && !name.endsWith(".tar.bz2") && !name.endsWith(".tar")) {
				continue
			}
			try {
				deleteExportPath(Paths.get("$raw.partial"))
			} catch (t: Throwable) {
				Backend.log.warn("Could not remove $raw.partial after transfer $id", t)
			}
		}
	}

	private suspend fun removeExportArtifacts() {
		val jobId = clusterJobId
		if (jobId != null) {
			for (attempt in 1..30) {
				val log = ClusterJob.getLog(jobId) ?: break
				if (log.isTerminal()) break
				delay(500)
			}
		}
		for (path in exportArtifactPaths()) {
			try {
				deleteExportPath(path)
			} catch (t: Throwable) {
				Backend.log.warn("Could not remove $path after stopping export $id", t)
			}
		}
	}

	private fun exportArtifactPaths(): List<Path> {
		val paths = LinkedHashSet<Path>()
		for (raw in finish.deletePaths) {
			val path = Paths.get(raw)
			paths.add(path)
			val name = path.fileName?.toString() ?: continue
			if (name.endsWith(".tbz") || name.endsWith(".tar.bz2") || name.endsWith(".tar")) {
				paths.add(Paths.get("$raw.partial"))
				paths.add(Paths.get("$raw.manifest.json"))
			}
		}
		workDir?.let { paths.add(Paths.get(it)) }
		return paths.toList()
	}

	private suspend fun deleteExportPath(path: Path) {
		when (path.statAs(osUsername)) {
			Stat.NotFound -> Unit
			Stat.Dir -> path.deleteDirRecursivelyAs(osUsername)
			is Stat.File -> path.deleteAs(osUsername)
			else -> Unit
		}
	}
}


@Serializable
private data class ToolProgressPhase(
	val phase: String = ""
)

@Serializable
data class TransferFinish(
	val dbDir: String? = null,
	val includeLogs: Boolean = false,
	val jobIds: Map<String, String> = emptyMap(),
	val pathRewrites: List<PathRewrite> = emptyList(),
	val dirRenames: List<PathRewrite> = emptyList(),
	val trackedJobIds: List<String> = emptyList(),
	val attachJobId: String? = null,
	val attachDataId: String? = null,
	val createdProject: Boolean = false,
	val projectJson: String? = null,
	val deletePaths: List<String> = emptyList()
) {
	fun context() = Remap.Context(
		jobIds = jobIds,
		pathRewrites = pathRewrites.map { it.old to it.new },
		dirRenames = dirRenames.map { it.old to it.new }
	)
}


private class PreparedCopies(
	val docs: List<Document>,
	val newIds: List<String>,
	val idMap: Map<String, String>,
	val pathRewrites: List<PathRewrite>,
	val dirRenames: List<PathRewrite>
)


private fun newTransfer(
	kind: ProjectTransferKind,
	project: Project,
	trackedJobIds: List<String>,
	label: String,
	bundlePath: String?,
	workDir: String
) = ProjectTransfer(
	id = ObjectId().toStringId(),
	kind = kind,
	userId = project.userId,
	projectId = project.projectId,
	status = ProjectTransferStatus.Preparing,
	created = System.currentTimeMillis(),
	progress = ProjectTransferProgress(phase = "preparing"),
	trackedJobIds = trackedJobIds,
	label = label,
	clusterJobId = null,
	bundlePath = bundlePath,
	error = null,
	osUsername = project.osUsername,
	progressPath = null,
	workDir = workDir,
	finish = TransferFinish()
)


private fun ProjectTransferStatus.isActive(): Boolean =
	this == ProjectTransferStatus.Preparing || this == ProjectTransferStatus.Running

private fun loadJobs(userId: String, projectId: String): List<Document> =
	Database.instance.jobs.getAllInProject(userId, projectId) { cursor ->
		cursor.map { Document(it) }.toList()
	}.sortedBy { it.getInteger("jobNumber") ?: 0 }


private fun selectJobs(jobs: List<Document>, jobIds: List<String>): List<Document> {
	if (jobIds.isEmpty()) {
		if (jobs.isEmpty()) throw ServiceException("This project has no blocks.")
		return jobs
	}
	val wanted = jobIds.toSet()
	val found = jobs.filter { it.jobId() in wanted }
	if (found.size != wanted.size) {
		throw ServiceException("Some selected blocks are not in this project.")
	}
	return found
}


private suspend fun writeBundleDatabase(
	bundleDir: Path,
	project: Project,
	selected: List<Document>,
	request: ProjectExportRequest,
	rootName: String,
	transfer: ProjectTransfer
) {
	val os = project.osUsername
	val db = bundleDir / "db"
	db.createDirsIfNeededAs(os)
	val projectDoc = Document(Database.instance.projects.get(project.userId, project.projectId)!!)
	projectDoc.remove("readerUserIds")
	projectDoc.remove("running")
	(db / "project.json").writeStringAs(os, projectDoc.toJson())
	val jobsDir = db / "jobs"
	jobsDir.createDirsIfNeededAs(os)
	val jobJson = ArrayList<String>()
	val names = JobScopedCollections.names(request.includeLogs)
	var done = 0L
	val total = selected.size.toLong() * (1 + names.size)
	for (job in selected) {
		if (ProjectTransfer.get(transfer.id)?.isActive() != true) return
		val copy = Document(job)
		copy.remove("transferId")
		val text = copy.toJson()
		jobJson.add(text)
		try {
			(jobsDir / "${job.jobId()}.json").writeStringAs(os, text)
			done++
			for (name in names) {
				val rows = JobScopedCollections.find(name, job.jobId())
				if (rows.isNotEmpty()) {
					val dir = db / name
					dir.createDirsIfNeededAs(os)
					(dir / "${job.jobId()}.jsonl").writeStringAs(os, rows.joinToString("\n") { it.toJson() } + "\n")
				}
				done++
			}
		} catch (t: Throwable) {
			if (ProjectTransfer.get(transfer.id)?.isActive() != true) return
			throw t
		}
		transfer.progress = transfer.progress.copy(phase = "metadata", docsDone = done, docsTotal = total, message = "Saving block records")
		if (!transfer.save()) return
		ProjectTransferEvents.fire(transfer.toData())
	}
	val manifest = BundleManifest(
		created = System.currentTimeMillis(),
		bundleRoot = rootName,
		sourceInstance = Config.instance.web.webhost,
		mode = BundleManifest.mode(request.mode),
		includeLogs = request.includeLogs,
		project = BundleProject(project.name, project.projectId, project.userId, project.dir.toString()),
		blocks = selected.map { job ->
			BundleBlock(
				jobId = job.jobId(),
				configId = job.getString("configId"),
				jobNumber = job.getInteger("jobNumber"),
				name = job.getString("name") ?: job.getString("configId"),
				dirName = job.dirName(),
				sourceDir = (project.dir / job.dirName()).toString(),
				inputs = job.inputs()
			)
		},
		externalRefs = externalRefs(selected, project.dir.toString()),
		warnings = emptyList(),
		jobDocuments = jobJson
	)
	val manifestText = manifest.toJson()
	(bundleDir / BundleManifest.FILE).writeStringAs(os, manifestText)
	if (request.packTar) {
		val archiveName = "$rootName.tbz"
		Paths.get(request.destDir).resolve("$archiveName.manifest.json").writeStringAs(os, manifestText)
	}
}


private fun userMessage(t: Throwable): String {
	val raw = generateSequence(t) { it.cause }
		.mapNotNull { it.message?.takeIf { message -> message.isNotBlank() } }
		.firstOrNull()
		?: return "Transfer failed"
	// NoSuchFileException's message is only the path. That is what a canceled
	// export sees when its bundle is deleted mid-write, and it is a poor toast.
	val pathOnly = raw.startsWith("/") && !raw.contains(" ")
	if (!pathOnly) {
		return raw
	}
	val name = raw.substringAfterLast('/')
	return "The transfer stopped while writing $name."
}


private fun prepareCopies(
	sources: List<Document>,
	project: Project,
	copyFiles: Boolean,
	attachJobId: String?,
	attachDataId: String?,
	oldDirs: Map<String, String>,
	oldProjectDir: String,
	preserveExternalInputs: Boolean = false
): PreparedCopies {
	val newObjectIds = sources.map { ObjectId() }
	val idMap = sources.map { it.jobId() }.zip(newObjectIds.map { it.toStringId() }).toMap()
	val pathRewrites = ArrayList<PathRewrite>()
	val dirRenames = ArrayList<PathRewrite>()
	for ((oldId, newId) in idMap) {
		val configId = sources.first { it.jobId() == oldId }.getString("configId")
		val oldDir = oldDirs[oldId]
		if (!oldDir.isNullOrEmpty()) {
			pathRewrites.add(PathRewrite(oldDir, (project.dir / "$configId-$newId").toString()))
		}
		dirRenames.add(PathRewrite("$configId-$oldId", "$configId-$newId"))
	}
	if (oldProjectDir.isNotEmpty() && oldProjectDir != project.dir.toString()) {
		pathRewrites.add(PathRewrite(oldProjectDir, project.dir.toString()))
	}
	pathRewrites.sortByDescending { it.old.length }
	val ctx = Remap.Context(
		jobIds = idMap,
		pathRewrites = pathRewrites.map { it.old to it.new },
		dirRenames = dirRenames.map { it.old to it.new }
	)
	val attach = if (!attachJobId.isNullOrBlank() && !attachDataId.isNullOrBlank()) {
		Remap.Attach(null, attachJobId, attachDataId)
	} else {
		null
	}
	val docs = sources.zip(newObjectIds).map { (source, newId) ->
		val copy = Document(source)
		copy.remove("_id")
		copy.remove("transferId")
		val rewritten = Remap.rewriteDocument(copy, ctx)
		rewritten["_id"] = newId
		rewritten["userId"] = project.userId
		rewritten["projectId"] = project.projectId
		if (!copyFiles) {
			demoteToUnrun(rewritten)
		}
		if (!preserveExternalInputs) {
			Remap.clearMissingInputs(rewritten, ctx, attach)
		}
		rewritten
	}
	return PreparedCopies(docs, idMap.values.toList(), idMap, pathRewrites, dirRenames)
}


private suspend fun realizeJobs(project: Project, newIds: List<String>): List<Job> {
	val jobs = newIds.map { Job.fromIdOrThrow(it) }
	for (job in jobs) {
		job.createFolder()
		if (job.baseConfig.hasFiles) {
			LinkTree.jobCreated(project, job)
		}
	}
	return jobs
}


private fun markTracked(transfer: ProjectTransfer) {
	for (jobId in transfer.trackedJobIds) {
		Database.instance.jobs.update(jobId, Updates.set("transferId", transfer.id))
	}
}


private suspend fun createProject(user: User, name: String, path: String? = null): Project {
	if (path != null && Paths.get(path).statAs(user.osUsername) != Stat.NotFound) {
		throw ServiceException("The selected folder already exists. Please choose a different location or folder name.")
	}
	// the same per-user limit as Create Project (ProjectsService.create): an import into a new project is a new project
	Config.instance.web.maxProjectsPerUser?.let { limit ->
		if (Database.instance.projects.countOwnedBy(user.id) >= limit) {
			throw ServiceException("Can't create new project, limit of $limit reached")
		}
	}
	val project = Database.instance.transaction {
		val projectId = Project.makeId(name)
		if (Database.instance.projects.exists(user.id, projectId)) {
			throw ServiceException("A project with that name already exists")
		}
		val number = Database.instance.projects.getAllOwnedBy(user.id) { docs ->
			(docs.maxOfOrNull { it.getInteger("projectNumber") ?: 0 } ?: 0) + 1
		}
		Project(
			userId = user.id,
			osUsername = user.osUsername,
			projectId = projectId,
			projectNumber = number,
			name = name,
			created = Instant.now(),
			path = path
		)
	}
	project.create()
	return project
}


private suspend fun ensureAbsent(path: Path, osUsername: String?) {
	if (path.statAs(osUsername) != Stat.NotFound) {
		throw ServiceException("Already exists: $path")
	}
}


private suspend fun Path.isDirectory(osUsername: String?): Boolean =
	statAs(osUsername) == Stat.Dir


private fun demoteToUnrun(doc: Document) {
	val finished = doc.get("finishedArgs")
	if (doc.get("nextArgs") == null && finished is Document) {
		doc["nextArgs"] = Document(finished)
		doc.remove("finishedArgs")
	}
	doc.remove("summary")
	doc.remove("latestMicrographId")
	doc.remove("latestTiltSeriesId")
	doc["displayedParticleCount"] = null
	doc["displayedSeriesCount"] = null
	doc["stale"] = false
}


private fun makePickedParticlesManual(job: Job) {
	val picking = job as? TomographyPickingJob ?: return
	fun tweak(args: TomographyPickingArgs?): TomographyPickingArgs? {
		args ?: return null
		val values = args.values.toArgValues(Backend.instance.pypArgs)
		values.tomoPickMethod = TomoPickMethod.Manual
		return args.copy(values = values.toToml())
	}
	picking.args.finished = tweak(picking.args.finished)
	picking.args.next = tweak(picking.args.next)
	picking.update()
	val lists = Database.instance.particleLists.getAll(picking.idOrThrow)
	if (lists.size != 1) return
	val list = lists[0]
	if (list.name == ParticlesList.ManualParticles) return
	Database.instance.particleLists.delete(picking.idOrThrow, list.name)
	Database.instance.particleLists.createIfNeeded(ParticlesList.manualParticles3D(picking.idOrThrow))
	Database.instance.particles.renameAll(picking.idOrThrow, list.name, ParticlesList.ManualParticles)
}


private fun String.isBundleArchive(): Boolean {
	val name = lowercase()
	return name.endsWith(".tbz") || name.endsWith(".tar.bz2") || name.endsWith(".tar")
}


private fun bundleRootName(name: String): String {
	val clean = name.trim()
		.removeSuffix(".tar.bz2")
		.removeSuffix(".tbz")
		.removeSuffix(".tar")
		.removeSuffix(".nextpyp")
		.replace(Regex("[^A-Za-z0-9._-]+"), "-")
		.trim('-', '.')
	return (clean.ifEmpty { "project" }) + ".nextpyp"
}


private fun externalRefs(docs: List<Document>, projectDir: String): List<String> {
	val found = LinkedHashSet<String>()
	val pattern = Regex("\"(/[^\"]+)\"")
	for (doc in docs) {
		for (match in pattern.findAll(doc.toJson())) {
			val path = match.groupValues[1]
			if (path.startsWith(projectDir) || path.startsWith("/img/") || path.startsWith("/kv/")) continue
			found.add(path)
			if (found.size >= 25) return found.toList()
		}
	}
	return found.toList()
}


private fun Document.jobId(): String = getObjectId("_id").toStringId()

private fun Document.dirName(): String = "${getString("configId")}-${jobId()}"

private fun Document.inputJobIds(): List<String> =
	(get("inputs") as? Document)?.values?.mapNotNull { (it as? Document)?.getString("jobId") } ?: emptyList()

private fun Document.inputs(): List<BundleInput> {
	val inputs = get("inputs") as? Document ?: return emptyList()
	return inputs.entries.mapNotNull { (id, value) ->
		val doc = value as? Document ?: return@mapNotNull null
		val jobId = doc.getString("jobId") ?: return@mapNotNull null
		val dataId = doc.getString("dataId") ?: return@mapNotNull null
		BundleInput(id, jobId, dataId)
	}
}

private fun Document.toPreview() = TransferBlockPreview(
	jobId(),
	getString("configId") ?: "",
	getString("name") ?: getString("configId") ?: "",
	getInteger("jobNumber"),
	dirName()
)
