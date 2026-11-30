package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.SingleParticleParticlesTrainNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.remote.ServiceException
import org.bson.Document
import org.bson.conversions.Bson


class SingleParticleParticlesTrainJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config), MicrographsJob {

	val args = JobArgs<SingleParticleParticlesTrainArgs>()
	override var latestMicrographId: String? = null
	override val eventListeners get() = Companion.eventListeners

	var inParticles: CommonJobData.DataId? by InputProp(config.particles)

	companion object : JobInfo {

		override val config = SingleParticleParticlesTrainNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = SingleParticleParticlesTrainData::class

		override fun fromDoc(doc: Document) = SingleParticleParticlesTrainJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { SingleParticleParticlesTrainArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { SingleParticleParticlesTrainArgs.fromDoc(it) }
			latestMicrographId = doc.getString("latestMicrographId")
			fromDoc(doc)
		}

		private fun SingleParticleParticlesTrainArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
			doc["particlesName"] = particlesName
		}

		private fun SingleParticleParticlesTrainArgs.Companion.fromDoc(doc: Document) =
			SingleParticleParticlesTrainArgs(
				doc.getString("values"),
				doc.getString("particlesName")
			)

		val eventListeners = MicrographEventListeners(this)
	}

	override fun createDoc(doc: Document) {
		super.createDoc(doc)
		doc["finishedArgs"] = args.finished?.toDoc()
		doc["nextArgs"] = args.next?.toDoc()
		doc["latestMicrographId"] = null
	}

	override fun updateDoc(updates: MutableList<Bson>) {
		super.updateDoc(updates)
		updates.add(Updates.set("finishedArgs", args.finished?.toDoc()))
		updates.add(Updates.set("nextArgs", args.next?.toDoc()))
		updates.add(Updates.set("latestMicrographId", latestMicrographId))
	}

	override fun isChanged() = args.hasNext()

	override suspend fun data() =
		SingleParticleParticlesTrainData(
			commonData(),
			args,
			diagramImageURL()
		)

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()
		val newestArgs = args.newestOrThrow().args
		val particlesName = newestArgs.particlesName
			?: throw ServiceException("Select a list of particles for training: 'Select list of particles' is '(None)'")

		// clear caches
		wwwDir.recreate()

		val upstreamJob = inParticles?.resolveJob<Job>()
			?: throw IllegalStateException("no particles input configured")

		// write out the selected particles list from the upstream job, so we can use them for training
		// resolve the list by name directly (not via manualParticlesList) so auto (pyp-picked) lists are exported too
		ParticlesJobs.clear(project.osUsername, dir)
		val particlesList = Database.instance.particleLists.getOrThrow(upstreamJob.idOrThrow, particlesName)
		ParticlesJobs.writeSingleParticle(project.osUsername, upstreamJob, dir, particlesList)

		// build the args for PYP
		val pypArgs = launchArgValues()
		pypArgs.dataMode = "spr"

		Pyp.pyp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		// job was launched, move the args over
		args.run()
		// and wipe the latest micrograph id, so we can detect when the first one comes in next time
		latestMicrographId = null
		update()
	}

	fun diagramImageURL(): String =
		ISingleParticleParticlesTrainService.resultsPath(idOrThrow)

	override fun wipeData() {

		// also delete any associated data
		Database.instance.micrographs.deleteAll(idOrThrow)

		// also reset the finished args
		args.unrun()
		latestMicrographId = null
		update()
	}

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}
