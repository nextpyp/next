package edu.duke.bartesaghi.micromon.services

import com.mongodb.client.model.Updates
import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.allowedPathOrThrow
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.cluster.capResourcesFor
import edu.duke.bartesaghi.micromon.cluster.Cluster
import edu.duke.bartesaghi.micromon.cluster.slurm.checkedSlurmLogin
import edu.duke.bartesaghi.micromon.jobs.BlockNotes
import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.jobs.JobDataLoadContext
import edu.duke.bartesaghi.micromon.jobs.JobRunner
import edu.duke.bartesaghi.micromon.jobs.WipeTrash
import edu.duke.bartesaghi.micromon.transfers.ProjectTransfer
import edu.duke.bartesaghi.micromon.jobs.jobInfo
import edu.duke.bartesaghi.micromon.linux.DU
import edu.duke.bartesaghi.micromon.linux.userprocessor.Response.Stat
import edu.duke.bartesaghi.micromon.linux.userprocessor.statAs
import edu.duke.bartesaghi.micromon.mongo.*
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.nodes.WorkflowData
import edu.duke.bartesaghi.micromon.nodes.WorkflowEditPreview
import edu.duke.bartesaghi.micromon.nodes.WorkflowExportPreview
import edu.duke.bartesaghi.micromon.nodes.WorkflowExportRequest
import edu.duke.bartesaghi.micromon.nodes.WorkflowSource
import edu.duke.bartesaghi.micromon.nodes.WorkflowType
import edu.duke.bartesaghi.micromon.nodes.WorkflowUpdateMetaRequest
import edu.duke.bartesaghi.micromon.nodes.WorkflowUpdateRequest
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Workflows
import edu.duke.bartesaghi.micromon.workflows.UserWorkflow
import io.ktor.application.ApplicationCall
import io.kvision.remote.ServiceException
import kotlinx.coroutines.launch
import org.bson.Document
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import kotlin.io.path.div


