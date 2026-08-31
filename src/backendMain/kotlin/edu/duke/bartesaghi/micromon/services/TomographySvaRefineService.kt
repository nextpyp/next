package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.AuthInfo
import edu.duke.bartesaghi.micromon.jobs.TomographySvaRefineJob
import edu.duke.bartesaghi.micromon.jobs.authJob
import edu.duke.bartesaghi.micromon.jobs.seedSvaMode
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.sanitizeExceptions
import io.ktor.application.ApplicationCall


actual class TomographySvaRefineService : ITomographySvaRefineService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inData: CommonJobData.DataId, args: TomographySvaArgs): TomographySvaRefineData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val job = TomographySvaRefineJob(userId, projectId)
		job.args.next = args.copy(values = seedSvaMode(args.values, "2"))
		job.movieRefinement = inData
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<TomographySvaRefineJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: TomographySvaArgs?): TomographySvaRefineData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job
		job.args.next = args
		job.update()
		return job.data()
	}

	override suspend fun get(jobId: String): TomographySvaRefineData = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return TomographySvaRefineJob.args().toJson()
	}

	override suspend fun getClasses(jobId: String): TomographyClassSelectionClasses = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job.classList()
	}

	override suspend fun getSelection(jobId: String): SvaClassSelectionState = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job.selectionState()
	}

	override suspend fun setSelection(jobId: String, excludedClassNums: List<Int>): SvaClassSelectionState = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Write).job
		if (job.args.finished == null) {
			job.excludedClassNums = emptyList()
			job.update()
			return job.selectionState()
		}
		job.excludedClassNums = excludedClassNums.distinct().sorted()
		job.update()
		job.writeSelectedClassesFile()
		job.selectionState()
	}
}
