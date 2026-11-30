package edu.duke.bartesaghi.micromon.projects

import com.mongodb.client.model.Updates.*
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.dir
import edu.duke.bartesaghi.micromon.cluster.Cluster
import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.jobs.JobOwner
import edu.duke.bartesaghi.micromon.jobs.ProjectRun
import edu.duke.bartesaghi.micromon.jobs.busyJobIds
import edu.duke.bartesaghi.micromon.jobs.WipeTrash
import edu.duke.bartesaghi.micromon.LinkTree
import edu.duke.bartesaghi.micromon.linux.userprocessor.Response.Stat
import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.deleteDirRecursivelyAsyncAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.renameAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.statAs
import edu.duke.bartesaghi.micromon.mongo.*
import edu.duke.bartesaghi.micromon.services.ProjectData
import edu.duke.bartesaghi.micromon.services.UserData
import io.kvision.remote.ServiceException
import org.bson.Document
import java.nio.file.Path
import java.nio.file.Paths
import java.time.*
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.*
import kotlin.io.path.div


class Project(
	val userId: String,
	val projectId: String,
	val osUsername: String?,
	val projectNumber: Int?,
	var name: String,
	val created: Instant,
	val readerUserIds: Set<String> = emptySet(),
	/** When set, project data is stored at this path; otherwise at default User.dir/projects/projectId */
	val path: String? = null,
	val importing: Boolean = false,
	/** SLURM login node for new jobs. Null follows the server default. */
	var slurmLogin: String? = null
) {

	constructor (doc: Document) : this(
		userId = doc.getString("userId"),
		projectId = doc.getString("projectId"),
		osUsername = doc.getString("osUsername"),
		projectNumber = doc.getInteger("projectNumber"),
		name = doc.getString("name"),
		created = Instant.ofEpochMilli(doc.getLong("created")),
		readerUserIds = doc.getKeySet("readerUserIds")
			.map { it.fromMongoSafeKey() }
			.toSet(),
		path = doc.getString("path"),
		importing = doc.getBoolean("importing", false),
		slurmLogin = doc.getString("slurmLogin")
	)

	companion object {

		fun makeId(name: String) =
			name.toSafeFileName()

		operator fun get(userId: String, projectId: String): Project? =
			Database.instance.projects.get(userId, projectId)?.let { Project(it) }

		fun getOrThrow(userId: String, projectId: String): Project =
			get(userId, projectId)
				?: throw NoSuchElementException("project not found $userId/$projectId")

		fun getOrThrow(job: Job): Project =
			getOrThrow(job.userId, job.projectId)

		fun dir(userId: String, osUsername: String?): Path =
			User.dir(userId, osUsername) / "projects"

		fun dir(userId: String, osUsername: String?, projectId: String): Path =
			dir(userId, osUsername) / projectId


		class RepresentativeImages {

			operator fun get(userId: String, projectId: String): List<String> {

				// Not really a job id, but a signal that an old-style representative image
				// has been shoehorned into the new system
				val legacyJobId = "legacy-job-id"

				// migrate from the old `images` format to the new `repImages` format if needed
				val oldUrls = Database.instance.projects.get(userId, projectId)
					?.getMap<String>("images")
				if (oldUrls != null) {

					// convert each old url into a new representative image
					for (t in RepresentativeImageType.values()) {
						val oldUrl = oldUrls[t.id]
							?: continue
						this[userId, projectId, t, legacyJobId] = RepresentativeImage(
							Document().apply {
								set("url", oldUrl)
							}
						)
					}

					// remove the old images
					Database.instance.projects.update(userId, projectId,
						unset("images")
					)
				}

				// look up the current representative image for this type
				val repImagesByTypeId = Database.instance.projects.get(userId, projectId)
					?.getMap<Document>("repImages")
					?: return emptyList()

				return RepresentativeImageType.values()
					.mapNotNull map@{ type ->

						// get the newest representative image for this type
						val (jobId, repImage) = repImagesByTypeId[type.id]
							?.let { it.keys.map { jobId -> jobId to RepresentativeImage.fromDoc(it.getDocument(jobId)) } }
							?.maxByOrNull { (_, repImage) -> repImage.timestamp }
							?: return@map null

						if (jobId == legacyJobId) {
							// in the old system, we only had URLs
							repImage.params?.getString("url")
						} else {
							// get the image URL from the job
							Job.fromId(jobId)
								?.representativeImageUrl(repImage)
						}
					}
			}

			operator fun set(userId: String, projectId: String, type: RepresentativeImageType, jobId: String, repImage: RepresentativeImage?) {
				Database.instance.projects.update(userId, projectId,
					if (repImage != null) {
						set("repImages.${type.id}.$jobId", repImage.toDoc())
					} else {
						unset("repImages.${type.id}.$jobId")
					}
				)
			}
		}
		val representativeImages = RepresentativeImages()

		fun setReader(userId: String, projectId: String, readerUserId: String) {
			Database.instance.projects.update(userId, projectId,
				set("readerUserIds.${readerUserId.toMongoSafeKey()}", true)
			)
			Database.instance.projectReaders.set(readerUserId, userId, projectId)
		}

		fun unsetReader(userId: String, projectId: String, readerUserId: String) {
			Database.instance.projects.update(userId, projectId,
				unset("readerUserIds.${readerUserId.toMongoSafeKey()}")
			)
			Database.instance.projectReaders.unset(readerUserId, userId, projectId)
		}
	}

	val dir: Path get() =
		path?.let { Paths.get(it) } ?: dir(userId, osUsername, projectId)

	suspend fun create() {

		// create the database entry
		Database.instance.projects.create(userId, projectId) {
			set("osUsername", osUsername)
			set("name", name)
			set("projectNumber", projectNumber)
			set("created", created.toEpochMilli())
			path?.let { set("path", it) }
			slurmLogin?.let { set("slurmLogin", it) }
		}

		// create the folder
		dir.createDirsIfNeededAs(osUsername)
		LinkTree.projectCreated(this)
	}

	fun saveSlurmLogin(loginId: String?) {
		slurmLogin = loginId
		Database.instance.projects.update(userId, projectId,
			if (loginId == null) {
				unset("slurmLogin")
			} else {
				set("slurmLogin", loginId)
			}
		)
	}

	private fun slurmLoginName(): String? {
		val slurm = Config.instance.slurm ?: return null
		val id = slurmLogin
		if (id.isNullOrBlank()) {
			return slurm.defaultLogin.name
		}
		return slurm.loginById[id]?.name ?: id
	}

	suspend fun rename(newName: String) {
		val oldName = name
		if (oldName == newName) {
			return
		}
		name = newName
		Database.instance.projects.update(userId, projectId,
			set("name", newName)
		)
		LinkTree.projectRenamed(oldName, this)
	}

	suspend fun delete() {

		// delete all related cluster jobs
		Cluster.deleteAll(getRuns().flatMap { run ->
			run.jobs.map { jobRun ->
				JobOwner(jobRun.jobId, run.idOrThrow).toString()
			}
		})

		// delete all the jobs
		Database.instance.jobs.deleteAllInProject(userId, projectId)

		// delete the database entry
		Database.instance.projects.delete(userId, projectId)

		// delete from any readers
		for (readerUserId in readerUserIds) {
			Database.instance.projectReaders.unset(readerUserId, userId, projectId)
		}

		// Avoid reverse-proxy timeouts on large NFS trees: rename aside + async delete.
		deleteFilesNonBlocking()
		LinkTree.projectDeleted(this)
	}

	/**
	 * Remove the project folder without waiting for a slow NFS recursive delete.
	 * Renames the directory aside, then deletes the old tree in the background —
	 * same idea as [Job.wipeFilesNonBlocking].
	 */
	private suspend fun deleteFilesNonBlocking() {
		val projectDir = dir
		val exists = when (projectDir.statAs(osUsername)) {
			Stat.NotFound -> false
			else -> true
		}
		if (!exists) {
			return
		}

		try {
			val name = ".wipe-${projectId}-${System.currentTimeMillis()}"
			projectDir.renameAs(osUsername, name)
			WipeTrash.deleteAsync(projectDir.parent / name, osUsername)
		} catch (t: Throwable) {
			Backend.log.warn("Failed to sideline project dir $projectDir; falling back to async delete", t)
			projectDir.deleteDirRecursivelyAsyncAs(osUsername)
		}
	}

	fun deleteJobRuns(jobId: String) {

		// filter the runs
		for (run in getRuns()) {

			// filter the job runs down to this job
			val jobRuns = run.jobs
				.filter { jobRun -> jobRun.jobId == jobId }
				.takeIf { it.isNotEmpty() }
				?: continue

			// if we matched all the job runs, remove the whole run from the database
			if (jobRuns.size >= run.jobs.size) {

				Database.instance.projects.update(userId, projectId,
					set("running.${run.idOrThrow}", null)
				)

			} else {

				// otherwise, remove just the matched job runs
				Database.instance.projects.update(userId, projectId,
					*jobRuns
						.map { jobRun ->
							pull("running.${run.idOrThrow}.jobs", Document().apply {
								this["jobId"] = jobRun.jobId
							})
						}
						.toTypedArray()
				)
			}

			// delete all related cluster jobs
			Cluster.deleteAll(jobRuns.map { jobRun ->
				JobOwner(jobRun.jobId, run.idOrThrow).toString()
			})
		}
	}

	fun toData(user: User?): ProjectData {

		val ownerData = Database.instance.users.getUser(userId)
			?.toData()
			?: UserData(userId, "(Unknown)")

		return ProjectData(
			ownerData,
			user.permissions(this),
			projectId,
			projectNumber,
			name,
			created.toEpochMilli(),
			representativeImages[userId, projectId],
			dir.toString(),
			importing,
			slurmLogin,
			slurmLoginName()
		)
	}

	fun getRuns(): List<ProjectRun> =
		Database.instance.projects.getWithOnlyRunning(userId, projectId)
			?.getListOfNullables<Document>("running")
			?.withIndex()
			?.mapNotNull { (doci, doc) -> doc?.let { ProjectRun.fromDoc(doci, it) } }
			?: emptyList()

	/**
	 * "recent" runs are runs from the last two weeks
	 */
	private fun runTimeThreshold(): Instant =
		ZonedDateTime.now()
			.with(TemporalAdjusters.previousOrSame(WeekFields.of(Locale.getDefault()).firstDayOfWeek))
			.minusWeeks(1)
			.toInstant()

	/** returns older then newer runs */
	fun getRunsPartition(): Pair<List<ProjectRun>,List<ProjectRun>> {
		val threshold = runTimeThreshold()
		return getRuns()
			.partition { it.timestamp < threshold }
	}

	fun getRun(runId: Int): ProjectRun? =
		Database.instance.projects.getWithOnlyRunning(userId, projectId)
			?.getListOfNullables<Document>("running")
			?.get(runId)
			?.let { doc -> ProjectRun.fromDoc(runId, doc) }

	/**
	 * Saves [run] and returns it with its id. Blocks already waiting or running in another
	 * active run are left out of it, since they will produce their outputs anyway, and a second
	 * copy would share their folder (issue 166). Throws when no block is left to run.
	 */
	fun pushRun(run: ProjectRun): ProjectRun {

		// try to make these database operations atomic,
		// so we can reliably get the id of the run we're creating
		// this *should* work as long as the web server is the only process pushing runs to the database
		// the busy check is inside the lock too, so two Run clicks at once can't both pass it
		synchronized(pushLock) {

			val busy = busyJobIds(getRuns(), run.jobs.map { it.jobId })
			val toPush = run.copy(jobs = run.jobs.filter { it.jobId !in busy })
			if (toPush.jobs.isEmpty()) {
				val names = busy.map { id ->
					Job.fromId(id)?.jobNumber?.let { "B$it" } ?: id
				}
				val verb = if (names.size == 1) "is" else "are"
				throw ServiceException(
					"${names.joinToString(", ")} $verb already waiting or running." +
						" Wait for that run to finish, or stop it first."
				)
			}

			Database.instance.projects.update(userId, projectId,
				push("running", toPush.toDoc())
			)

			// get the index of the run we just pushed
			toPush.id = Database.instance.projects.getWithOnlyRunning(userId, projectId)!!
				.getListOfNullables<Document>("running")!!
				.size - 1
			return toPush
		}
	}

	fun updateRun(run: ProjectRun) {
		Database.instance.projects.update(userId, projectId,
			set("running.${run.idOrThrow}", run.toDoc())
		)
	}

	/**
	 * Writes only the run's own status.
	 * Unlike [updateRun], this won't clobber job statuses written from somewhere else in the meantime.
	 */
	fun updateRunStatus(run: ProjectRun) {
		Database.instance.projects.update(userId, projectId,
			set("running.${run.idOrThrow}.status", run.status.id)
		)
	}

	/**
	 * Writes only the statuses of the given jobs.
	 * Unlike [updateRun], this won't clobber the rest of the run written from somewhere else in the meantime.
	 */
	fun updateRunJobStatuses(run: ProjectRun, jobIds: Collection<String>) {
		val updates = jobIds
			.map { jobId -> run.jobs.indexOfFirst { it.jobId == jobId } }
			.filter { it >= 0 }
			.map { i -> set("running.${run.idOrThrow}.jobs.$i.status", run.jobs[i].status.id) }
		if (updates.isEmpty()) {
			return
		}
		Database.instance.projects.update(userId, projectId, *updates.toTypedArray())
	}

	fun updateRunJobStatus(run: ProjectRun, jobId: String) =
		updateRunJobStatuses(run, listOf(jobId))


	inner class DownstreamInfo {

		// there's no good way to query MongoDB directly for jobs that have inputs,
		// so just get all the jobs in the project and we'll implement the query in memory ourselves
		val projectJobsById: Map<String,Job> = Job.allFromProject(userId, projectId).associateBy { it.idOrThrow }

		// index the downlinks of all the project jobs, for quick lookups
		val downstreamJobsByUpstreamId: Map<String,List<Job>> = projectJobsById.mapValues { (upstreamJobId, _) ->
			projectJobsById.values.filter { it.inputs.hasJob(upstreamJobId) }
		}

		/**
		 * Returns all jobs who depend directly on the outputs of the given job
		 */
		fun jobs(job: Job): List<Job> =
			jobs(job.idOrThrow)

		fun jobs(jobId: String): List<Job> =
			downstreamJobsByUpstreamId[jobId] ?: emptyList()

		/**
		 * Returns all jobs who depend on outputs of the given jobs, either directly or indirectly.
		 * Jobs are returned in BFS order.
		 */
		fun jobsIterative(queryJobs: List<Job>): List<Job> {

			val queue = ArrayDeque<Job>()
			val queueLookup = HashSet<String>()

			val jobsFound = ArrayList<Job>()
			val jobsFoundLookup = HashSet<String>()

			// start with the input jobs
			queue.addAll(queryJobs)
			jobsFoundLookup.addAll(queryJobs.map { it.idOrThrow })

			// basically, do BFS to get all the downstream jobs
			// assuming job relationships form a graph in general
			while (queue.isNotEmpty()) {

				// get the next job
				val job = queue.pollFirst()
				queueLookup.remove(job.idOrThrow)

				// did we find anything new?
				if (job.idOrThrow !in jobsFoundLookup) {
					jobsFound.add(job)
					jobsFoundLookup.add(job.idOrThrow)
				}

				for (downstreamJob in jobs(job)) {
					if (downstreamJob.idOrThrow !in jobsFoundLookup && downstreamJob.idOrThrow !in queueLookup) {
						queue.add(downstreamJob)
						queueLookup.add(downstreamJob.idOrThrow)
					}
				}
			}

			return jobsFound
		}

		/**
		 * Returns the ids of all jobs the given job depends on, either directly or indirectly.
		 * The given job itself is not included.
		 */
		fun ancestorIds(jobId: String): Set<String> {

			val ancestorIds = HashSet<String>()
			val queue = ArrayDeque<String>()
			queue.add(jobId)

			// walk up the input links until we run out of upstream jobs
			while (queue.isNotEmpty()) {
				val job = projectJobsById[queue.pollFirst()]
					?: continue
				for (upstreamId in job.inputs.jobIds()) {
					if (ancestorIds.add(upstreamId)) {
						queue.add(upstreamId)
					}
				}
			}

			return ancestorIds
		}

		/**
		 * Performs topological sort on the given query jobs,
		 * ensuring that every job that depends on another job appears after it in the sorted order.
		 * Jobs upstream of the query set are ignored, since they're not part of the order being built.
		 * Ties are broken by the order of [queryJobs], so the sort is stable.
		 *
		 * NOTE: [jobsIterative] can't be used here, since BFS order is not a topological order:
		 *       a job reachable by both a short and a long path lands at its shortest depth,
		 *       which can be ahead of its own inputs.
		 */
		fun topoSort(queryJobs: List<Job>): List<Job> {

			// jobs left to sort, in query order
			val unsortedJobs = LinkedHashMap<String,Job>()
			for (job in queryJobs) {
				unsortedJobs[job.idOrThrow] = job
			}

			val jobOrder = ArrayList<Job>(queryJobs.size)
			while (unsortedJobs.isNotEmpty()) {

				// take the first job whose inputs have all been sorted already
				// inputs from outside the query set are already satisfied, so they don't count here
				val nextJob = unsortedJobs.values
					.firstOrNull { job -> job.inputs.jobIds().none { it in unsortedJobs } }

				if (nextJob == null) {
					// the remaining jobs form a cycle, which shouldn't be possible,
					// but emit them anyway rather than silently dropping them from the run
					Backend.log.warn("cycle detected among jobs ${unsortedJobs.keys} in project $projectId, can't sort them by dependency")
					jobOrder.addAll(unsortedJobs.values)
					break
				}

				unsortedJobs.remove(nextJob.idOrThrow)
				jobOrder.add(nextJob)
			}

			return jobOrder
		}
	}
	fun downstreamInfo() =
		DownstreamInfo()
}

private val pushLock = Any()


data class RepresentativeImage(
	/** job-specific parameters used to create the URL */
	val params: Document? = null,
	val timestamp: Instant = Instant.now()
) {

	companion object {

		fun fromDoc(doc: Document) = RepresentativeImage(
			timestamp = doc.getLong("timestamp")?.let { Instant.ofEpochMilli(it) } ?: Instant.EPOCH,
			params = doc.getDocument("params")
		)
	}

	fun toDoc() = Document().apply {
		set("timestamp", timestamp.toEpochMilli())
		set("params", params)
	}
}

enum class RepresentativeImageType(val id: String) {

	GainCorrected("gain-corrected"),
	Map("map");

	companion object {

		operator fun get(id: String) =
			values().find { it.id == id }
	}
}
