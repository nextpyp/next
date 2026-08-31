package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.AuthInfo
import edu.duke.bartesaghi.micromon.jobs.TomographyClassSelectionJob
import edu.duke.bartesaghi.micromon.jobs.authJob
import edu.duke.bartesaghi.micromon.jobs.svaBlockIteration
import edu.duke.bartesaghi.micromon.jobs.svaParams
import edu.duke.bartesaghi.micromon.nodes.SvaFamily
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.pyp.SvaThreefoldedness
import edu.duke.bartesaghi.micromon.sanitizeExceptions
import io.ktor.application.ApplicationCall


actual class TomographyClassSelectionService : ITomographyClassSelectionService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inMovieRefinement: CommonJobData.DataId, args: TomographyClassSelectionArgs): TomographyClassSelectionData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val job = TomographyClassSelectionJob(userId, projectId)
		job.args.next = args
		job.inMovieRefinement = inMovieRefinement
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<TomographyClassSelectionJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: TomographyClassSelectionArgs?): TomographyClassSelectionData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job
		job.args.next = args
		job.update()
		return job.data()
	}

	override suspend fun get(jobId: String): TomographyClassSelectionData = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return TomographyClassSelectionJob.args().toJson()
	}

	override suspend fun getClasses(jobId: String): TomographyClassSelectionClasses = sanitizeExceptions {
		classList(jobId.authJob(ProjectPermission.Read).job, includeFolds = false)
	}

	override suspend fun getClassMetadata(jobId: String): TomographyClassSelectionClasses = sanitizeExceptions {
		classList(jobId.authJob(ProjectPermission.Read).job, includeFolds = true)
	}

	override suspend fun getSelection(jobId: String): ClassSelectionState = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job
		selectionState(job)
	}

	override suspend fun setSelection(jobId: String, excludedClassNums: List<Int>): ClassSelectionState = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Write).job
		job.excludedClassNums = excludedClassNums.distinct().sorted()
		job.syncStaleFromSelection()
		job.update()
		selectionState(job)
	}

	private suspend fun classList(job: TomographyClassSelectionJob, includeFolds: Boolean): TomographyClassSelectionClasses {
		val upstream = job.findUpstream3DAVGJob()
			?: return TomographyClassSelectionClasses("", 0, 0)
		val params = upstream.svaParams()
		val numClasses = params?.numClasses ?: 0
		val occupancies = job.classOccupancies()
		val folds = if (includeFolds) job.classThreefoldedness() else emptyMap()
		val label = SvaThreefoldedness.labelFor(
			SvaThreefoldedness.Scores(folds),
			if (upstream.baseConfig.id == SvaFamily.CLASSIFY_ID) upstream.svaBlockIteration() else 1
		)
		val classes = (1..numClasses).map { classNum ->
			TwoDClassData(
				classNum = classNum,
				numParticles = occupancies[classNum] ?: 0,
				metadata = folds[classNum]?.let { mapOf(label to it) }
					?: emptyMap()
			)
		}
		val displayIteration = if (upstream.baseConfig.id == SvaFamily.CLASSIFY_ID) {
			upstream.svaBlockIteration()
		} else {
			0
		}
		return TomographyClassSelectionClasses(
			upstreamJobId = upstream.idOrThrow,
			numClasses = numClasses,
			numIterations = params?.numIterations ?: 0,
			classes = classes,
			metadataLabels = listOf(label),
			displayIteration = displayIteration
		)
	}

	private fun selectionState(job: TomographyClassSelectionJob): ClassSelectionState {
		val total = job.allClassNums().size
		val excluded = job.excludedClassNums.size.coerceAtMost(total)
		val included = (total - excluded).coerceAtLeast(0)
		val particles = job.selectedParticleCount()
		return ClassSelectionState(
			excludedClassNums = job.excludedClassNums,
			selectionSource = ClassSelectionSource.MANUAL,
			includedCount = included,
			totalCount = total,
			statusMessage = statusMessage(job, included, total),
			stale = job.stale,
			hasFinishedOutput = job.hasFinishedOutput(),
			numParticles = particles
		)
	}

	private fun statusMessage(job: TomographyClassSelectionJob, included: Int, total: Int): String? {
		if (total <= 0) {
			return "No classes found on the upstream Sub-tomogram averaging block"
		}
		if (!job.hasFinishedOutput()) {
			return "Select classes, then run the block to write the particle subset"
		}
		return "$included of $total classes selected"
	}
}
