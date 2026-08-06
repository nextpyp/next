package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyMcoreRefineNodeConfig
import io.ktor.application.*
import io.ktor.features.BadRequestException


actual class TomographyRelionRefinementService : ITomographyRelionRefinementService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inMovieRefinement: CommonJobData.DataId, args: TomographyRelionRefinementArgs): TomographyRelionRefinementData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val upstreamJob = Job.fromIdOrThrow(inMovieRefinement.jobId)
		if (upstreamJob.baseConfig.id == TomographyMcoreRefineNodeConfig.ID) {
			throw BadRequestException("Relion refinement cannot follow M-core refinement")
		}

		// make the job
		val job = TomographyRelionRefinementJob(userId, projectId)
		job.args.next = args
		val upstreamOutputType = upstreamJob.baseConfig
			.outputs.find { it.id == inMovieRefinement.dataId }?.type
		if (upstreamOutputType == NodeConfig.Data.Type.RelionMovieRefinements
			|| upstreamOutputType == NodeConfig.Data.Type.MovieRefinements
		) {
			job.inMovieRefinements = inMovieRefinement
		} else {
			job.inMovieRefinement = inMovieRefinement
		}
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<TomographyRelionRefinementJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: TomographyRelionRefinementArgs?): TomographyRelionRefinementData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job

		// save the new args
		job.args.next = args
		job.update()

		return job.data()
	}

	override suspend fun get(jobId: String): TomographyRelionRefinementData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		return job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return TomographyRelionRefinementJob.args().toJson()
	}
}
