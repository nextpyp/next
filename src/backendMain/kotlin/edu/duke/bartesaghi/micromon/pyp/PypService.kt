package edu.duke.bartesaghi.micromon.pyp

import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.mongodb.client.model.Updates.set
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.cluster.*
import edu.duke.bartesaghi.micromon.files.*
import edu.duke.bartesaghi.micromon.jobs.*
import edu.duke.bartesaghi.micromon.linux.EnvVar
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.SavedParticles
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.sessions.SingleParticleSession
import edu.duke.bartesaghi.micromon.sessions.TomographySession
import io.ktor.features.*
import io.ktor.routing.Routing
import org.slf4j.LoggerFactory
import java.time.Instant
import java.text.NumberFormat
import java.util.Locale


private fun formatMapDensity(value: Double): String =
	when {
		!value.isFinite() -> "nan"
		value == 0.0 -> "0"
		else -> String.format(Locale.US, "%.4g", value)
	}

private fun formatHelicalSymmetry(metadata: ObjectNode): String {
	val rise = metadata.getDouble("helical_rise") ?: return ""
	val twist = metadata.getDouble("helical_twist") ?: return ""
	val prefix = if (metadata.path("helical_refined").asBoolean(false)) "Refined rise" else "Rise"
	return "$prefix ${formatMapDensity(rise)} Å, twist ${formatMapDensity(twist)}°"
}

/**
 * Parse pyp's `missalign_loss` tilt-series metadata
 * (`{improvement, final, steps, iterations: [{iteration, label, initial, final, steps}]}`).
 */
internal fun parseMissAlignLoss(node: ObjectNode): MissAlignLoss {
	val iterations = node.getArray("iterations")
		?.let { array ->
			array.indices().map { i ->
				val entry = array.getObjectOrThrow(i, "missalign_loss.iterations")
				MissAlignLossIteration(
					iteration = entry.getIntOrThrow("iteration"),
					label = entry.getString("label") ?: "",
					initialLoss = entry.getDoubleOrThrow("initial"),
					finalLoss = entry.getDoubleOrThrow("final"),
					steps = entry.getInt("steps") ?: 0
				)
			}
		}
		?: emptyList()
	return MissAlignLoss(
		improvement = node.getDoubleOrThrow("improvement"),
		finalLoss = node.getDoubleOrThrow("final"),
		steps = node.getInt("steps") ?: iterations.sumOf { it.steps },
		iterations = iterations
	)
}


// this warning is incorrect here, the linter is probably confused by the reflection
@Suppress("RedundantSuspendModifier")
object PypService {

	private val log = LoggerFactory.getLogger("PypService")


	fun init(routing: Routing) {
		JsonRpc.init(
			routing,
			endpoint = "pyp",
			methods = mapOf(
				"ping" to ::ping,
				// NOTE: these are named "slurm_x" for historical reasons
				"slurm_started" to ::clusterJobStarted,
				"slurm_ended" to ::clusterJobEnded,
				"failed" to ::clusterJobFailed,
				"slurm_sbatch" to ::submitClusterJob,
				"write_parameters" to ::writeParameters,
				"write_micrograph" to ::writeMicrograph,
				"write_reconstruction" to ::writeReconstruction,
				"write_tiltseries" to ::writeTiltSeries,
				"write_refinement" to ::writeRefinement,
				"write_tomo_drgn_convergence" to ::writeTomoDrgnConvergence,
				"write_missalign_training_metrics" to ::writeMissAlignTrainingMetrics,
				"write_refinement_bundle" to ::writeRefinementBundle,
				"write_classes" to ::writeClasses,
				"write_particle_count" to ::writeParticleCount,
				"write_block_summary" to ::writeBlockSummary,
				"log" to ::log
			)
		)
	}

	// mostly just for testing
	suspend fun ping(params: ObjectNode): JsonRpcResponse {

		return JsonRpcSuccess(JsonRpc.nodes.textNode("pong"))
	}

	suspend fun clusterJobStarted(params: ObjectNode): JsonRpcResponse {

		Cluster.started(
			params.getStringOrThrow("webid"),
			params.getInt("arrayid")
		)

		return JsonRpcSuccess()
	}

	suspend fun clusterJobEnded(params: ObjectNode): JsonRpcResponse {

		Cluster.ended(
			params.getStringOrThrow("webid"),
			params.getInt("arrayid"),
			params.get("exit_code")
				?.takeIf { it.isIntegralNumber }
				?.intValue()
		)

		return JsonRpcSuccess()
	}

	suspend fun clusterJobFailed(params: ObjectNode): JsonRpcResponse {

		val clusterJobId = params.getStringOrThrow("webid")
		val arrayId = params.getInt("arrayid")

		ClusterJob.get(clusterJobId)
			?.pushFailure(ClusterJob.FailureEntry(), arrayId)

		return JsonRpcSuccess()
	}

