package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.TomographyFulltiltEvalNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson


class TomographyFulltiltEvalJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config), TiltSeriesesJob {

	val args = JobArgs<TomographyFulltiltEvalArgs>()
	override var latestTiltSeriesId: String? = null
	override val eventListeners get() = TomographyPickingJob.eventListeners

	var inParticles: CommonJobData.DataId? by InputProp(config.particles)

	companion object : JobInfo {

		override val config = TomographyFulltiltEvalNodeConfig
		override val dataType = JobInfo.DataType.TiltSeries
		override val dataClass = TomographyFulltiltEvalData::class

		override fun fromDoc(doc: Document) = TomographyFulltiltEvalJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { TomographyFulltiltEvalArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { TomographyFulltiltEvalArgs.fromDoc(it) }
			latestTiltSeriesId = doc.getString("latestTiltSeriesId")
			fromDoc(doc)
		}

		private fun TomographyFulltiltEvalArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
			doc["filter"] = filter
			doc["filterCombo"] = filterCombo
		}

		private fun TomographyFulltiltEvalArgs.Companion.fromDoc(doc: Document) =
			TomographyFulltiltEvalArgs(
				doc.getString("values"),
				doc.getString("filter"),
				doc.getString("filterCombo")
			)

		val eventListeners = TiltSeriesEventListeners(this)
	}

	override fun createDoc(doc: Document) {
		super.createDoc(doc)
		doc["finishedArgs"] = args.finished?.toDoc()
		doc["nextArgs"] = args.next?.toDoc()
	}

	override fun updateDoc(updates: MutableList<Bson>) {
		super.updateDoc(updates)
		updates.add(Updates.set("finishedArgs", args.finished?.toDoc()))
		updates.add(Updates.set("nextArgs", args.next?.toDoc()))
		updates.add(Updates.set("latestTiltSeriesId", latestTiltSeriesId))
	}

	override fun isChanged() = args.hasNext()

	override suspend fun data() =
		TomographyFulltiltEvalData(
			commonData(),
			args,
			diagramImageURL(),
			args.finished
				?.particlesList(idOrThrow)
				?.let { Database.instance.particles.countAllParticles(idOrThrow, it.name) }
				?: 0
		)

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()
		val newestArgs = args.newestOrThrow().args

		// clear caches
		wwwDir.recreate()

		// get the input jobs
		val upstreamJob = inParticles?.resolveJob<Job>()
			?: throw IllegalStateException("no particles input configured")

		// write out the filter from the upstream job, if needed
		if (upstreamJob is FilteredJob) {
			upstreamJob.writeFiltersOrClear(dir, project.osUsername, chosenIdFilters(newestArgs.filter, newestArgs.filterCombo))
		}

		// write out particles from the upstream job (next/*.next, train/*.txt) to use as Fulltilt prompts:
		// manual particles if there are any, otherwise the upstream's auto particles
		ParticlesJobs.clear(project.osUsername, dir)
		(upstreamJob.manualParticlesList() ?: autoParticlesList(upstreamJob))
			?.let { ParticlesJobs.writeTomography(project.osUsername, upstreamJob, dir, it) }

		// build the args for PYP
		val pypArgs = launchArgValues()
		pypArgs.dataMode = "tomo"

		Pyp.pyp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		// job was launched, move the args over
		args.run()
		// and wipe the latest tilt series id, so we can detect when the first one comes in next time
		latestTiltSeriesId = null
		update()
	}

	/**
	 * The upstream job's auto-picked particles list, if it has one.
	 * Prefers the standard auto particles list, then any other auto 3D particles list.
	 */
	private fun autoParticlesList(upstreamJob: Job): ParticlesList? {
		val autoLists = Database.instance.particleLists.getAll(upstreamJob.idOrThrow)
			.filter { it.source == ParticlesSource.Pyp && it.type == ParticlesType.Particles3D }
		return autoLists.find { it.name == ParticlesList.AutoParticles }
			?: autoLists.firstOrNull()
	}

	fun diagramImageURL(): String {

		val size = ImageSize.Small

		// find an arbitrary (but deterministic) tilt series for this job
		// like the newest tilt series written for this job
		return latestTiltSeriesId
			?.let { "/kv/jobs/$idOrThrow/data/$it/image/${size.id}" }

			// or just use a placeholder
			?: return "/img/placeholder/${size.id}"

	}

	override fun wipeData() {

		// also delete any associated data
		Database.instance.tiltSeries.deleteAll(idOrThrow)
		Database.instance.particleLists.deleteAll(idOrThrow)
		Database.instance.particles.deleteAllParticles(idOrThrow)

		// also reset the finished args
		args.unrun()
		latestTiltSeriesId = null
		update()
	}

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}
