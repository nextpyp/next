package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.SingleParticleInitialRefineRelionNodeConfig
import io.ktor.application.ApplicationCall


actual class SingleParticleInitialRefineRelionService : ISingleParticleInitialRefineRelionService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inRefinement: CommonJobData.DataId, args: SingleParticleInitialRefineRelionArgs): SingleParticleInitialRefineRelionData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val job = SingleParticleInitialRefineRelionJob(userId, projectId)
		job.args.next = args
		when (inRefinement.dataId) {
			SingleParticleInitialRefineRelionNodeConfig.refinement.id ->
				job.inRefinement = inRefinement
			else ->
				job.inRefinements = inRefinement
		}
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<SingleParticleInitialRefineRelionJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: SingleParticleInitialRefineRelionArgs?): SingleParticleInitialRefineRelionData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job

		job.args.next = args
		job.update()

		return job.data()
	}

	override suspend fun get(jobId: String): SingleParticleInitialRefineRelionData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		return job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return SingleParticleInitialRefineRelionJob.args().toJson()
	}
}
