package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.AuthInfo
import edu.duke.bartesaghi.micromon.jobs.ExtractArtifactKind
import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.jobs.SingleParticleRelionExtractJob
import edu.duke.bartesaghi.micromon.jobs.authJob
import edu.duke.bartesaghi.micromon.jobs.measureAndRememberArtifactBytes
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionExtractNodeConfig
import edu.duke.bartesaghi.micromon.sanitizeExceptions
import io.ktor.application.ApplicationCall


actual class SingleParticleRelionExtractService : ISingleParticleRelionExtractService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inRefinement: CommonJobData.DataId, args: SingleParticleRelionExtractArgs): SingleParticleRelionExtractData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val job = SingleParticleRelionExtractJob(userId, projectId)
		job.args.next = args
		val upstreamJob = Job.fromIdOrThrow(inRefinement.jobId)
		val upstreamOutputType = upstreamJob.baseConfig
			.outputs.find { it.id == inRefinement.dataId }?.type
		when {
			upstreamOutputType == NodeConfig.Data.Type.Refinements
				|| upstreamOutputType == NodeConfig.Data.Type.RelionRefinements
				|| inRefinement.dataId == SingleParticleRelionExtractNodeConfig.refinementsIn.id ->
				job.inRefinements = inRefinement
			else ->
				job.inRefinement = inRefinement
		}
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<SingleParticleRelionExtractJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: SingleParticleRelionExtractArgs?): SingleParticleRelionExtractData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job
		job.args.next = args
		job.update()
		return job.data()
	}

	override suspend fun get(jobId: String): SingleParticleRelionExtractData = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return SingleParticleRelionExtractJob.args().toJson()
	}

	override suspend fun artifactSize(jobId: String): Long = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job
		job.measureAndRememberArtifactBytes(ExtractArtifactKind.SpaParticles)
	}
}
