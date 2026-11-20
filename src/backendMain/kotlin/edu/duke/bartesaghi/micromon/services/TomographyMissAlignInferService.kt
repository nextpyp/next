package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import io.ktor.application.*


actual class TomographyMissAlignInferService : ITomographyMissAlignInferService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(
		userId: String,
		projectId: String,
		inTomograms: CommonJobData.DataId,
		inModel: CommonJobData.DataId?,
		args: TomographyMissAlignInferArgs
	): TomographyMissAlignInferData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val job = TomographyMissAlignInferJob(userId, projectId)
		job.args.next = args
		job.inTomograms = inTomograms
		job.inModel = inModel
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<TomographyMissAlignInferJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: TomographyMissAlignInferArgs?): TomographyMissAlignInferData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job

		job.args.next = args
		job.update()

		return job.data()
	}

	override suspend fun get(jobId: String): TomographyMissAlignInferData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		return job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return TomographyMissAlignInferJob.args().toJson()
	}
}