actual class ProjectsService : IProjectsService {

	@Inject
	lateinit var call: ApplicationCall

	override suspend fun list(userId: String): List<ProjectData> = sanitizeExceptions {

		// authenticate the user
		val user = call.authOrThrow()
		val listedUserId = user.listedUserId(userId)

		val projects =
			if (user.isAdmin && listedUserId == user.id) {

				// admins listing their own projects always get all projects instead
				Database.instance.projects.getAll { docs ->
					docs
						.map { Project(it).toData(user) }
						.toList()
				}

			} else {
				// get the projects owned by the target user
				val ownedProjects = Database.instance.projects.getAllOwnedBy(listedUserId) { docs ->
					docs
						.map { Project(it).toData(user) }
						.toList()
				}

				// and any projects they can read too
				val readableProjects = Database.instance.projects.getAllReadableBy(listedUserId) { docs ->
					docs
						.map { Project(it).toData(user) }
						.toList()
				}

				// then mix them together
				ownedProjects + readableProjects
			}

		// sort in reverse-chronological order
		return projects.sortedByDescending { it.created }
	}

	override suspend fun create(name: String, path: String?, slurmLogin: String?): ProjectData = sanitizeExceptions {

		// authenticate the user
		val user = call.authOrThrow()
		user.notDemoOrThrow()

		// validate custom path if provided
		path?.let { it.allowedPathOrThrow(user) }

		// ensure the folder doesn't already exist
		path?.let { p ->
			val pathObj = java.nio.file.Paths.get(p)
			if (pathObj.exists()) {
				throw ServiceException("The selected folder already exists. Please choose a different location or folder name.")
			}
		}

		// check project limits, if any
		Config.instance.web.maxProjectsPerUser
			?.let { limit ->
				if (Database.instance.projects.countOwnedBy(user.id) >= limit) {
					throw ServiceException("Can't create new project, limit of $limit reached")
				}
			}

		val project = Database.instance.transaction {

			// make sure a project with that name doesn't already exist
			val projectId = Project.makeId(name)
			if (Database.instance.projects.exists(user.id, projectId)) {
				throw ServiceException("A project with that name already exists")
			}

			// choose a new project number to be one more than the highest known project number
			val projectNumber = Database.instance.projects.getAllOwnedBy(user.id) { docs ->
				docs
					.maxOfOrNull { doc -> doc.getInteger("projectNumber") ?: 0 }
					?.let { highestProjectNumber -> highestProjectNumber + 1 }
					?: 1
			}

			// make a new project
			Project(
				userId = user.id,
				osUsername = user.osUsername,
				projectId = projectId,
				projectNumber = projectNumber,
				name = name,
				created = Instant.now(),
				path = path,
				slurmLogin = checkedSlurmLogin(slurmLogin)
			)
		}

		project.create()

		return project.toData(user)
	}

	override suspend fun pickFolder(): String = sanitizeExceptions {

		val user = call.authOrThrow()
		user.notDemoOrThrow()

		val baseName = "new_project"
		fun makePath(name: String) =
			Project.dir(user.id, user.osUsername) / name

		var path = makePath(baseName)
		var counter = 1
		val numTries = 1000
		for (i in 0 until numTries) {

			if (!path.exists()) {
				return path.toString()
			}

			counter += 1
			path = makePath("${baseName}_$counter")
		}

		throw ServiceException("Failed to find a unique folder for the project after $numTries attempts")
	}

	override suspend fun slurmLogins(): List<SlurmLoginOption> = sanitizeExceptions {
		call.authOrThrow()
		val slurm = Config.instance.slurm
			?: return emptyList()
		slurm.logins.map { login ->
			SlurmLoginOption(
				id = login.id,
				name = login.name,
				instance = login.instance,
				host = login.host,
				default = login.id == slurm.defaultLoginId,
			)
		}
	}

	override suspend fun setSlurmLogin(userId: String, projectId: String, slurmLogin: String?): ProjectData = sanitizeExceptions {
		val user = call.authOrThrow()
		val project = user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)
		project.saveSlurmLogin(checkedSlurmLogin(slurmLogin))
		project.toData(user)
	}

	override suspend fun suggestFolderName(name: String): String = sanitizeExceptions {
		call.authOrThrow()
		return name.toSafeFileName()
	}

	override suspend fun rename(userId: String, projectId: String, name: String): ProjectData = sanitizeExceptions {

		val user = call.authOrThrow()
		val project = user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)
		val trimmed = name.trim()
		if (trimmed.isEmpty()) {
			throw ServiceException("Project name cannot be empty")
		}

		project.rename(trimmed)
		return project.toData(user)
	}

	override suspend fun delete(userId: String, projectId: String) = sanitizeExceptions {

		// authenticate the user for this project
		val user = call.authOrThrow()
		val project = user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		// don't delete a project that has an active run
		if (project.getRuns().any { it.status in listOf(RunStatus.Waiting, RunStatus.Running) }) {
			throw ServiceException("Project is currently running and can't be deleted. Stop the all project runs before deleting the project.")
		}

		project.delete()
	}

	override suspend fun get(userId: String, projectId: String): ProjectData = sanitizeExceptions {

		// authenticate the user for this project
		val user = call.authOrThrow()
		val project = user.authProjectOrThrow(ProjectPermission.Read, userId, projectId)

		return project.toData(user)
	}

	override suspend fun newArgValues(userId: String, projectId: String, inData: CommonJobData.DataId, nodeId: String): ArgValuesToml = sanitizeExceptions {

		// authenticate the user for this project
		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Read, userId, projectId)

		// get the new job type
		val nodeConfig = NodeConfigs[nodeId]
			?: throw ServiceException("unrecognized nodeId: $nodeId")

		return nodeConfig.jobInfo.newArgValues(inData).toToml()
	}

	override suspend fun run(userId: String, projectId: String, jobIds: List<String>) = sanitizeExceptions {

		// authenticate the user for this project
		val user = call.authOrThrow()
		val project = user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		// Refuse before a run exists. The cluster check still runs later, but that one
		// only fires after the job is already queued, so the jobs monitor shows a failure.
		// Only a missing container blocks a run, not the download of the next one.
		ContainerFetch.launchBlockMessage()?.let { message ->
			throw ServiceException(message)
		}

		// make the runner and wait for the result, so the jobs monitor populates with the run
		val runner = JobRunner(project)
		try {
			runner.init(jobIds)
		} finally {
			// then start the first job, but don't wait for the result so the UI stays responsive.
			// Also when init refused the run because a block is already waiting or running: the
			// scheduler pass then starts a run left waiting by a restart (117/122), so a Run click
			// still gets such a block going
			Backend.instance.scope.launch {
				runner.startFistJobIfIdle()
			}
		}

		Unit
	}

	override suspend fun cancelRun(userId: String, projectId: String, runId: Int) = sanitizeExceptions {

		// authenticate the user for this project
		val user = call.authOrThrow()
		val project = user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		JobRunner(project).cancel(runId)
	}

	override suspend fun cancelJob(userId: String, projectId: String, runId: Int, jobId: String) = sanitizeExceptions {

		// authenticate the user for this project
		val user = call.authOrThrow()
		val project = user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		// the runner only cancels jobId if it's part of this project's run
		JobRunner(project).cancelJob(runId, jobId)
	}

	override suspend fun listRunning(userId: String): List<ProjectData> = sanitizeExceptions {

		// authenticate the user
		val user = call.authOrThrow()
		val listedUserId = user.listedUserId(userId)

		return listRunningProjectsFor(user, listedUserId)
			.map { it.toData(user) }
			.distinctBy { "${it.owner.id}/${it.projectId}" }
			.sortedByDescending { it.created }
	}

	override suspend fun getJobs(userId: String, projectId: String): List<String> = sanitizeExceptions {

		// authenticate the user for this project
		val user = call.authOrThrow()
		val project = user.authProjectOrThrow(ProjectPermission.Read, userId, projectId)
		val jobs = Job.allFromProject(userId, projectId)

		return JobDataLoadContext.use(skipFilesystemCounts = true, jobs = jobs, project = project) {
			val started = System.nanoTime()
			val millisByConfig = linkedMapOf<String, Long>()
			val serialized = buildList {
				for (job in jobs) {
					val jobStarted = System.nanoTime()
					try {
						add(job.data().serialize())
					} catch (t: Throwable) {
						Backend.log.warn("Skipping job ${job.id} during getJobs: ${t.message}", t)
					}
					if (Config.instance.web.debug) {
						val elapsed = (System.nanoTime() - jobStarted) / 1_000_000
						val configId = job.baseConfig.id
						millisByConfig[configId] = (millisByConfig[configId] ?: 0L) + elapsed
					}
				}
			}
			if (Config.instance.web.debug) {
				val totalMs = (System.nanoTime() - started) / 1_000_000
				val byConfig = millisByConfig.entries
					.sortedByDescending { it.value }
					.joinToString(", ") { "${it.key}=${it.value}ms" }
				Backend.log.info("getJobs $userId/$projectId jobs=${jobs.size} total=${totalMs}ms $byConfig")
			}
			serialized
		}
	}

	override suspend fun positionJobs(positions: List<JobPosition>) = sanitizeExceptions {

		val user = call.authOrThrow()

		for (pos in positions) {

			// authenticate the user for this job
			user.authJobOrThrow(ProjectPermission.Write, pos.jobId)

			Job.savePosition(pos.jobId, pos.x, pos.y)
		}
	}

	override suspend fun deleteJobs(jobIds: List<String>) = sanitizeExceptions {

		val user = call.authOrThrow()
		val jobs = jobIds.map { user.authJobOrThrow(ProjectPermission.Write, it) }
		jobs.forEach { it.refuseIfTransferring() }
		for (job in jobs) {
			job.delete()
		}
	}

	override suspend fun latestRunId(jobId: String): Int = sanitizeExceptions {

		// authenticate the user for this job
		val user = call.authOrThrow()
		val job = user.authJobOrThrow(ProjectPermission.Read, jobId)
		val project = Project.getOrThrow(job)

		val projectRun = project.getRuns()
			.filter { it.jobs.any { jobRun -> jobRun.jobId == jobId } }
			.maxByOrNull { it.timestamp }
			?: throw ServiceException("Job has not been run yet")

		return projectRun.idOrThrow
	}

	override suspend fun renameJob(jobId: String, name: String): String = sanitizeExceptions {

		// authenticate the user for this job
		val user = call.authOrThrow()
		val job = user.authJobOrThrow(ProjectPermission.Write, jobId)

		// change the name
		val oldName = job.name
		job.name = name
		Job.saveName(jobId, name)

		LinkTree.jobRenamed(Project.getOrThrow(job), oldName, job)

		return job
			.data()
			.serialize()
	}

	override suspend fun wipeJob(jobId: String, deleteFilesAndData: Boolean): WipeJobResult = sanitizeExceptions {

		// authenticate the user for this job
		val user = call.authOrThrow()
		val job = user.authJobOrThrow(ProjectPermission.Write, jobId)
		if (deleteFilesAndData) {
			job.refuseIfTransferring()
		}

		var wipeTrashName: String? = null
		if (deleteFilesAndData) {

			job.wipeData()
			job.afterWipeData()
			// Avoid reverse-proxy timeouts on large NFS trees: rename aside + async delete.
			wipeTrashName = job.wipeFilesNonBlocking()

			// NOTE: wipeData() creates new args, which will put the block into a changed state
			//       so there's no longer a need to explicitly set the job as stale

		} else {

			// but if we don't wipe data, then we still need explicit staleness
			job.stale = true
			job.update()
		}

		WipeJobResult(
			job = job.data().serialize(),
			wipeTrashName = wipeTrashName,
		)
	}

	override suspend fun wipeTrashExists(jobId: String, trashName: String): Boolean = sanitizeExceptions {

		val user = call.authOrThrow()
		val job = user.authJobOrThrow(ProjectPermission.Write, jobId)

		// Only allow checking wipe sidecars for this job — blocks path traversal.
		val expectedPrefix = ".wipe-$jobId-"
		if (!WipeTrash.isWipeTrashName(trashName) || !trashName.startsWith(expectedPrefix)) {
			throw ServiceException("Invalid wipe trash name")
		}

		val username = job.projectOrThrow().osUsername
		val trashPath = job.dir.parent / trashName
		when (trashPath.statAs(username)) {
			Stat.NotFound -> false
			else -> true
		}
	}

	override suspend fun setJobUpToDate(jobId: String): String = sanitizeExceptions {

		// authenticate the user for this job
		val user = call.authOrThrow()
		user.authJobOrThrow(ProjectPermission.Write, jobId)

		// Clear staleness and accept pending args as the finished baseline without running.
		val updates = mutableListOf(
			Updates.set("stale", false),
		)
		Database.instance.jobs.get(jobId)?.getDocument("nextArgs")?.let { nextArgs ->
			updates.add(Updates.set("finishedArgs", nextArgs))
			updates.add(Updates.unset("nextArgs"))
		}
		Database.instance.jobs.update(jobId, updates)

		Job.fromIdOrThrow(jobId).data().serialize()
	}

	override suspend fun olderRuns(userId: String, projectId: String): List<ProjectRunData> = sanitizeExceptions {

		// authenticate the user for this project
		val user = call.authOrThrow()
		val project = user.authProjectOrThrow(ProjectPermission.Read, userId, projectId)

		val (olderRuns, _) = project.getRunsPartition()
		return olderRuns.map { it.toData() }
	}

	override suspend fun countSizes(userId: String, projectId: String): ProjectSizes = sanitizeExceptions {

		// authenticate the user for this project
		val user = call.authOrThrow()
		val project = user.authProjectOrThrow(ProjectPermission.Read, userId, projectId)

		// calculate the sizes
		ProjectSizes(
			filesystemBytes = DU.countBytes(project.dir)
		)
	}

	override suspend fun getProjectStats(userId: String, projectId: String): ProjectStats = sanitizeExceptions {

		val user = call.authOrThrow()
		val project = user.authProjectOrThrow(ProjectPermission.Read, userId, projectId)

		val blockCount = Job.allFromProject(userId, projectId).size
		val lastRunTimestampMs = project.getRuns()
			.maxOfOrNull { it.timestamp.toEpochMilli() }

		return ProjectStats(
			blockCount = blockCount,
			lastRunTimestampMs = lastRunTimestampMs
		)
	}

	override suspend fun getJobInfo(jobId: String): BlockJobStats = sanitizeExceptions {

		val user = call.authOrThrow()
		val job = user.authJobOrThrow(ProjectPermission.Read, jobId)

		BlockJobStats(
			createdMs = jobDirModifiedMs(job),
			sizeBytes = DU.countBytes(job.dir)
		)
	}

	override suspend fun getJobModifiedTimes(userId: String, projectId: String): List<BlockJobModified> = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Read, userId, projectId)

		Job.allFromProject(userId, projectId).map { job ->
			BlockJobModified(
				jobId = job.idOrThrow,
				modifiedMs = jobDirModifiedMs(job)
			)
		}
	}

	override suspend fun jobsWithNotes(userId: String, projectId: String): List<String> = sanitizeExceptions {
		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Read, userId, projectId)
		Job.allFromProject(userId, projectId).mapNotNull { job ->
			job.idOrThrow.takeIf { BlockNotes.exists(job) }
		}
	}

	private fun jobDirModifiedMs(job: Job): Long? =
		try {
			Files.readAttributes(job.dir, BasicFileAttributes::class.java)
				.lastModifiedTime()
				.toMillis()
				.takeIf { it > 0L }
		} catch (e: Exception) {
			null
		}

	override suspend fun getSharedUsers(userId: String, projectId: String): List<UserData> = sanitizeExceptions {

		// authenticate the user for this project
		val user = call.authOrThrow()
		val project = user.authProjectOrThrow(ProjectPermission.Read, userId, projectId)

		project.readerUserIds
			.map { userId ->
				Database.instance.users.getUser(userId)
					?.toData()
					?: UserData(userId, null)
			}
	}

	override suspend fun setSharedUser(userId: String, projectId: String, sharedUserId: String) = sanitizeExceptions {

		// authenticate the user for this project
		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		Project.setReader(userId, projectId, sharedUserId)
	}

	override suspend fun unsetSharedUser(userId: String, projectId: String, sharedUserId: String) = sanitizeExceptions {

		// authenticate the user for this project
		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		Project.unsetReader(userId, projectId, sharedUserId)
	}

	override suspend fun workflows(): List<WorkflowData> = sanitizeExceptions {

		val user = call.authOrThrow()

		val system = Workflows.workflows.values.map { wf ->
			WorkflowData(
				id = UserWorkflow.systemId(wf.id),
				source = WorkflowSource.System,
				owner = null,
				permissions = setOf(ProjectPermission.Read),
				name = wf.name,
				tile = wf.tile,
				description = wf.description,
				type = wf.type,
				blocks = wf.blocks,
				created = null
			)
		}

		val owned = Database.instance.userWorkflows.getAllOwnedBy(user.id) { docs ->
			docs.map { UserWorkflow(it).toData(user) }.toList()
		}
		val shared = Database.instance.userWorkflows.getAllReadableBy(user.id) { docs ->
			docs.map { UserWorkflow(it).toData(user) }.toList()
		}

		(system + owned + shared).sortedBy { it.name }
	}

	override suspend fun workflowArgs(workflowId: String): String = sanitizeExceptions {

		val user = call.authOrThrow()

		val blocks = when (val parsed = UserWorkflow.parseId(workflowId)) {
			is UserWorkflow.Companion.ParsedId.System -> {
				val workflow = Workflows.workflows[parsed.intId]
					?: throw ServiceException("Workflow not found with id=$workflowId")
				workflow.blocks
			}
			is UserWorkflow.Companion.ParsedId.User -> {
				val workflow = user.authUserWorkflowOrThrow(ProjectPermission.Read, parsed.userId, parsed.workflowId)
				workflow.blocks
			}
		}

		Backend.instance.pypArgsWithMicromon
			.filterArgs(blocks.flatMap { it.askArgs })
			.capResourcesFor(user)
			.toJson()
	}

	override suspend fun previewExportWorkflow(
		userId: String,
		projectId: String,
		jobIds: List<String>
	): WorkflowExportPreview = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		UserWorkflow.previewExport(userId, projectId, jobIds)
	}

	override suspend fun exportWorkflow(
		request: WorkflowExportRequest
	): WorkflowData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, request.userId, request.projectId)

		val workflowType = try {
			WorkflowType[request.type]
		} catch (t: Throwable) {
			throw ServiceException("Invalid workflow type: ${request.type}")
		}

		UserWorkflow.exportFromJobs(
			ownerUserId = user.id,
			projectUserId = request.userId,
			projectId = request.projectId,
			jobIds = request.jobIds,
			name = request.name,
			description = request.description,
			type = workflowType,
			askArgs = request.askArgs,
			autoArgs = request.autoArgs
		).toData(user)
	}

	override suspend fun deleteWorkflow(ownerUserId: String, workflowId: String) = sanitizeExceptions {

		val user = call.authOrThrow()
		val workflow = user.authUserWorkflowOrThrow(ProjectPermission.Write, ownerUserId, workflowId)
		workflow.delete()
	}

	override suspend fun updateWorkflowMeta(
		request: WorkflowUpdateMetaRequest
	): WorkflowData = sanitizeExceptions {

		val user = call.authOrThrow()
		val workflow = user.authUserWorkflowOrThrow(ProjectPermission.Write, request.ownerUserId, request.workflowId)
		val workflowType = request.type?.let {
			try {
				WorkflowType[it]
			} catch (t: Throwable) {
				throw ServiceException("Invalid workflow type: $it")
			}
		}
		workflow.updateMeta(request.name, request.description, workflowType)
		workflow.toData(user)
	}

	override suspend fun editWorkflowPreview(
		ownerUserId: String,
		workflowId: String
	): WorkflowEditPreview = sanitizeExceptions {

		val user = call.authOrThrow()
		val workflow = user.authUserWorkflowOrThrow(ProjectPermission.Write, ownerUserId, workflowId)
		workflow.toEditPreview()
	}

	override suspend fun updateWorkflow(
		request: WorkflowUpdateRequest
	): WorkflowData = sanitizeExceptions {

		val user = call.authOrThrow()
		val workflow = user.authUserWorkflowOrThrow(ProjectPermission.Write, request.ownerUserId, request.workflowId)
		val workflowType = try {
			WorkflowType[request.type]
		} catch (t: Throwable) {
			throw ServiceException("Invalid workflow type: ${request.type}")
		}
		workflow.updateContent(
			newName = request.name,
			newDescription = request.description,
			newType = workflowType,
			blockUpdates = request.blocks
		)
		workflow.toData(user)
	}

	override suspend fun getWorkflowSharedUsers(ownerUserId: String, workflowId: String): List<UserData> = sanitizeExceptions {

		val user = call.authOrThrow()
		val workflow = user.authUserWorkflowOrThrow(ProjectPermission.Read, ownerUserId, workflowId)

		workflow.readerUserIds
			.map { readerId ->
				Database.instance.users.getUser(readerId)
					?.toData()
					?: UserData(readerId, null)
			}
	}

	override suspend fun setWorkflowSharedUser(ownerUserId: String, workflowId: String, sharedUserId: String) = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authUserWorkflowOrThrow(ProjectPermission.Write, ownerUserId, workflowId)
		UserWorkflow.setReader(ownerUserId, workflowId, sharedUserId)
	}

	override suspend fun unsetWorkflowSharedUser(ownerUserId: String, workflowId: String, sharedUserId: String) = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authUserWorkflowOrThrow(ProjectPermission.Write, ownerUserId, workflowId)
		UserWorkflow.unsetReader(ownerUserId, workflowId, sharedUserId)
	}

	override suspend fun listMyJobs(): List<MyJobInfo> = sanitizeExceptions {

		val user = call.authOrThrow()

		// Gather all projects the user can read: their own + ones shared with them.
		// We instantiate the full Project class here so we can compute the job dir paths,
		// but we deliberately avoid going through the polymorphic Job hierarchy below —
		// it's much cheaper to read the few fields we need straight from each job document.
		val ownedProjects = Database.instance.projects.getAllOwnedBy(user.id) { docs ->
			docs.map { Project(it) }.toList()
		}
		val readableProjects = Database.instance.projects.getAllReadableBy(user.id) { docs ->
			docs.map { Project(it) }.toList()
		}

		// de-duplicate in case a project appears in both lists, keying on (userId, projectId)
		val projects = (ownedProjects + readableProjects)
			.distinctBy { it.userId to it.projectId }

		// Cache owner display names so we don't hit the user collection repeatedly
		val ownerNames = HashMap<String,String?>()
		fun ownerName(userId: String): String? =
			ownerNames.getOrPut(userId) {
				Database.instance.users.getUser(userId)?.name
			}

		val out = ArrayList<MyJobInfo>()
		for (project in projects) {

			// Build a map of latest run per job for this project by reading the project
			// `running` array directly — skipping `Project.getRuns()` skips constructing
			// `ProjectRun` / `JobRun` objects we don't need.
			data class LatestRun(val timestamp: Long, val status: RunStatus)
			val latestRunByJobId = HashMap<String,LatestRun>()
			val projectRunsDoc = Database.instance.projects.getWithOnlyRunning(project.userId, project.projectId)
			projectRunsDoc?.getListOfNullables<Document>("running")?.forEach { runDoc ->
				if (runDoc == null) return@forEach
				val ts = runDoc.getLong("timestamp") ?: return@forEach
				val jobDocs = runDoc.getListOfDocuments("jobs") ?: return@forEach
				for (jobRunDoc in jobDocs) {
					val jobId = jobRunDoc.getString("jobId") ?: continue
					val statusId = jobRunDoc.getString("status") ?: continue
					val status = try { RunStatus[statusId] } catch (_: Throwable) { continue }
					val existing = latestRunByJobId[jobId]
					if (existing == null || ts > existing.timestamp) {
						latestRunByJobId[jobId] = LatestRun(ts, status)
					}
				}
			}

			val ownerDisplayName = ownerName(project.userId)

			// Read job documents directly to avoid the cost of `Job.fromDoc` (per-subclass
			// arg parsing) and `job.data()` (full polymorphic JobData construction).
			// All concrete `isChanged()` implementations boil down to `args.next != null`,
			// which on the wire is the `nextArgs` document field.
			Database.instance.jobs.getAllInProject(project.userId, project.projectId) { docs ->
				docs.forEach { doc ->
					val configId = doc.getString("configId") ?: return@forEach
					val config = NodeConfigs[configId] ?: return@forEach
					val jobId = doc.getObjectId("_id").toStringId()
					val latest = latestRunByJobId[jobId]
					out.add(MyJobInfo(
						projectOwnerId = project.userId,
						projectOwnerName = ownerDisplayName,
						projectId = project.projectId,
						projectNumber = project.projectNumber,
						projectName = project.name,
						jobId = jobId,
						jobName = doc.getString("name") ?: config.name,
						jobNumber = doc.getInteger("jobNumber"),
						jobConfigId = configId,
						jobTypeName = config.name,
						isChanged = doc.getDocument("nextArgs") != null,
						isStale = doc.getBoolean("stale") ?: false,
						lastRunTimestamp = latest?.timestamp,
						lastRunStatus = latest?.status,
						filesystemPath = Job.dir(project, config, jobId).toString()
					))
				}
			}
		}

		return out
	}
}

fun listRunningProjectsFor(user: User, userId: String): List<Project> {

	fun mapRunning(docs: Sequence<Document>): List<Project> =
		docs
			.map { Project(it) }
			.filter { ProjectPermission.Read in user.permissions(it) }
			.toList()

	val projects =
		if (user.isAdmin && userId == user.id) {
			Database.instance.projects.getAllRunningOrWaiting { docs ->
				mapRunning(docs.asSequence())
			}
		} else {
			val ownedRunning = Database.instance.projects.getAllRunningOrWaitingOwnedBy(userId) { docs ->
				mapRunning(docs.asSequence())
			}
			val readableRunning = Database.instance.projects.getAllRunningOrWaitingReadableBy(userId) { docs ->
				mapRunning(docs.asSequence())
			}
			ownedRunning + readableRunning
		}

	return projects.distinctBy { "${it.userId}/${it.projectId}" }
}

private fun Job.refuseIfTransferring() {
	val transferId = transferId?.takeIf { it.isNotBlank() } ?: return
	val transfer = ProjectTransfer.get(transferId) ?: return
	if (!transfer.isActive()) return
	throw ServiceException(
		"$name is being copied and can't be deleted until the copy finishes. Cancel the copy first if you need to stop it."
	)
}
