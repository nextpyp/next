package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.nodes.TomographyRelionClass3dNodeConfig
import io.ktor.application.*
import io.ktor.features.BadRequestException


actual class TomographyRelionClass3dService : ITomographyRelionClass3dService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inMovieRefinement: CommonJobData.DataId, args: TomographyRelionClass3dArgs): TomographyRelionClass3dData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val upstreamJob = Job.fromIdOrThrow(inMovieRefinement.jobId)
		val outData = upstreamJob.baseConfig.findOutput(inMovieRefinement.dataId)
			?: throw BadRequestException("unknown upstream output ${inMovieRefinement.dataId}")
		val inData = TomographyRelionClass3dNodeConfig.inputs.find { candidate ->
			NodeConfigs.isCompatibleConnection(
				upstreamJob.baseConfig, outData,
				TomographyRelionClass3dNodeConfig, candidate
			)
		} ?: throw BadRequestException(
			"Relion 3D classification can only follow 3D refinement, Calculate reconstruction, Particle Stack Extraction, Relion 3D initial reference, Relion refinement, or another Relion 3D classification"
		)

		val job = TomographyRelionClass3dJob(userId, projectId)
		job.args.next = args
		if (inData.id == TomographyRelionClass3dNodeConfig.movieRefinementsIn.id) {
			job.inMovieRefinements = inMovieRefinement
		} else {
			job.inMovieRefinement = inMovieRefinement
		}
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<TomographyRelionClass3dJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: TomographyRelionClass3dArgs?): TomographyRelionClass3dData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job

		job.args.next = args
		job.update()

		return job.data()
	}

	override suspend fun get(jobId: String): TomographyRelionClass3dData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		return job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return TomographyRelionClass3dJob.args().toJson()
	}
}