	suspend fun submitClusterJob(params: ObjectNode): JsonRpcResponse {

		// look up the parent cluster job info
		val parent = ClusterJob.get(params.getStringOrThrow("webid"))
			?: return JsonRpcFailure("unrecognized webid")

		// if the parent job was canceled, don't allow the new submission
		if (parent.getLog()?.wasCanceled() == true) {
			return JsonRpcFailure("Cluster job can't be submitted because parent job was canceled.")
		}

		val clusterName = params.getStringOrThrow("cluster_name")
		val jobType = params.getString("type")

		// submit the new job to the cluster
		val clusterJob = ClusterJob(
			osUsername = parent.osUsername,
			userProperties = parent.userProperties,
			containerId = parent.containerId,
			ownerId = parent.ownerId,
			ownerListener = parent.ownerListener,
			webName = params.getStringOrThrow("web_name"),
			clusterName = clusterName,
			commands = params.getObjectOrThrow("commands").let { commands ->
				when (val type = commands.getStringOrThrow("type")) {

					"script" -> CommandsScript(
						commands.getStringsOrThrow("commands"),
						commands.getString("params"),
						commands.getInt("array_size"),
						commands.getInt("bundle_size")
					)

					"grid" -> CommandsGrid(
						commands.getArrayOrThrow("commands").let { array ->
							array.indices().map { i ->
								array.getStringsOrThrow(i, "grid commands")
							}
						},
						commands.getInt("bundle_size")
					)

					else -> throw BadRequestException("invalid commands type: $type")
				}
			},
			dir = params.getStringOrThrow("dir").toPath(),
			env = params.getArrayOrThrow("env").let { vars ->
				vars.indices().map { i ->
					val (name, value) = vars.getStringsOrThrow(i, "env[$i]")
					EnvVar(name, value)
				}
			},
			args = params.getStrings("args") ?: emptyList(),
			deps = params.getStrings("deps") ?: emptyList(),
			type = jobType,
			template = clusterTemplateForChildJob(parent, jobType, clusterName),
			loginId = parent.loginId,
			containerPath = parent.containerPath,
			codePath = parent.codePath
		)
		val clusterJobId = try {
			clusterJob.submit()
		} catch (ex: ClusterJob.LaunchFailedException) {
			return JsonRpcFailure("Cluster job submission failed:\n${ex.reason}:\n${ex.console.joinToString("\n")}")
		}

		if (clusterJobId == null) {
			return JsonRpcFailure("Cluster job submission was canceled")
		}

		// return the id, to use for dependencies
		return JsonRpcSuccess(JsonRpc.nodes.textNode(clusterJobId))
	}

	suspend fun writeParameters(params: ObjectNode): JsonRpcResponse {

		// lookup the job owner
		val clusterJob = ClusterJob.get(params.getStringOrThrow("webid"))
			?: return JsonRpcFailure("invalid webid")
		val owner = clusterJob.findOwnerOrThrow()

		log.debug("writeParameters: {}", owner)

		/* parse the inputs, PYP sends something like:
			"webid" : "eFZHeeCNEQJp5W2B",
			"parameter_id" : "sp-preprocessing-eFZHdEHe66FQQNp8",
			"parameters" : {
				"scope_pixel" : 1.0,
				"scope_voltage" : 300.0,
				...
			}
		 */
		// NOTE: I don't think we need the parameter_id, it seems to be redundant if we already have the webid
		val pypParams = params.getObjectOrThrow("parameters")
		val values = ArgValues(Backend.instance.pypArgs)
		// pyp filters against its own pyp_config.toml, which can be newer or older than the
		// website's copy. Skip what we can't take instead of dropping the whole save, so one
		// stale parameter doesn't leave the block with no parameters at all.
		val skipped = ArrayList<String>()
		for (key in pypParams.fieldNames()) {
			val arg = values.args.arg(key)
			if (arg == null) {
				skipped.add(key)
				continue
			}
			try {
				values[arg] = when (arg.type) {
					is ArgType.TBool -> pypParams.getBool(key)
					is ArgType.TEnum -> pypParams.getString(key)
					is ArgType.TFloat -> pypParams.getDouble(key)
					is ArgType.TFloat2 -> pypParams.getArray(key)?.let { array ->
						array.getDoubleOrThrow(0, key) to array.getDoubleOrThrow(1, key)
					}
					is ArgType.TInt -> pypParams.getInt(key)
					is ArgType.TPath -> pypParams.getString(key)
					is ArgType.TStr -> pypParams.getString(key)
				}
			} catch (t: Throwable) {
				skipped.add("$key (${t.message ?: t::class.simpleName})")
			}
		}
		if (skipped.isNotEmpty()) {
			log.warn("writeParameters: {} skipped parameters not accepted by the website's pyp_config.toml: {}", owner, skipped.joinToString(", "))
		}

		// update the database
		Database.instance.parameters.writeParams(owner.id, values)

		// notify any listening clients
		when (owner) {

			is ClusterJobOwner.Job -> {
				when (val job = owner.job) {

					is SingleParticleCoarseRefinementJob,
					is SingleParticleInitialRefineRelionJob,
					is SingleParticleRelionClass3dJob,
					is SingleParticleRelionRefinementJob,
					is SingleParticleFineRefinementJob,
					is SingleParticleFlexibleRefinementJob,
					is TomographyRelionRefinementJob,
					is TomographyRelionClass3dJob,
					is TomographyInitialRefineRelionJob,
					is TomographyMcoreRefineJob,
					is SingleParticleMcoreRefineJob,
					is TomographyReferenceFreeRefinementJob,
					is TomographyReferenceBasedRefinementJob,
					is TomographyNewCoarseRefinementJob,
					is TomographyNewCoarseClassificationJob,
					is TomographyCoarseRefinementJob,
					is TomographyFineRefinementJob,
					is TomographyMovieCleaningJob,
					is TomographyFlexibleRefinementJob,
					is TomographyAfterFlexibleRefinementJob -> RefinementJobs.eventListeners.sendParams(job.idOrThrow, values)

					is Tomography3DAVGJob,
					is TomographySvaCenterJob,
					is TomographySvaClassifyJob,
					is TomographySvaRefineJob,
					is TomographySvaMraJob -> {
						val jobData = job.data()
						Backend.instance.projectEventListeners.getAll(job.userId, job.projectId)
							.forEach { it.onJobUpdate(jobData) }
					}

					// forward parameter updates to any micrograph/tilt-series block listening for real-time updates
					// (e.g. preprocessing, picking, denoising, segmentation, prismpyp, particles train/eval, ...)
					is MicrographsJob -> job.eventListeners.sendParams(job.idOrThrow, values)
					is TiltSeriesesJob -> job.eventListeners.sendParams(job.idOrThrow, values)

					else -> Unit // ignore other jobs
				}
			}

			is ClusterJobOwner.Session -> {
				owner.session.type.events.getListeners(owner.id)
					.forEach { it.onParams?.invoke(values) }
			}
		}

		return JsonRpcSuccess()
	}

