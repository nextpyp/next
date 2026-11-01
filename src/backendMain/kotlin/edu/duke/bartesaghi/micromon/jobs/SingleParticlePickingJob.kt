package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.SingleParticlePickingNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.PreprocessingFilterType
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson


class SingleParticlePickingJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config), MicrographsJob, FilteredJob {

	val args = JobArgs<SingleParticlePickingArgs>()
	override var latestMicrographId: String? = null
	override val eventListeners get() = Companion.eventListeners

	var inMicrographs: CommonJobData.DataId? by InputProp(config.micrographs)

	companion object : JobInfo {

		override val config = SingleParticlePickingNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = SingleParticlePickingData::class

		override fun fromDoc(doc: Document) = SingleParticlePickingJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { SingleParticlePickingArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { SingleParticlePickingArgs.fromDoc(it) }
			latestMicrographId = doc.getString("latestMicrographId")
			fromDoc(doc)
		}

		private fun SingleParticlePickingArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
			doc["filterTable"] = filterTable
			doc["filterPrismpyp"] = filterPrismpyp
			doc["filterCombo"] = filterCombo
		}

		private fun SingleParticlePickingArgs.Companion.fromDoc(doc: Document) =
			SingleParticlePickingArgs(
				values = doc.getString("values"),
				filterTable = doc.getString("filterTable"),
				filterPrismpyp = doc.getString("filterPrismpyp"),
				filterCombo = doc.getString("filterCombo")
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
		SingleParticlePickingData(
			commonData(),
			args,
			diagramImageURL(),
			Database.instance.particles.countAllParticles(idOrThrow, ParticlesList.AutoParticles)
		)

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()
		val newestArgs = args.newestOrThrow().args

		// clear caches
		wwwDir.recreate()

		val upstreamJob = inMicrographs?.resolveJob<Job>()
			?: throw IllegalStateException("no micrographs input configured")

		if (upstreamJob is FilteredJob) {
			upstreamJob.writeFiltersOrClear(
				dir,
				project.osUsername,
				chosenIdFilters(newestArgs.filterTable, newestArgs.filterCombo, newestArgs.filterPrismpyp),
			)
		}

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

	fun diagramImageURL(): String {

		val size = ImageSize.Small

		// find an arbitrary (but deterministic) micrograph for this job
		// like the newest micrograph written for this job
		return latestMicrographId
			?.let { "/kv/jobs/$idOrThrow/data/$it/image/${size.id}" }

			// or just use a placeholder
			?: return "/img/placeholder/${size.id}"
	}

	override fun wipeData() {

		// also delete any associated data
		Database.instance.micrographs.deleteAll(idOrThrow)
		Database.instance.particleLists.deleteAll(idOrThrow)
		Database.instance.particles.deleteAllParticles(idOrThrow)
		Database.instance.jobPreprocessingFilters.deleteAll(idOrThrow)
		Database.instance.jobPreprocessingFilters.deleteAll("$idOrThrow/${PreprocessingFilterType.TABLE.name}")
		Database.instance.jobPreprocessingFilters.deleteAll("$idOrThrow/${PreprocessingFilterType.PLOT.name}")
		Database.instance.jobPreprocessingFilters.deleteAll("$idOrThrow/${PreprocessingFilterType.COMBO.name}")
		Database.instance.jobPreprocessingFilters.deleteAll("$idOrThrow/${PreprocessingFilterType.PRISMPYP.name}")

		// also reset the finished args
		args.unrun()
		latestMicrographId = null
		update()
	}

	override val filterableJobId get() = idOrThrow
	override val filters get() = PreprocessingFilters.ofJob(idOrThrow)

	override fun resolveFilter(filter: PreprocessingFilter): List<String> =
		FilteredJob.resolveFilterMicrographs(idOrThrow, filter)

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}
