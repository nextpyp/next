package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.AuthInfo
import edu.duke.bartesaghi.micromon.jobs.ExtractArtifactKind
import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.jobs.TomographySubvolExtractJob
import edu.duke.bartesaghi.micromon.jobs.authJob
import edu.duke.bartesaghi.micromon.jobs.measureAndRememberArtifactBytes
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.sanitizeExceptions
import io.ktor.application.ApplicationCall


actual class TomographySubvolExtractService : ITomographySubvolExtractService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inMovieRefinement: CommonJobData.DataId, args: TomographySubvolExtractArgs): TomographySubvolExtractData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val job = TomographySubvolExtractJob(userId, projectId)
		job.args.next = args
		job.inMovieRefinement = inMovieRefinement
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<TomographySubvolExtractJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: TomographySubvolExtractArgs?): TomographySubvolExtractData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job
		job.args.next = args
		job.update()
		return job.data()
	}

	override suspend fun get(jobId: String): TomographySubvolExtractData = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return TomographySubvolExtractJob.args().toJson()
	}

	override suspend fun artifactSize(jobId: String): Long = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job
		job.measureAndRememberArtifactBytes(ExtractArtifactKind.TomoSubvols)
	}
}