	suspend fun writeMicrograph(params: ObjectNode): JsonRpcResponse {

		// lookup the job owner
		val clusterJob = ClusterJob.get(params.getStringOrThrow("webid"))
			?: return JsonRpcFailure("invalid webid")
		val owner = clusterJob.findOwnerOrThrow()

		log.debug("writeMicrograph: {}", owner)

		// parse the inputs
		// NOTE: all these inputs are always sent by pyp
		val ctf = CTF.from(params.getArrayOrThrow("ctf"))
		val xf = XF.from(params.getArrayOrThrow("xf"))
		val avgrot = AVGROT.from(params.getArrayOrThrow("avgrot"))

		val particles = params.getArray("boxx")
			?.let { boxx ->

				if (owner is ClusterJobOwner.SessionExport) {
					return JsonRpcFailure("Can't write micrograph for session export")
				}

				// pyp doesn't send size info with the particle coords, so lookup the radius (in unbinned coords) from the pyp arguments
				val detectRad = particleDetectRadA(owner)
					?: return JsonRpcFailure("can't import boxx particles: pyp parameters have no detect_rad or detect2d_rad")
				val dims = ctf.imageDims()
				val r = detectRad.toUnbinned(dims)

				SavedParticles(
					version = ParticlesVersion.Unbinned,
					saved = boxx.indices().associate { i ->

						val jsonParticle = boxx.getArrayOrThrow(i, "Particles coordinates")

						// read the x,y coords
						// NOTE: w,h components have no information and are always zero
						// NOTE: these particles come from pyp in unbinned coordinates
						val x = ValueUnbinnedI(jsonParticle.getNumberAsIntOrThrow(0, "Particles coordinates [$i].x"))
						val y = ValueUnbinnedI(jsonParticle.getNumberAsIntOrThrow(1, "Particles coordinates [$i].y"))

						val particleId = i + 1

						particleId to Particle2D(x, y, r)
					}
				)
			}

		// update the database
		val micrographId = params.getStringOrThrow("micrograph_id")
		Database.instance.micrographs.write(owner.id, micrographId) {
			set("jobId", owner.id)
			set("micrographId", micrographId)
			set("timestamp", Instant.now().toEpochMilli())
			set("particleCount", particles?.size)
			set("ctf", ctf.toDoc())
			set("xf", xf.toDoc())
		}
		Database.instance.micrographsAvgRot.write(owner.id, micrographId, avgrot)

		if (particles != null) {
			val list = ParticlesList.autoParticles2D(owner.id)
			Database.instance.particleLists.createIfNeeded(list)
			Database.instance.particles.importParticles2D(list.ownerId, list.name, micrographId, particles)
		}

		log.debug("writeMicrograph: {}: id={}, particles={}", owner, micrographId, particles?.size?.toString() ?: "none")

		when (owner) {

			is ClusterJobOwner.Job -> {

				// update the job with the newest micrograph id
				when (val job = owner.job) {
					is MicrographsJob -> {

						Database.instance.jobs.update(owner.id,
							set("latestMicrographId", micrographId)
						)
						job.latestMicrographId = micrographId

						// refresh diagram block thumbnails and micrograph counts
						Backend.instance.projectEventListeners.getAll(job.userId, job.projectId)
							.forEach { it.onJobUpdate(job.data()) }

						// notify any listening clients
						job.eventListeners.sendMicrograph(owner.id, micrographId)
					}
				}
			}

			is ClusterJobOwner.Session -> {

				Database.instance.sessions.markListStatsStale(owner.id)

				// notify any listening clients
				SingleParticleSession.events.getListeners(owner.id)
					.forEach { it.onMicrograph?.invoke(micrographId) }
			}
		}

		return JsonRpcSuccess()
	}

