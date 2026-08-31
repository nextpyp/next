package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.AuthInfo
import edu.duke.bartesaghi.micromon.jobs.TomographySvaClassifyJob
import edu.duke.bartesaghi.micromon.jobs.authJob
import edu.duke.bartesaghi.micromon.jobs.seedSvaMode
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.sanitizeExceptions
import io.ktor.application.ApplicationCall


actual class TomographySvaClassifyService : ITomographySvaClassifyService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inData: CommonJobData.DataId, args: TomographySvaArgs): TomographySvaClassifyData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val job = TomographySvaClassifyJob(userId, projectId)
		job.args.next = args.copy(values = seedSvaMode(args.values, "1"))
		job.movieRefinement = inData
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<TomographySvaClassifyJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: TomographySvaArgs?): TomographySvaClassifyData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job
		job.args.next = args
		job.update()
		return job.data()
	}

	override suspend fun get(jobId: String): TomographySvaClassifyData = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return TomographySvaClassifyJob.args().toJson()
	}

	override suspend fun getClasses(jobId: String): TomographyClassSelectionClasses = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job.classList()
	}

	override suspend fun getClassMetadata(jobId: String): TomographyClassSelectionClasses = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job.classMetadata()
	}

	override suspend fun getSelection(jobId: String): SvaClassSelectionState = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job.selectionState()
	}

	override suspend fun setSelection(jobId: String, excludedClassNums: List<Int>, referenceClassNum: Int?): SvaClassSelectionState = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Write).job
		if (job.args.finished == null) {
			job.excludedClassNums = emptyList()
			job.referenceClassNum = null
			job.update()
			return job.selectionState()
		}
		job.excludedClassNums = excludedClassNums.distinct().sorted()
		val included = job.selectedClassNums()
		job.referenceClassNum = referenceClassNum?.takeIf { it in included }
			?: included.minOrNull()
		job.update()
		job.writeSelectedClassesFile()
		job.selectionState()
	}
}
