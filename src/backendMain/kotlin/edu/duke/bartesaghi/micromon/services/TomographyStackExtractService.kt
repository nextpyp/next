package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.AuthInfo
import edu.duke.bartesaghi.micromon.jobs.ExtractArtifactKind
import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.jobs.TomographyStackExtractJob
import edu.duke.bartesaghi.micromon.jobs.authJob
import edu.duke.bartesaghi.micromon.jobs.measureAndRememberArtifactBytes
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyStackExtractNodeConfig
import edu.duke.bartesaghi.micromon.sanitizeExceptions
import io.ktor.application.ApplicationCall


actual class TomographyStackExtractService : ITomographyStackExtractService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inMovieRefinement: CommonJobData.DataId, args: TomographyStackExtractArgs): TomographyStackExtractData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val job = TomographyStackExtractJob(userId, projectId)
		job.args.next = args
		val upstreamJob = Job.fromIdOrThrow(inMovieRefinement.jobId)
		val upstreamOutputType = upstreamJob.baseConfig
			.outputs.find { it.id == inMovieRefinement.dataId }?.type
		when {
			upstreamOutputType == NodeConfig.Data.Type.MovieRefinementsClasses
				|| inMovieRefinement.dataId == TomographyStackExtractNodeConfig.movieRefinementsClassesIn.id ->
				job.inMovieRefinementsClasses = inMovieRefinement
			upstreamOutputType == NodeConfig.Data.Type.MovieRefinements
				|| upstreamOutputType == NodeConfig.Data.Type.RelionMovieRefinements
				|| inMovieRefinement.dataId == TomographyStackExtractNodeConfig.movieRefinementsIn.id ->
				job.inMovieRefinements = inMovieRefinement
			else ->
				job.inMovieRefinement = inMovieRefinement
		}
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<TomographyStackExtractJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: TomographyStackExtractArgs?): TomographyStackExtractData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job
		job.args.next = args
		job.update()
		return job.data()
	}

	override suspend fun get(jobId: String): TomographyStackExtractData = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return TomographyStackExtractJob.args().toJson()
	}

	override suspend fun artifactSize(jobId: String): Long = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job
		job.measureAndRememberArtifactBytes(ExtractArtifactKind.TomoStacks)
	}
}