	suspend fun writeReconstruction(params: ObjectNode): JsonRpcResponse {

		// lookup the job owner
		val clusterJob = ClusterJob.get(params.getStringOrThrow("webid"))
			?: return JsonRpcFailure("invalid webid")
		val owner = clusterJob.findOwnerOrThrow()

		log.debug("writeReconstruction: {}", owner)

		// parse micrograph params and update the database
		val reconstructionId = params.getStringOrThrow("reconstruction_id")
		val classNum = params.getIntOrThrow("class_num")
		val iteration = params.getIntOrThrow("iteration")
		val fsc = params.getArrayOrThrow("fsc")
		val metadata = ReconstructionMetaData.fromJson(params.getObjectOrThrow("metadata"))
		val plots = ReconstructionPlots.fromJson(params.getObjectOrThrow("plots"))

		Database.instance.reconstructions.write(owner.id, reconstructionId) {
			set("jobId", owner.id)
			set("reconstructionId", reconstructionId)
			set("timestamp", Instant.now().toEpochMilli())
			set("classNum", classNum)
			set("iteration", iteration)
			set("metadata", metadata.toDoc())
			set("fsc", fsc.toListOfListOfDoubles())
			set("plots", plots.toDoc())
		}

		log.debug("writeReconstruction: {}: id={}, iter={}, class={}", owner, reconstructionId, iteration, classNum)

		when (owner) {

			is ClusterJobOwner.Job -> {

				// update the job with the newest reconstruction info
				val formatter = NumberFormat.getIntegerInstance(Locale.US)
				val particlesUsed = formatter.format(metadata.particlesUsed.toInt())
				val particlesTotal = formatter.format(metadata.particlesTotal.toInt())
				val job = Job.fromIdOrThrow(owner.job.idOrThrow)
				val mapMetadata = params.getObjectOrThrow("metadata")
				if (job is ImageHandlerStatus) {
					job.latestReconstructionId = reconstructionId
					job.mapSize = mapMetadata.getString("map_size").orEmpty()
					val densityMin = mapMetadata.getDouble("density_min")
					val densityMax = mapMetadata.getDouble("density_max")
					job.densityRange = if (densityMin != null && densityMax != null) {
						"Density ${formatMapDensity(densityMin)} to ${formatMapDensity(densityMax)}"
					} else {
						""
					}
				}
				if (job is HelixToolboxStatus) {
					job.helicalSymmetry = formatHelicalSymmetry(mapMetadata)
				}
				val jobInfoString = when {
					job is ImageHandlerStatus -> null
					(job is TomographyMcoreRefineJob || job is SingleParticleMcoreRefineJob) && metadata.sigma > 0 ->
						"Iteration $iteration: $particlesUsed particles, ${"%.1f".format(metadata.sigma)} A"
					job is SingleParticleHelixInimodel2dJob ->
						"Iteration $iteration: $particlesUsed classes"
					job is TomographyRelionRefinementJob
						|| job is TomographyRelionClass3dJob
						|| job is TomographyInitialRefineRelionJob
						|| job is SingleParticleInitialRefineRelionJob
						|| job is SingleParticleRelionClass3dJob
						|| job is SingleParticleRelionRefinementJob
						|| job is SingleParticleMcoreRefineJob ->
						"Iteration $iteration: $particlesUsed from $particlesTotal particles"
					else ->
						"Iteration $iteration: $particlesUsed from $particlesTotal projections"
				}
				val jobUpdates = mutableListOf(
					set("latestReconstructionId", reconstructionId),
				)
				if (job is ImageHandlerStatus) {
					jobUpdates.add(set("mapSize", job.mapSize.orEmpty()))
					jobUpdates.add(set("densityRange", job.densityRange.orEmpty()))
				}
				if (job is HelixToolboxStatus) {
					jobUpdates.add(set("helicalSymmetry", job.helicalSymmetry.orEmpty()))
				}
				if (job !is ImageHandlerStatus && jobInfoString != null) {
					// TODO: we should store structured data in the database, and do presentation formatting in the UI
					jobUpdates.add(set("jobInfoString", jobInfoString))
				}
				Database.instance.jobs.update(owner.id, jobUpdates)

				// update the job on the client
				// (reload the job so it gets the latest reconstruction we just wrote)
				val jobData = job.data()
				Backend.instance.projectEventListeners.getAll(job.userId, job.projectId)
					.forEach { it.onJobUpdate(jobData) }

				// notify any listening clients
				RefinementJobs.eventListeners.sendReconstruction(owner.id, reconstructionId)
			}

			is ClusterJobOwner.Session -> {

				// TODO: notify any listening clients
				// ! Need to figure out if it's a SingleParticle or Tomography Session...
			}
		}

		return JsonRpcSuccess()
	}

