package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.AuthInfo
import edu.duke.bartesaghi.micromon.jobs.SingleParticleClassSelectionJob
import edu.duke.bartesaghi.micromon.jobs.authJob
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.pyp.TwoDClasses
import edu.duke.bartesaghi.micromon.sanitizeExceptions
import io.ktor.application.ApplicationCall


actual class SingleParticleClassSelectionService : ISingleParticleClassSelectionService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inRefinements: CommonJobData.DataId, args: SingleParticleClassSelectionArgs): SingleParticleClassSelectionData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val job = SingleParticleClassSelectionJob(userId, projectId)
		job.args.next = args
		job.inRefinements = inRefinements
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<SingleParticleClassSelectionJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: SingleParticleClassSelectionArgs?): SingleParticleClassSelectionData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job
		job.args.next = args
		job.update()
		return job.data()
	}

	override suspend fun get(jobId: String): SingleParticleClassSelectionData = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return SingleParticleClassSelectionJob.args().toJson()
	}

	override suspend fun getTwoDClasses(jobId: String): List<TwoDClassesData> = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job
		job.loadAutomaticSelectionIfNeeded()
		val upstream = job.findUpstreamClass2dJob()
			?: return emptyList()
		return TwoDClasses.withLatestParticleCounts(upstream, TwoDClasses.forJob(upstream)).map { raw ->
			val withMeta = raw
			val scored = if (job.hasFinishedOutput()) {
				job.applyScores(withMeta.classes)
			} else {
				withMeta.classes
			}
			withMeta.copy(classes = scored).toData()
		}
	}

	override suspend fun getSelection(jobId: String): ClassSelectionState = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job
		job.loadAutomaticSelectionIfNeeded()
		job.ensureSelectedParticlesStar()
		selectionState(job)
	}

	override suspend fun setSelection(jobId: String, excludedClassNums: List<Int>): ClassSelectionState = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Write).job
		job.excludedClassNums = excludedClassNums.distinct().sorted()
		if (job.splitIndexes().size <= 1) {
			job.excludedBySplit = emptyMap()
		} else {
			job.setExcludedForSplit(1, excludedClassNums)
		}
		job.selectionSource = ClassSelectionSource.MANUAL
		job.syncStaleFromSelection()
		job.update()
		job.writeSelectedClassesFile()
		notifyJobUpdate(job)
		selectionState(job)
	}

	override suspend fun setSelectionForSplit(jobId: String, splitIndex: Int, excludedClassNums: List<Int>): ClassSelectionState = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Write).job
		job.setExcludedForSplit(splitIndex, excludedClassNums)
		job.selectionSource = ClassSelectionSource.MANUAL
		job.syncStaleFromSelection()
		job.update()
		job.writeSelectedClassesFile()
		notifyJobUpdate(job)
		selectionState(job)
	}

	override suspend fun restoreSelection(jobId: String): ClassSelectionState = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Write).job
		job.restoreAutomaticSelection()
		job.writeSelectedClassesFile()
		notifyJobUpdate(job)
		selectionState(job)
	}

	private suspend fun notifyJobUpdate(job: SingleParticleClassSelectionJob) {
		val jobData = job.data()
		Backend.instance.projectEventListeners.getAll(job.userId, job.projectId)
			.forEach { it.onJobUpdate(jobData) }
	}

	private fun selectionState(job: SingleParticleClassSelectionJob): ClassSelectionState {
		val splits = job.splitIndexes()
		val total = if (splits.size > 1) {
			job.allClassNums().size * splits.size
		} else {
			job.allClassNums().size
		}
		val included = job.selectedClassNums().size.coerceAtMost(total)
		return ClassSelectionState(
			excludedClassNums = job.excludedClassNums,
			selectionSource = job.selectionSource,
			includedCount = included,
			totalCount = total,
			statusMessage = statusMessage(job, included, total),
			stale = job.stale,
			hasFinishedOutput = job.hasFinishedOutput(),
			numParticles = job.selectedParticleCount(),
			excludedBySplit = job.excludedBySplit,
			splitIndexes = splits
		)
	}

	private fun statusMessage(job: SingleParticleClassSelectionJob, included: Int, total: Int): String? {
		if (!job.hasFinishedOutput()) {
			return "Run the block to apply class selection"
		}
		if (total <= 0) {
			return when (job.selectionSource) {
				ClassSelectionSource.MANUAL -> "Manual selection saved. Run the block to write the particle subset."
				else -> "No 2D class averages on the upstream job. This run is particle-only."
			}
		}
		return when (job.selectionSource) {
			ClassSelectionSource.RANKER ->
				"Auto-selected by class ranker (threshold ${job.rankerThreshold()})"
			ClassSelectionSource.METADATA ->
				"Auto-selected by metadata values"
			ClassSelectionSource.FILAMENTS ->
				"Auto-selected by filament dendrogram"
			ClassSelectionSource.MANUAL ->
				"Manual selection"
			else -> null
		}
	}
}
