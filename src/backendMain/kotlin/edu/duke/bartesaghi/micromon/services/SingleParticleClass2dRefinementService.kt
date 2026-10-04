package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.SingleParticleClass2dRefinementNodeConfig
import edu.duke.bartesaghi.micromon.pyp.TwoDClasses
import io.ktor.application.*
import io.ktor.features.BadRequestException
import io.ktor.http.*
import io.ktor.response.*
import io.ktor.routing.*
import io.ktor.util.*
import io.ktor.util.pipeline.*
import kotlin.io.path.div
import kotlin.io.path.exists


actual class SingleParticleClass2dRefinementService : ISingleParticleClass2dRefinementService, Service {

	companion object {

		fun init(routing: Routing) {

			routing.route("kv/node/${SingleParticleClass2dRefinementNodeConfig.ID}/{jobId}") {

				fun PipelineContext<Unit, ApplicationCall>.authJob(permission: ProjectPermission): AuthInfo<SingleParticleClass2dRefinementJob> {
					val jobId = call.parameters.getOrFail("jobId")
					return call.authJob(jobId, permission)
				}

				get("relion/logfile.pdf") {
					call.respondExceptions {

						val job = authJob(ProjectPermission.Read).job
						val path = job.dir / "relion" / "Select" / "logfile.pdf"
						if (path.exists()) {
							call.respondFile(path, ContentType.Application.Pdf)
						} else {
							call.respond(HttpStatusCode.NotFound)
						}
					}
				}

				get("relion/Select/split{split}/logfile.pdf") {
					call.respondExceptions {

						val job = authJob(ProjectPermission.Read).job
						val split = call.parameters.getOrFail("split").toIntOrNull()
							?: throw BadRequestException("split must be an integer")
						val path = job.dir / "relion" / "Select" / "split$split" / "logfile.pdf"
						if (path.exists()) {
							call.respondFile(path, ContentType.Application.Pdf)
						} else {
							call.respond(HttpStatusCode.NotFound)
						}
					}
				}
			}
		}
	}

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inRefinement: CommonJobData.DataId, args: SingleParticleClass2dRefinementArgs): SingleParticleClass2dRefinementData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		// make the job
		val job = SingleParticleClass2dRefinementJob(userId, projectId)
		job.args.next = args
		val upstreamJob = Job.fromIdOrThrow(inRefinement.jobId)
		val upstreamOutputType = upstreamJob.baseConfig
			.outputs.find { it.id == inRefinement.dataId }?.type
		when {
			upstreamOutputType == edu.duke.bartesaghi.micromon.nodes.NodeConfig.Data.Type.Refinements
				|| inRefinement.dataId == SingleParticleClass2dRefinementNodeConfig.refinementsIn.id ->
				job.inRefinements = inRefinement
			else ->
				job.inRefinement = inRefinement
		}
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<SingleParticleClass2dRefinementJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: SingleParticleClass2dRefinementArgs?): SingleParticleClass2dRefinementData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job

		// save the new args
		job.args.next = args
		job.update()

		return job.data()
	}

	override suspend fun get(jobId: String): SingleParticleClass2dRefinementData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Read).job

		return job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return SingleParticleClass2dRefinementJob.args().toJson()
	}

	override suspend fun getTwoDClasses(jobId: String): List<TwoDClassesData> = sanitizeExceptions {
		val job = jobId.authJob(ProjectPermission.Read).job
		return TwoDClasses.withLatestParticleCounts(job, TwoDClasses.forJob(job)).map { it.toData() }
	}
}