	suspend fun writeTiltSeries(params: ObjectNode): JsonRpcResponse {

		// lookup the job/session
		val clusterJob = ClusterJob.get(params.getStringOrThrow("webid"))
			?: return JsonRpcFailure("invalid webid")
		val owner = clusterJob.findOwnerOrThrow()

		log.debug("writeTiltSeries: {}", owner)

		// parse the inputs, everything is basically optional now
		val ctf = params.getArray("ctf")?.let { CTF.from(it) }
		val xf = params.getArray("xf")?.let { XF.from(it) }
		val avgrot = params.getArray("avgrot")?.let { AVGROT.from(it) }
		val metadata = params.getObject("metadata")
		val dmd = metadata
			?.takeIf { it.has("drift") }
			?.let { DMD.from(it) }

		fun ArrayNode.readParticles(): SavedParticles<Particle3D> =
			SavedParticles(
				version = ParticlesVersion.Unbinned,
				saved = indices().associate { i ->
					val jsonParticle = getArrayOrThrow(i, "Particles coordinates")
					val particleId = i + 1
					// NOTE: these particles come from pyp in unbinned coordinates
					val particle = Particle3D(
						x = ValueUnbinnedI(jsonParticle.getNumberAsIntOrThrow(0, "Particles coordinates [$i].x")),
						y = ValueUnbinnedI(jsonParticle.getNumberAsIntOrThrow(1, "Particles coordinates [$i].y")),
						z = ValueUnbinnedI(jsonParticle.getNumberAsIntOrThrow(2, "Particles coordinates [$i].z")),
						r = ValueUnbinnedF(jsonParticle.getDoubleOrThrow(3, "Particles coordinates [$i].radius")),
					)
					particleId to particle
				}
			)
		fun ArrayNode.readThresholds(): Map<Int,Int> =
			indices().associate { i ->
				val virionId = i + 1
				val threshold = getArrayOrThrow(i, "Particles coordinates")
					.get(4)
					?.takeIf { it.isNumber }
					?.intValue()
					?: 1 // if pyp doesn't send a threshold, pick a default
				virionId to threshold
			}
		val virionsAndThresholds = metadata
			?.getArray("virion_coordinates")
			?.let { it.readParticles() to it.readThresholds() }
		val particles = metadata
			?.getArray("spike_coordinates")
			?.readParticles()
		val particleThresholds = metadata
			?.getArray("spike_coordinates")
			?.readThresholds()
		log.debug("tilt series metadata keys: {}", metadata?.fieldNames()?.asSequence()?.toList())

		// MissAlign (infer) only: per-iteration optimization loss.
		// Optional and non-fatal: a malformed payload must not lose the rest of the tilt series.
		val missAlignLoss = metadata
			?.getObject("missalign_loss")
			?.let { node ->
				try {
					parseMissAlignLoss(node)
				} catch (t: Throwable) {
					log.warn("ignoring malformed missalign_loss for tilt series: {}", t.message)
					null
				}
			}

		// update the database
		val tiltSeriesId = params.getStringOrThrow("tiltseries_id")
		Database.instance.tiltSeries.write(owner.id, tiltSeriesId) {
			set("jobId", owner.id)
			set("tiltSeriesId", tiltSeriesId)
			set("timestamp", Instant.now().toEpochMilli())
			particles?.let { set("particleCount", it.size) }
			virionsAndThresholds?.let { (virions, _) -> set("virionCount", virions.size) }
			ctf?.let { set("ctf", it.toDoc()) }
			xf?.let { set("xf", it.toDoc()) }
			missAlignLoss?.let { set("missAlignLoss", it.toDoc()) }
		}
		avgrot?.let { Database.instance.tiltSeriesAvgRot.write(owner.id, tiltSeriesId, it) }
		dmd?.let { Database.instance.tiltSeriesDriftMetadata.write(owner.id, tiltSeriesId, it) }

		virionsAndThresholds?.let { (virions, thresholds) ->
			val list = ParticlesList.autoVirions(owner.id)
			Database.instance.particleLists.createIfNeeded(list)
			Database.instance.particles.importParticles3D(list.ownerId, list.name, tiltSeriesId, virions)
			Database.instance.particles.importThresholds(list.ownerId, list.name, tiltSeriesId, thresholds)
		}
		if (particles != null) {
			val list = ParticlesList.autoParticles3D(owner.id)
			Database.instance.particleLists.createIfNeeded(list)
			Database.instance.particles.importParticles3D(list.ownerId, list.name, tiltSeriesId, particles)
			if (particleThresholds != null) {
				Database.instance.particles.importThresholds(list.ownerId, list.name, tiltSeriesId, particleThresholds)
			}
		}

		log.debug("writeTiltSeries: {}: id={}, virions={}, virionThresholds={}, particles={}, particleThresholds={}",
			owner, tiltSeriesId,
			virionsAndThresholds?.first?.size?.toString() ?: "none",
			virionsAndThresholds?.second?.size?.toString() ?: "none",
			particles?.size?.toString() ?: "none",
			particleThresholds?.size?.toString() ?: "none"
		)

		when (owner) {

			is ClusterJobOwner.Job -> {

				// update the job with the newest tilt series id
				when (val job = owner.job) {
					is TiltSeriesesJob -> {

						// update the latest tilt series
						val isFirstTiltSeries = job.latestTiltSeriesId == null
						Database.instance.jobs.update(owner.id,
							set("latestTiltSeriesId", tiltSeriesId)
						)
						job.latestTiltSeriesId = tiltSeriesId

						// send the update to the clients, if needed
						if (isFirstTiltSeries) {
							Backend.instance.projectEventListeners.getAll(job.userId, job.projectId)
								.forEach { it.onJobUpdate(job.data()) }
						}

						// notify any listening clients
						job.eventListeners.sendTiltSeries(job.idOrThrow, tiltSeriesId)
					}
				}
			}

			is ClusterJobOwner.Session -> {

				Database.instance.sessions.markListStatsStale(owner.id)

				// notify any listening clients
				TomographySession.events.getListeners(owner.id)
					.forEach { it.onTiltSeries?.invoke(tiltSeriesId) }
			}
		}

		return JsonRpcSuccess()
	}

