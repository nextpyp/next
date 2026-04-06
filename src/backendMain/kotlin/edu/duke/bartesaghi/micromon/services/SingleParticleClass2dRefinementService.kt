package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.pyp.TwoDClasses
import io.ktor.application.ApplicationCall


actual class SingleParticleClass2dRefinementService : ISingleParticleClass2dRefinementService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inRefinement: CommonJobData.DataId, args: SingleParticleClass2dRefinementArgs): SingleParticleClass2dRefinementData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		// make the job
		val job = SingleParticleClass2dRefinementJob(userId, projectId)
		job.args.next = args
		job.inRefinement = inRefinement
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<SingleParticleClass2dRefinementJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: SingleParticleClass2dRefinementArgs?): SingleParticleClass2dRefinementData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job

		// save the new args
		job.args.next = args
		job.update()

		return job.data()
	}

	override suspend fun get(jobId: String): SingleParticleClass2dRefinementData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		return job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return SingleParticleClass2dRefinementJob.args().toJson()
	}

	override suspend fun getTwoDClasses(jobId: String): List<TwoDClassesData> = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read)
		return TwoDClasses.getAll(jobId).map { it.toData() }
	}
}
