package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.SingleParticleMcoreRefineNodeConfig
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.projects.RepresentativeImage
import edu.duke.bartesaghi.micromon.projects.RepresentativeImageType
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson


class SingleParticleMcoreRefineJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<SingleParticleMcoreRefineArgs>()
	var inRefinements: CommonJobData.DataId? by InputProp(config.refinementsIn)
	var latestReconstructionId: String? = null
	var jobInfoString: String? = null

	companion object : JobInfo {

		override val config = SingleParticleMcoreRefineNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = SingleParticleMcoreRefineData::class

		override fun fromDoc(doc: Document) = SingleParticleMcoreRefineJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { SingleParticleMcoreRefineArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { SingleParticleMcoreRefineArgs.fromDoc(it) }
			latestReconstructionId = doc.getString("latestReconstructionId")
			jobInfoString = doc.getString("jobInfoString")
			fromDoc(doc)
		}

		private fun SingleParticleMcoreRefineArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
			doc["filter"] = filter
			doc["filterCombo"] = filterCombo
		}

		private fun SingleParticleMcoreRefineArgs.Companion.fromDoc(doc: Document) =
			SingleParticleMcoreRefineArgs(
				doc.getString("values"),
				doc.getString("filter"),
				doc.getString("filterCombo")
			)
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
		updates.add(Updates.set("latestReconstructionId", latestReconstructionId))
		updates.add(Updates.set("jobInfoString", jobInfoString))
	}

	override fun isChanged() = args.hasNext()

	override suspend fun data() =
		SingleParticleMcoreRefineData(
			commonData(),
			args,
			diagramImageURL(),
			jobInfoString ?: ""
		)

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()
		val newestArgs = args.newestOrThrow().args

		wwwDir.recreate()

		val upstreamJob = inRefinements?.resolveJob<Job>()
			?: throw IllegalStateException("no refinement input configured")

		// write the selected micrograph filter (from picking or preprocessing) for PYP, like other SPA blocks
		upstreamJob.findMicrographFilterSource()
			?.writeFiltersOrClear(dir, project.osUsername, chosenIdFilters(newestArgs.filter, newestArgs.filterCombo))

		// Like SPA Relion refinement, particles come from the upstream Relion star file,
		// so no nextPYP particle lists are written here. Just drop any stale ones.
		ParticlesJobs.clear(project.osUsername, dir)

		val pypArgs = launchArgValues()
		pypArgs.dataMode = "spr"

		Pyp.wml.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		args.run()
		update()
	}

	private fun latestReconstruction(): Reconstruction? =
		latestReconstructionId
			?.let { Reconstruction.get(idOrThrow, it) }

	override fun representativeImage() =
		latestReconstruction()?.representativeImage()

	override fun representativeImageUrl(repImage: RepresentativeImage) =
		Reconstruction.representativeImageUrl(idOrThrow, repImage)

	override suspend fun finished() {
		// Reconstructions are published by the GPU MCore stdout observer in pyp.
		// Do not invent inherited maps here when Launch finishes.
		Project.representativeImages[userId, projectId, RepresentativeImageType.Map, idOrThrow] = representativeImage()
	}

	override fun wipeData() {
		Database.instance.reconstructions.deleteAll(idOrThrow)
		Database.instance.refinements.deleteAll(idOrThrow)
		args.unrun()
		latestReconstructionId = null
		jobInfoString = null
		Project.representativeImages[userId, projectId, RepresentativeImageType.Map, idOrThrow] = null
		update()
	}

	fun diagramImageURL(): String =
		representativeImage()?.let { representativeImageUrl(it) }
			?: "img/placeholder/${ImageSize.Small.id}"

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}