	suspend fun writeRefinement(params: ObjectNode): JsonRpcResponse {

		// params looks like, eg: {
		//   "webid":"eLtLWR6c1t3ANwBy",
		//   "refinement_id":"20201009_1138_NBtest_A007_G009_H097_D007",
		//   "iteration":5
		// }

		// lookup the job owner
		val clusterJob = ClusterJob.get(params.getStringOrThrow("webid"))
			?: return JsonRpcFailure("invalid webid")
		val owner = clusterJob.findOwnerOrThrow()

		log.debug("writeRefinement: {}", owner)

		// parse refinement params and update the database
		val refinement = Refinement(
			jobId = owner.id,
			dataId = params.getStringOrThrow("refinement_id"),
			iteration = params.getIntOrThrow("iteration"),
			timestamp = Instant.now()
		)
		refinement.write()

		log.debug("writeRefinement: {}: dataId={}, iter={}", owner, refinement.dataId, refinement.iteration)

		when (owner) {

			is ClusterJobOwner.Job -> {

				// clean up old iterations, if needed
				val mostRecentIteration = Database.instance.jobs.get(refinement.jobId)
					?.getInteger("latestRefinementIteration")
				if (mostRecentIteration != null && refinement.iteration != mostRecentIteration) {
					Refinement.deleteAllNotIteration(refinement.jobId, refinement.iteration)
				}

				// record the latest iteration, if it's newer
				if (mostRecentIteration == null || refinement.iteration != mostRecentIteration) {
					Database.instance.jobs.update(refinement.jobId,
						set("latestRefinementIteration", refinement.iteration)
					)
				}

				// notify any listening clients
				RefinementJobs.eventListeners.sendRefinement(refinement.jobId, refinement.dataId)
			}

			// don't need this for sessions, right?
			else -> Unit
		}

		return JsonRpcSuccess()
	}

	suspend fun writeRefinementBundle(params: ObjectNode): JsonRpcResponse {

		// params looks like, eg: {
		//   "webid":"eLtLWR6c1t3ANwBy",
		//   "refinement_bundle_id":"1432_2",
		//   "iteration":5
		// }

		// lookup the job owner
		val clusterJob = ClusterJob.get(params.getStringOrThrow("webid"))
			?: return JsonRpcFailure("invalid webid")
		val owner = clusterJob.findOwnerOrThrow()

		log.debug("writeRefinementBundle: {}", owner)

		// parse params and update the database
		val refinementBundle = RefinementBundle(
			jobId = owner.id,
			refinementBundleId = params.getStringOrThrow("refinement_bundle_id"),
			iteration = params.getIntOrThrow("iteration"),
			timestamp = Instant.now()
		)
		refinementBundle.write()

		log.debug("writeRefinementBundle: {}: id={}, iter={}", owner, refinementBundle.refinementBundleId, refinementBundle.iteration)

		when (owner) {

			is ClusterJobOwner.Job -> {

				// clean up old iterations, if needed
				val mostRecentIteration = Database.instance.jobs.get(refinementBundle.jobId)
					?.getInteger("latestRefinementBundleIteration")
				if (mostRecentIteration != null && refinementBundle.iteration != mostRecentIteration) {
					RefinementBundle.deleteAllNotIteration(refinementBundle.jobId, refinementBundle.iteration)
				}

				// record the latest iteration, if it's newer
				if (mostRecentIteration == null || refinementBundle.iteration != mostRecentIteration) {
					Database.instance.jobs.update(refinementBundle.jobId,
						set("latestRefinementBundleIteration", refinementBundle.iteration)
					)
				}

				// notify any listening clients
				RefinementJobs.eventListeners.sendRefinementBundle(owner.id, refinementBundle)
			}

			// don't need this for sessions, right?
			else -> Unit
		}

		return JsonRpcSuccess()
	}

