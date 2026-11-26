package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.SingleParticleMcoreRefineNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionRefinementNodeConfig
import io.ktor.application.*
import io.ktor.features.BadRequestException


actual class SingleParticleMcoreRefineService : ISingleParticleMcoreRefineService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inRefinements: CommonJobData.DataId, args: SingleParticleMcoreRefineArgs): SingleParticleMcoreRefineData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val upstreamConfigId = Job.fromIdOrThrow(inRefinements.jobId).baseConfig.id
		if (upstreamConfigId != SingleParticleRelionRefinementNodeConfig.ID
			&& upstreamConfigId != SingleParticleMcoreRefineNodeConfig.ID
		) {
			throw BadRequestException(
				"M-core refinement can only follow Relion refinement or another M-core refinement"
			)
		}

		val job = SingleParticleMcoreRefineJob(userId, projectId)
		job.args.next = args
		job.inRefinements = inRefinements
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<SingleParticleMcoreRefineJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: SingleParticleMcoreRefineArgs?): SingleParticleMcoreRefineData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job

		job.args.next = args
		job.update()

		return job.data()
	}

	override suspend fun get(jobId: String): SingleParticleMcoreRefineData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		return job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return SingleParticleMcoreRefineJob.args().toJson()
	}
}
