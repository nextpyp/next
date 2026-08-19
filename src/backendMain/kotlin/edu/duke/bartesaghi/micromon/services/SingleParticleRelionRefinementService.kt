package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionRefinementNodeConfig
import io.ktor.application.ApplicationCall


actual class SingleParticleRelionRefinementService : ISingleParticleRelionRefinementService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inRefinement: CommonJobData.DataId, args: SingleParticleRelionRefinementArgs): SingleParticleRelionRefinementData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val job = SingleParticleRelionRefinementJob(userId, projectId)
		job.args.next = args
		val upstreamJob = Job.fromIdOrThrow(inRefinement.jobId)
		val upstreamOutputType = upstreamJob.baseConfig
			.outputs.find { it.id == inRefinement.dataId }?.type
		when {
			upstreamOutputType == NodeConfig.Data.Type.RelionRefinements
				|| inRefinement.dataId == SingleParticleRelionRefinementNodeConfig.refinementsIn.id ->
				job.inRefinements = inRefinement
			else ->
				job.inRefinement = inRefinement
		}
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<SingleParticleRelionRefinementJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: SingleParticleRelionRefinementArgs?): SingleParticleRelionRefinementData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job

		job.args.next = args
		job.update()

		return job.data()
	}

	override suspend fun get(jobId: String): SingleParticleRelionRefinementData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		return job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return SingleParticleRelionRefinementJob.args().toJson()
	}
}