	suspend fun writeClasses(params: ObjectNode): JsonRpcResponse {

		// lookup the job owner
		val clusterJob = ClusterJob.get(params.getStringOrThrow("webid"))
			?: return JsonRpcFailure("invalid webid")
		val owner = clusterJob.findOwnerOrThrow()

		log.debug("writeClasses: {}", owner)

		// parse 2d classes params and update the database
		val metadata = params.getObject("metadata")
		val fromMetadata = metadata?.let { classTableFromMetadata(it) }
		val imageFile = metadata?.getString("path")
		val classesId = Class2dSplitIds.storageId(params.getStringOrThrow("classes_id"), imageFile)
		var twoDClasses = TwoDClasses(
			owner.id,
			classesId,
			classes = fromMetadata?.classes ?: emptyList(),
			metadataLabels = fromMetadata?.labels ?: emptyList(),
			imageFile = imageFile
		)
		// Soft occupancy only — never scan *_data.star on the live publish path.
		val allZero = twoDClasses.classes.isEmpty()
			|| twoDClasses.classes.all { it.numParticles == 0 }
		if (owner is ClusterJobOwner.Job && (fromMetadata == null || allZero)) {
			try {
				val job = Job.fromIdOrThrow(owner.id)
				twoDClasses = TwoDClasses.withMetadata(job, twoDClasses, forceParticleCounts = false)
			} catch (t: Throwable) {
				log.debug("writeClasses: failed to parse class metadata for {}", twoDClasses.twoDClassesId, t)
			}
		}
		twoDClasses.write()

		log.debug("writeClasses: {}: id={}", owner, twoDClasses.twoDClassesId)

		when (owner) {

			is ClusterJobOwner.Job -> {

				// store the latest classes ID
				Database.instance.jobs.update(owner.id,
					set("latestTwoDClassesId", twoDClasses.twoDClassesId)
				)

				// push a job-update so the diagram thumbnail refreshes
				val job = Job.fromIdOrThrow(owner.job.idOrThrow)
				val jobData = job.data()
				Backend.instance.projectEventListeners.getAll(job.userId, job.projectId)
					.forEach { it.onJobUpdate(jobData) }

				// notify any listening clients
				RefinementJobs.eventListeners.sendTwoDClasses(owner.id, twoDClasses)
			}

			is ClusterJobOwner.Session -> {

				// Per-class occupancy, score, and sigma were aggregated while the
				// scratch parameter file still existed. Do not read .par, .parx,
				// or .cistem from the session directory.
				SingleParticleSession.events.getListeners(owner.id)
					.forEach { it.onTwoDClasses?.invoke(twoDClasses) }

				// notify any listening clients
				TomographySession.events.getListeners(owner.id)
					.forEach { it.onTwoDClasses?.invoke(twoDClasses) }

			}
		}

		return JsonRpcSuccess()
	}

	suspend fun writeParticleCount(params: ObjectNode): JsonRpcResponse {

		val clusterJob = ClusterJob.get(params.getStringOrThrow("webid"))
			?: return JsonRpcFailure("invalid webid")
		val owner = clusterJob.findOwnerOrThrow()
		if (owner !is ClusterJobOwner.Job) {
			return JsonRpcSuccess()
		}

		val count = params.getLongOrThrow("particle_count")
		if (count < 0L) {
			return JsonRpcFailure("particle_count must be >= 0")
		}

		Database.instance.jobs.update(owner.id, set("displayedParticleCount", count))
		val job = Job.fromIdOrThrow(owner.id)
		val jobData = job.data()
		Backend.instance.projectEventListeners.getAll(job.userId, job.projectId)
			.forEach { it.onJobUpdate(jobData) }

		return JsonRpcSuccess()
	}

	/**
	 * Optional facts PYP already computed (class count, selection, gallery, plots).
	 * Fields merge into the job's stored summary. `particle_count` also updates
	 * [Job.displayedParticleCount], same as [writeParticleCount].
	 */
	suspend fun writeBlockSummary(params: ObjectNode): JsonRpcResponse {

		val clusterJob = ClusterJob.get(params.getStringOrThrow("webid"))
			?: return JsonRpcFailure("invalid webid")
		val owner = clusterJob.findOwnerOrThrow()
		if (owner !is ClusterJobOwner.Job) {
			return JsonRpcSuccess()
		}

		val incoming = BlockSummary.fromRpc(params)
		val count = params.getLong("particle_count")
		if (count != null && count < 0L) {
			return JsonRpcFailure("particle_count must be >= 0")
		}

		val job = Job.fromIdOrThrow(owner.id)
		job.summary = (job.summary ?: BlockSummary()).merge(incoming)
		if (count != null && count > 0L) {
			job.displayedParticleCount = count
		}
		if (job is SingleParticleClassSelectionJob && job.selectionSource != ClassSelectionSource.MANUAL && incoming.hasSelection()) {
			job.applyAutomaticSelectionFromSummary()
		}
		job.update()

		val fresh = Job.fromIdOrThrow(owner.id)
		val jobData = fresh.data()
		Backend.instance.projectEventListeners.getAll(fresh.userId, fresh.projectId)
			.forEach { it.onJobUpdate(jobData) }

		return JsonRpcSuccess()
	}

	suspend fun log(params: ObjectNode): JsonRpcResponse {

		// lookup the job
		val clusterJob = ClusterJob.get(params.getStringOrThrow("webid"))
			?: return JsonRpcFailure("invalid webid")

		// parse the params and update the database
		val msg = StreamLogMsg(
			timestamp = params.getLongOrThrow("timestamp"),
			level = params.getIntOrThrow("level"),
			path = params.getStringOrThrow("path"),
			line = params.getIntOrThrow("line"),
			msg = params.getStringOrThrow("msg")
		)
		// optional: a pyp older than per-element logging sends no element id at all
		StreamLog.add(clusterJob.idOrThrow, params.getInt("arrayid"), msg)

		return JsonRpcSuccess()
	}

