package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.jobs.AuthInfo
import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.jobs.TomographySvaCenterJob
import edu.duke.bartesaghi.micromon.jobs.authJob
import edu.duke.bartesaghi.micromon.jobs.seedSvaMode
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.nodes.TomographySvaCenterNodeConfig
import edu.duke.bartesaghi.micromon.sanitizeExceptions
import io.ktor.application.ApplicationCall
import io.ktor.features.BadRequestException


actual class TomographySvaCenterService : ITomographySvaCenterService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	override suspend fun addNode(userId: String, projectId: String, inData: CommonJobData.DataId, args: TomographySvaArgs): TomographySvaCenterData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authProjectOrThrow(ProjectPermission.Write, userId, projectId)

		val upstreamJob = Job.fromIdOrThrow(inData.jobId)
		val outData = upstreamJob.baseConfig.findOutput(inData.dataId)
			?: throw BadRequestException("unknown upstream output ${inData.dataId}")
		val allowed = TomographySvaCenterNodeConfig.inputs.any { candidate ->
			NodeConfigs.isCompatibleConnection(
				upstreamJob.baseConfig, outData,
				TomographySvaCenterNodeConfig, candidate
			)
		}
		if (!allowed) {
			throw BadRequestException("STA centering can only follow Sub-volume Extraction")
		}

		val job = TomographySvaCenterJob(userId, projectId)
		job.args.next = args.copy(values = seedSvaMode(args.values, "0"))
		job.movieRefinement = inData
		job.create()

		return job.data()
	}

	private fun String.authJob(permission: ProjectPermission): AuthInfo<TomographySvaCenterJob> =
		authJob(this, permission)

	override suspend fun edit(jobId: String, args: TomographySvaArgs?): TomographySvaCenterData = sanitizeExceptions {

		val job = jobId.authJob(ProjectPermission.Write).job
		job.args.next = args
		job.update()
		return job.data()
	}

	override suspend fun get(jobId: String): TomographySvaCenterData = sanitizeExceptions {
		jobId.authJob(ProjectPermission.Read).job.data()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		return TomographySvaCenterJob.args().toJson()
	}
}
