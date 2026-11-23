package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.TomographyMissAlignTrainNodeConfig
import io.ktor.application.*
import io.ktor.routing.*
import io.ktor.util.*
import io.ktor.util.pipeline.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.io.path.div


actual class TomographyMissAlignTrainService : ITomographyMissAlignTrainService, Service {

	companion object {

		// pyp sends the fields it knows; tolerate older/newer pyp versions
		private val metricsJson = Json { ignoreUnknownKeys = true }

		/** Decodes what pyp's missalign_tools.collect_missalign_training_metrics builds. */
		fun parseTrainingMetrics(text: String): MissAlignTrainingMetrics =
			metricsJson.decodeFromString(text)

		fun encodeTrainingMetrics(metrics: MissAlignTrainingMetrics): String =
			metricsJson.encodeToString(metrics)

		fun init(routing: Routing) {

			routing.route("kv/node/${TomographyMissAlignTrainNodeConfig.ID}/{jobId}") {

				fun PipelineContext<Unit, ApplicationCall>.authJob(permission: ProjectPermission): AuthInfo<Job> {
					val jobId = call.parameters.getOrFail("jobId")
					return call.authJob(jobId, permission)
				}

				get("train_results") {
					call.respondExceptions {

						val job = authJob(ProjectPermission.Read).job

						val imagePath = job.dir / "train" / "training_loss.svgz"
						ImageType.Svgz.respond(call, imagePath)
							?.respondPlaceholder(call)
					}
				}
			}
		}
	}


	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inTomograms: CommonJobData.DataId, args: TomographyMissAlignTrainArgs): TomographyMissAlignTrainData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val job = TomographyMissAlignTrainJob(userId, projectId)
		job.args.next = args
		job.inTomograms = inTomograms
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<TomographyMissAlignTrainJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: TomographyMissAlignTrainArgs?): TomographyMissAlignTrainData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job

		job.args.next = args
		job.update()

		return job.data()
	}

	override suspend fun get(jobId: String): TomographyMissAlignTrainData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		return job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return TomographyMissAlignTrainJob.args().toJson()
	}

	override suspend fun trainingMetrics(jobId: String): Option<MissAlignTrainingMetrics> = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		// pyp sends these while training runs, see PypService.writeMissAlignTrainingMetrics
		return try {
			job.trainingMetrics().toOption()
		} catch (t: Throwable) {
			// a malformed record shouldn't take down the whole block view
			Backend.log.warn("failed to read MissAlign training metrics for job $jobId", t)
			null.toOption()
		}
	}
}