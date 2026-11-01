package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.TomographyRelionClass3dNodeConfig
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.projects.RepresentativeImage
import edu.duke.bartesaghi.micromon.projects.RepresentativeImageType
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson


class TomographyRelionClass3dJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<TomographyRelionClass3dArgs>()
	var inMovieRefinement: CommonJobData.DataId? by InputProp(config.movieRefinement)
	var inMovieRefinements: CommonJobData.DataId? by InputProp(config.movieRefinementsIn)
	var latestReconstructionId: String? = null
	var jobInfoString: String? = null

	companion object : JobInfo {

		override val config = TomographyRelionClass3dNodeConfig
		override val dataType = JobInfo.DataType.TiltSeries
		override val dataClass = TomographyRelionClass3dData::class

		override fun fromDoc(doc: Document) = TomographyRelionClass3dJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { TomographyRelionClass3dArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { TomographyRelionClass3dArgs.fromDoc(it) }
			latestReconstructionId = doc.getString("latestReconstructionId")
			jobInfoString = doc.getString("jobInfoString")
			fromDoc(doc)
		}

		private fun TomographyRelionClass3dArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
			doc["filter"] = filter
			doc["filterCombo"] = filterCombo
		}

		private fun TomographyRelionClass3dArgs.Companion.fromDoc(doc: Document) =
			TomographyRelionClass3dArgs(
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
		TomographyRelionClass3dData(
			commonData(),
			args,
			diagramImageURL(),
			jobInfoString ?: ""
		)

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()
		val newestArgs = args.newestOrThrow().args

		wwwDir.recreate()

		val upstreamJob = (inMovieRefinements ?: inMovieRefinement)?.resolveJob<Job>()
			?: throw IllegalStateException("no movie refinement input configured")

		if (upstreamJob is FilteredJob) {
			upstreamJob.writeFiltersOrClear(dir, project.osUsername, chosenIdFilters(newestArgs.filter, newestArgs.filterCombo))
		}

		ParticlesJobs.clear(project.osUsername, dir)
		upstreamJob.manualParticlesList()
			?.let { ParticlesJobs.writeTomography(project.osUsername, upstreamJob, dir, it) }

		val pypArgs = launchArgValues()
		pypArgs.dataMode = "tomo"
		pypArgs.extractFmt = "frealign"

		Pyp.csp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		args.clearRelionContinue({ it.values }) { pending, values -> pending.copy(values = values) }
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
