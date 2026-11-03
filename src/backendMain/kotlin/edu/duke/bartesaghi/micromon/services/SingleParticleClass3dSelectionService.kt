package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.AuthInfo
import edu.duke.bartesaghi.micromon.jobs.Class3dSelectionJobs
import edu.duke.bartesaghi.micromon.jobs.SingleParticleClass3dSelectionJob
import edu.duke.bartesaghi.micromon.jobs.authJob
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.sanitizeExceptions
import io.ktor.application.ApplicationCall


actual class SingleParticleClass3dSelectionService : ISingleParticleClass3dSelectionService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inRefinements: CommonJobData.DataId, args: SingleParticleClass3dSelectionArgs): SingleParticleClass3dSelectionData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val job = SingleParticleClass3dSelectionJob(userId, projectId)
		job.args.next = args
		job.inRefinements = inRefinements
		job.reconcileWithUpstream()
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<SingleParticleClass3dSelectionJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: SingleParticleClass3dSelectionArgs?): SingleParticleClass3dSelectionData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job
		job.args.next = args
		job.update()
		return job.data()
	}

	override suspend fun get(jobId: String): SingleParticleClass3dSelectionData = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return SingleParticleClass3dSelectionJob.args().toJson()
	}

	override suspend fun getClasses(jobId: String): Class3dSelectionCatalog = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job
		if (job.reconcileWithUpstream()) {
			job.update()
		}
		job.catalog()
	}

	override suspend fun getSelection(jobId: String): Class3dSelectionState = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job
		if (job.reconcileWithUpstream()) {
			job.update()
		}
		job.selectionState()
	}

	override suspend fun setSelection(jobId: String, iteration: Int, excludedClassNums: List<Int>): Class3dSelectionState = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Write).job
		job.selection.selectedIteration = iteration
		job.selection.excludedClassNums = excludedClassNums.distinct().sorted()
		if (job.finishedArgValues() != null) {
			job.stale = Class3dSelectionJobs.selectionDiffersFromFinished(job.selection)
		}
		job.update()
		job.writeSelectedClassesFile()
		val jobData = job.data()
		Backend.instance.projectEventListeners.getAll(job.userId, job.projectId)
			.forEach { it.onJobUpdate(jobData) }
		job.selectionState()
	}
}
