package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionPolishNodeConfig
import io.ktor.application.ApplicationCall
import io.ktor.features.BadRequestException


actual class SingleParticleRelionPolishService : ISingleParticleRelionPolishService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inRefinements: CommonJobData.DataId, args: SingleParticleRelionPolishArgs): SingleParticleRelionPolishData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val upstreamJob = Job.fromIdOrThrow(inRefinements.jobId)
		val outData = upstreamJob.baseConfig.findOutput(inRefinements.dataId)
			?: throw BadRequestException("unknown upstream output ${inRefinements.dataId}")
		if (SingleParticleRelionPolishNodeConfig.inputs.none { candidate ->
			NodeConfigs.isCompatibleConnection(
				upstreamJob.baseConfig, outData,
				SingleParticleRelionPolishNodeConfig, candidate
			)
		}) {
			throw BadRequestException(
				"Relion Bayesian polishing can only follow Relion refinement, Relion CTF refinement, or Relion Bayesian polishing"
			)
		}

		val job = SingleParticleRelionPolishJob(userId, projectId)
		job.args.next = args
		job.inRefinements = inRefinements
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<SingleParticleRelionPolishJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: SingleParticleRelionPolishArgs?): SingleParticleRelionPolishData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job

		job.args.next = args
		job.update()

		return job.data()
	}

	override suspend fun get(jobId: String): SingleParticleRelionPolishData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		return job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return SingleParticleRelionPolishJob.args().toJson()
	}
}