	suspend fun writeTomoDrgnConvergence(params: ObjectNode): JsonRpcResponse {

		// lookup the job owner
		val clusterJob = ClusterJob.get(params.getStringOrThrow("webid"))
			?: return JsonRpcFailure("invalid webid")
		val owner = clusterJob.findOwnerOrThrow()

		val epoch = params.getIntOrThrow("epoch")
		log.debug("writeTomoDrgnConvergence: {}: epoch={}", owner, epoch)

		// only valid on one kind of job
		val job = when (owner) {
			is ClusterJobOwner.Job -> owner.job as? TomographyDrgnTrainJob
			else -> null
		} ?: return JsonRpcFailure("TomoDrgnConvergence only applies to ${TomographyDrgnTrainJob.config.configId} jobs")

		// check for the number of classes parameter
		val convergenceParams = job.convergenceParameters()
			?: return JsonRpcFailure("Write parameters containing before writing any convergences")

		// save the iteration to the database
		Database.instance.tomoDrgnConvergence.add(job.idOrThrow, epoch)

		// notify any listening clients
		val convergence = job.convergence(convergenceParams)
		job.eventListeners.sendConvergence(job.idOrThrow, convergence)
		if (convergence.iterations.size == 1) {
			Backend.instance.projectEventListeners.getAll(job.userId, job.projectId)
				.forEach { it.onJobUpdate(job.data()) }
		}

		return JsonRpcSuccess()
	}

	/**
	 * Training curves from a MissAlign (train) run, resent in full every few minutes
	 * while training goes on (see pyp's missalign_tools.run_missalign_train).
	 */
	suspend fun writeMissAlignTrainingMetrics(params: ObjectNode): JsonRpcResponse {

		// lookup the job owner
		val clusterJob = ClusterJob.get(params.getStringOrThrow("webid"))
			?: return JsonRpcFailure("invalid webid")
		val owner = clusterJob.findOwnerOrThrow()

		// only valid on one kind of job
		val job = when (owner) {
			is ClusterJobOwner.Job -> owner.job as? TomographyMissAlignTrainJob
			else -> null
		} ?: return JsonRpcFailure("MissAlign training metrics only apply to ${TomographyMissAlignTrainJob.config.configId} jobs")

		val node = params.getObject("metrics")
			?: return JsonRpcFailure("missing metrics")
		val metrics = try {
			TomographyMissAlignTrainService.parseTrainingMetrics(node.toString())
		} catch (t: Throwable) {
			return JsonRpcFailure("invalid metrics: ${t.message}")
		}
		log.debug("writeMissAlignTrainingMetrics: {}: {} iterations", owner, metrics.iterations.size)

		// store the canonical form, then notify any open block views
		Database.instance.missAlignTrainingMetrics.set(job.idOrThrow, TomographyMissAlignTrainService.encodeTrainingMetrics(metrics))
		TomographyMissAlignTrainJob.metricsListeners.send(job.idOrThrow, metrics)

		return JsonRpcSuccess()
	}

	private data class ClassTablePayload(
		val classes: List<TwoDClassData>,
		val labels: List<String>
	)

	private fun classTableFromMetadata(metadata: ObjectNode): ClassTablePayload? {
		val rows = metadata.getArray("classes") ?: return null
		val labels = metadata.getStrings("metadata_labels").orEmpty()
		val classes = rows.mapNotNull { node ->
			if (!node.isObject) {
				return@mapNotNull null
			}
			val obj = node as ObjectNode
			val classNum = obj.getInt("class_num") ?: return@mapNotNull null
			val meta = linkedMapOf<String, Double>()
			obj.getObject("metadata")?.let { values ->
				val fields = values.fields()
				while (fields.hasNext()) {
					val (key, value) = fields.next()
					if (value.isNumber) {
						meta[key] = value.doubleValue()
					}
				}
			}
			TwoDClassData(
				classNum = classNum,
				numParticles = obj.getInt("num_particles") ?: 0,
				metadata = meta,
				classScore = obj.getDouble("class_score")
			)
		}
		if (classes.isEmpty()) {
			return null
		}
		return ClassTablePayload(classes, labels)
	}

	/** Pick the Resources-tab cluster template that matches this PYP-submitted child job. */
	private fun clusterTemplateForChildJob(
		parent: ClusterJob,
		jobType: String?,
		clusterName: String,
	): String? {
		val section = slurmResourceSectionForClusterJob(jobType, clusterName)
		val values = when (val owner = parent.findOwner()) {
			is ClusterJobOwner.Job -> owner.job.launchArgValues()
			is ClusterJobOwner.Session -> owner.session.launchArgValues()
			else -> null
		}
		return values?.slurmTemplateFor(section) ?: parent.template
	}

	/**
	 * Particle radius for boxx imports: prefer this owner's params (`detect_rad` or SPA `detect2d_rad`),
	 * then walk upstream jobs when a refine block didn't persist picking radius.
	 */
	private fun particleDetectRadA(owner: ClusterJobOwner): ValueA? =
		when (owner) {
			is ClusterJobOwner.SessionExport -> null
			is ClusterJobOwner.Transfer -> null
			is ClusterJobOwner.Session -> owner.session.pypParameters()?.detectRad
			is ClusterJobOwner.Job -> {
				owner.job.pypParameters()?.detectRad
					?: owner.job.ancestry().asSequence()
						.mapNotNull { upstream ->
							upstream.pypParameters()?.detectRad
								?: upstream.newestArgValues()
									?.toArgValues(Backend.instance.pypArgsWithMicromon)
									?.detectRad
						}
						.firstOrNull()
			}
		}
}
