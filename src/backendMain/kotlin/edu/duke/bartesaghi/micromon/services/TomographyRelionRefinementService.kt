package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.nodes.TomographyRelionRefinementNodeConfig
import io.ktor.application.*
import io.ktor.features.BadRequestException


actual class TomographyRelionRefinementService : ITomographyRelionRefinementService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inMovieRefinement: CommonJobData.DataId, args: TomographyRelionRefinementArgs): TomographyRelionRefinementData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val upstreamJob = Job.fromIdOrThrow(inMovieRefinement.jobId)
		val outData = upstreamJob.baseConfig.findOutput(inMovieRefinement.dataId)
			?: throw BadRequestException("unknown upstream output ${inMovieRefinement.dataId}")
		val inData = TomographyRelionRefinementNodeConfig.inputs.find { candidate ->
			NodeConfigs.isCompatibleConnection(
				upstreamJob.baseConfig, outData,
				TomographyRelionRefinementNodeConfig, candidate
			)
		} ?: throw BadRequestException(
			"Relion refinement can only follow 3D refinement, Calculate reconstruction, Particle Stack Extraction, Relion 3D initial reference, Relion 3D classification, or another Relion refinement"
		)

		// make the job
		val job = TomographyRelionRefinementJob(userId, projectId)
		job.args.next = args
		if (inData.id == TomographyRelionRefinementNodeConfig.movieRefinementsIn.id) {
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
