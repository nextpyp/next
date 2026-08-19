package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.AuthInfo
import edu.duke.bartesaghi.micromon.jobs.SingleParticleHelixInimodel2dJob
import edu.duke.bartesaghi.micromon.jobs.authJob
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.sanitizeExceptions
import io.ktor.application.ApplicationCall


actual class SingleParticleHelixInimodel2dService : ISingleParticleHelixInimodel2dService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inRefinements: CommonJobData.DataId, args: SingleParticleHelixInimodel2dArgs): SingleParticleHelixInimodel2dData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val job = SingleParticleHelixInimodel2dJob(userId, projectId)
		job.args.next = args
		job.inRefinements = inRefinements
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<SingleParticleHelixInimodel2dJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: SingleParticleHelixInimodel2dArgs?): SingleParticleHelixInimodel2dData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job
		job.args.next = args
		job.update()
		return job.data()
	}

	override suspend fun get(jobId: String): SingleParticleHelixInimodel2dData = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return SingleParticleHelixInimodel2dJob.args().toJson()
	}
}
