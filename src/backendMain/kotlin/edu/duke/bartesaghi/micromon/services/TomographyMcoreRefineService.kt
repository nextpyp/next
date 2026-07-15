package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.TomographyInitialRefineRelionNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyRelionRefinementNodeConfig
import io.ktor.application.*
import io.ktor.features.BadRequestException


actual class TomographyMcoreRefineService : ITomographyMcoreRefineService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inMovieRefinements: CommonJobData.DataId, args: TomographyMcoreRefineArgs): TomographyMcoreRefineData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val upstreamConfigId = Job.fromIdOrThrow(inMovieRefinements.jobId).baseConfig.id
		if (upstreamConfigId != TomographyRelionRefinementNodeConfig.ID
			&& upstreamConfigId != TomographyInitialRefineRelionNodeConfig.ID
		) {
			throw BadRequestException(
				"M-core refinement can only follow Relion refinement or Relion initial refinement"
			)
		}

		val job = TomographyMcoreRefineJob(userId, projectId)
		job.args.next = args
		job.inMovieRefinements = inMovieRefinements
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<TomographyMcoreRefineJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: TomographyMcoreRefineArgs?): TomographyMcoreRefineData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job

		job.args.next = args
		job.update()

		return job.data()
	}

	override suspend fun get(jobId: String): TomographyMcoreRefineData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		return job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return TomographyMcoreRefineJob.args().toJson()
	}
}
