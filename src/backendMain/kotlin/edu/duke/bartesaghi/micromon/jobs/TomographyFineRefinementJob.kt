package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.exists
import edu.duke.bartesaghi.micromon.listFiles
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.TomographyFineRefinementNodeConfig
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.projects.RepresentativeImage
import edu.duke.bartesaghi.micromon.projects.RepresentativeImageType
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson


class TomographyFineRefinementJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<TomographyFineRefinementArgs>()
	var inMovieRefinements: CommonJobData.DataId? by InputProp(config.movieRefinementsIn)
	var latestReconstructionId: String?  = null
	var jobInfoString: String? = null

	companion object : JobInfo {

		override val config = TomographyFineRefinementNodeConfig
		override val dataType = JobInfo.DataType.TiltSeries
		override val dataClass = TomographyFineRefinementData::class

		override fun fromDoc(doc: Document) = TomographyFineRefinementJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { TomographyFineRefinementArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { TomographyFineRefinementArgs.fromDoc(it) }
			latestReconstructionId = doc.getString("latestReconstructionId")
			jobInfoString = doc.getString("jobInfoString")
			fromDoc(doc)
		}

		private fun TomographyFineRefinementArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
		}

		private fun TomographyFineRefinementArgs.Companion.fromDoc(doc: Document) =
			TomographyFineRefinementArgs(
				doc.getString("values")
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
		TomographyFineRefinementData(
			commonData(),
			args,
			diagramImageURL(),
			jobInfoString ?: "",
			storedDisplayedParticleCount()
		)

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()

		// clear caches
		wwwDir.recreate()

		// build the args for PYP
		val pypArgs = launchArgValues()

		Pyp.pcl.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		// job was launched, move the args over
		args.run()
		// the count of the previous run no longer applies; pyp sends the new one after filtering
		displayedParticleCount = null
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

		// update the representative image
		Project.representativeImages[userId, projectId, RepresentativeImageType.Map, idOrThrow] = representativeImage()
	}

	override fun wipeData() {

		// remove any reconstructions and refinements
		Database.instance.reconstructions.deleteAll(idOrThrow)
		Database.instance.refinements.deleteAll(idOrThrow)

		// also reset the finished args
		args.unrun()
		latestReconstructionId = null
		displayedParticleCount = null
		update()
	}

	fun diagramImageURL(): String =
		reconstructionScoreImageURL()
			?: tiltSeriesScoreImageURL()
			?: representativeImage()?.let { representativeImageUrl(it) }
			?: "img/placeholder/${ImageSize.Small.id}"

	/** The reconstruction score plot, when this block wrote one. */
	private fun reconstructionScoreImageURL(): String? {
		val rec = latestReconstruction() ?: return null
		val fragment = Reconstruction.filenameFragment(this, rec.classNum, rec.iteration)
		val scores = dir.resolve("frealign").resolve("maps").resolve("${fragment}_scores.svgz")
		if (!scores.exists()) {
			return null
		}
		return "kv/reconstructions/$idOrThrow/${rec.classNum}/${rec.iteration}/images/perParticleScores"
	}

	/**
	 * Particle filtering writes a score histogram per tilt series under csp/ and no
	 * reconstruction score plot. Show one of those histograms on the project card.
	 */
	private fun tiltSeriesScoreImageURL(): String? {
		val name = dir.resolve("csp").listFiles()
			.map { it.fileName.toString() }
			.filter { it.endsWith("_scores.svgz") }
			.minOrNull()
			?: return null
		val dataId = name.removeSuffix("_scores.svgz")
		return "kv/refinements/$idOrThrow/refinement/$dataId/scores"
	}

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}
