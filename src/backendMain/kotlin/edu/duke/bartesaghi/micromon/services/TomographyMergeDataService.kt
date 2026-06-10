package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.TomographyImportDataPureNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyImportDataNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyMergeDataNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyPreprocessingNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyPurePreprocessingNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyWarpPreprocessingNodeConfig
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.sessions.Session
import edu.duke.bartesaghi.micromon.sessions.authSessionForReadOrThrow
import io.ktor.application.*
import org.bson.Document


actual class TomographyMergeDataService : ITomographyMergeDataService, Service {

	companion object {
		private const val MERGE_SOURCE_SEARCH_LIMIT = 50

		private val VALID_SOURCE_JOB_CONFIG_IDS = setOf(
			TomographyPreprocessingNodeConfig.id,
			TomographyPurePreprocessingNodeConfig.id,
			TomographyWarpPreprocessingNodeConfig.id,
			TomographyMergeDataNodeConfig.id,
			TomographyImportDataPureNodeConfig.id
		)
	}

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun import(userId: String, projectId: String, args: TomographyMergeDataArgs): TomographyMergeDataData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)
		if (args.sources.isNotEmpty()) {
			validateSources(user, userId, projectId, args.sources)
		}

		val job = TomographyMergeDataJob(userId, projectId)
		job.args.next = args
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<TomographyMergeDataJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: TomographyMergeDataArgs?): TomographyMergeDataData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job

		args?.sources?.takeIf { it.isNotEmpty() }?.let { sources ->
			val user = call.authOrThrow()
			validateSources(user, job.userId, job.projectId, sources)
		}

		job.args.next = args
		job.update()

		return job.data()
	}

	override suspend fun get(jobId: String): TomographyMergeDataData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		return job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		val pypArgs = Backend.instance.pypArgsWithMicromon
		var args = pypArgs.filterBlockOrFallback(
			TomographyMergeDataNodeConfig.configId,
			TomographyImportDataNodeConfig.configId
		)
		for (fullId in listOf("data_retrieve", "detect_rad", "detect_method")) {
			val arg = pypArgs.arg(fullId)
			if (arg != null && !args.hasArg(arg)) {
				args = args.appendAll(listOf(arg))
			}
		}
		return args.toJson()
	}

	override suspend fun mergeSourceOptions(search: String?, initial: String?, state: String?, filters: String?): List<MergeSourceOption> = sanitizeExceptions {

		val user = call.authOrThrow()

		val (userId, projectId) = state
			?.split(",", limit = 2)
			?.let { it[0] to it[1] }
			?: return emptyList()

		user.authProjectOrThrow(ProjectPermission.Read, userId, projectId)

		val initialValues = initial
			?.split(",")
			?.filter { it.isNotEmpty() }
			?.toSet()
			?: emptySet()

		val initialOptions = initialValues.map { value ->
			lookupSourceOption(user, userId, projectId, value)
		}

		val normalizedSearch = search?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

		if (normalizedSearch == null) {
			return initialOptions
		}

		val activeFilters = filters?.split(",")?.map { it.trim() }?.toSet() ?: setOf("project")
		val includeProject = "project" in activeFilters
		val includeMyProjects = "myProjects" in activeFilters
		val includeSharedProjects = "sharedProjects" in activeFilters
		val includeSessions = "sessions" in activeFilters

		data class ProjectRef(val uid: String, val pid: String, val name: String)

		fun projectRefFromDoc(doc: Document): ProjectRef =
			ProjectRef(
				doc.getString("userId"),
				doc.getString("projectId"),
				doc.getString("name") ?: doc.getString("projectId")
			)

		val preprocessingOptions: List<MergeSourceOption> =
			if (includeProject || includeMyProjects || includeSharedProjects) {

				val projectRefs = buildList {
					if (includeProject) {
						val currentProject = Database.instance.projects.get(userId, projectId)
						val name = currentProject?.let { Project(it).name } ?: projectId
						add(ProjectRef(userId, projectId, name))
					}
					if (includeMyProjects) {
						Database.instance.projects.getAllOwnedBy(user.id) { docs ->
							docs.mapTo(this) { projectRefFromDoc(it) }
						}
					}
					if (includeSharedProjects) {
						Database.instance.projects.getAllReadableBy(user.id) { docs ->
							docs.mapTo(this) { projectRefFromDoc(it) }
						}
					}
				}.distinctBy { "${it.uid}:${it.pid}" }

				projectRefs
					.flatMap { ref ->
						Job.allFromProject(ref.uid, ref.pid)
							.filter { it.baseConfig.id in VALID_SOURCE_JOB_CONFIG_IDS }
							.mapNotNull { job ->
								val blockLabel = job.jobNumber?.let { "B$it-${job.name}" } ?: job.name
								val fromOtherProject = ref.uid != userId || ref.pid != projectId
								val fullLabel = if (fromOtherProject) "$blockLabel [${ref.name}]" else blockLabel
								if (!fullLabel.lowercase().contains(normalizedSearch)) {
									return@mapNotNull null
								}
								val value = TomographyMergeDataSource(
									TomographyMergeSourceType.Preprocessing,
									job.idOrThrow
								).encode()
								val (numTiltSeries, numParticles) = sourceCounts(job.idOrThrow)
								MergeSourceOption(
									value = value,
									text = "${job.baseConfig.name}: $fullLabel",
									numTiltSeries = numTiltSeries,
									numParticles = numParticles
								)
							}
					}
			} else {
				emptyList()
			}

		val sessionOptions: List<MergeSourceOption> = if (includeSessions) {
			Database.instance.sessions.getNamesAndGroupsByType(TomographySessionData.ID) { items ->
				items
					.filter { user.isAdmin || (it.newestGroupId?.let { gid -> user.hasGroup(gid) } == true) }
					.filter { it.newestNumberedName?.lowercase()?.contains(normalizedSearch) == true }
					.map { session ->
						val value = TomographyMergeDataSource(TomographyMergeSourceType.Session, session.sessionId).encode()
						val (numTiltSeries, numParticles) = sourceCounts(session.sessionId)
						MergeSourceOption(
							value = value,
							text = "Session: ${session.newestNumberedName ?: "(unnamed session)"}",
							numTiltSeries = numTiltSeries,
							numParticles = numParticles
						)
					}
					.toList()
			}
		} else {
			emptyList()
		}

		return (preprocessingOptions + sessionOptions)
			.filter { it.value !in initialValues }
			.sortedBy { it.text }
			.take(MERGE_SOURCE_SEARCH_LIMIT)
	}

	private fun sourceCounts(ownerId: String): Pair<Long, Long> =
		Database.instance.tiltSeries.count(ownerId) to
			Database.instance.particles.countAllParticles(ownerId, ParticlesList.AutoParticles)

	private fun validateSources(user: User, userId: String, projectId: String, sources: List<TomographyMergeDataSource>) {
		if (sources.isEmpty()) {
			throw IllegalArgumentException("merge requires at least one source")
		}
		for (source in sources) {
			when (source.type) {
				TomographyMergeSourceType.Session ->
					user.authSessionForReadOrThrow(source.id)
				TomographyMergeSourceType.Preprocessing -> {
					val job = Job.fromIdOrThrow(source.id)
					if (job.baseConfig.id !in VALID_SOURCE_JOB_CONFIG_IDS) {
						throw IllegalArgumentException("job ${source.id} is not a valid merge source block")
					}
					user.authProjectOrThrow(ProjectPermission.Read, job.userId, job.projectId)
				}
			}
		}
	}

	private fun lookupSourceOption(user: User, userId: String, projectId: String, value: String): MergeSourceOption =
		try {
			val source = TomographyMergeDataSource.decode(value)
			when (source.type) {
				TomographyMergeSourceType.Session -> {
					val sessionDoc = Database.instance.sessions.get(source.id)
					if (sessionDoc == null) {
						MergeSourceOption(value, "Session: (unknown)")
					} else {
						val name = Session.fromDoc(sessionDoc).data(user).numberedName
						val (numTiltSeries, numParticles) = sourceCounts(source.id)
						MergeSourceOption(
							value = value,
							text = "Session: $name",
							numTiltSeries = numTiltSeries,
							numParticles = numParticles
						)
					}
				}
				TomographyMergeSourceType.Preprocessing -> {
					val job = Job.fromId(source.id)
					if (job != null) {
						try {
							user.authProjectOrThrow(ProjectPermission.Read, job.userId, job.projectId)
							val label = job.jobNumber?.let { "B$it-${job.name}" } ?: job.name
							val projectName = Database.instance.projects.get(job.userId, job.projectId)
								?.let { Project(it).name }
							val fromOtherProject = job.userId != userId || job.projectId != projectId
							val fullLabel = if (fromOtherProject && projectName != null) {
								"$label [$projectName]"
							} else {
								label
							}
							val (numTiltSeries, numParticles) = sourceCounts(job.idOrThrow)
							MergeSourceOption(
								value = value,
								text = "${job.baseConfig.name}: $fullLabel",
								numTiltSeries = numTiltSeries,
								numParticles = numParticles
							)
						} catch (_: Throwable) {
							MergeSourceOption(value, "Block: (unknown)")
						}
					} else {
						MergeSourceOption(value, "Block: (unknown)")
					}
				}
			}
		} catch (_: Throwable) {
			MergeSourceOption(value, "(unknown source)")
		}
}
