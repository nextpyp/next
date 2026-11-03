package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionExtractNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson
import kotlin.io.path.div


class SingleParticleRelionExtractJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<SingleParticleRelionExtractArgs>()
	var inRefinement: CommonJobData.DataId? by InputProp(config.refinement)
	var inRefinements: CommonJobData.DataId? by InputProp(config.refinementsIn)

	companion object : JobInfo {

		override val config = SingleParticleRelionExtractNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = SingleParticleRelionExtractData::class

		override fun fromDoc(doc: Document) = SingleParticleRelionExtractJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { SingleParticleRelionExtractArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { SingleParticleRelionExtractArgs.fromDoc(it) }
			fromDoc(doc)
		}

		private fun SingleParticleRelionExtractArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
			doc["filterTable"] = filterTable
			doc["filterCombo"] = filterCombo
		}

		private fun SingleParticleRelionExtractArgs.Companion.fromDoc(doc: Document) =
			SingleParticleRelionExtractArgs(
				values = doc.getString("values"),
				filterTable = doc.getString("filterTable"),
				filterCombo = doc.getString("filterCombo")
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
	}

	override fun isChanged() = args.hasNext()

	override fun wipeData() {
		super.wipeData()

		// also reset the finished args
		args.unrun()
		update()
	}

	override suspend fun data(): SingleParticleRelionExtractData {
		val names = summary?.galleryNames.orEmpty()
		return SingleParticleRelionExtractData(
			commonData(),
			args,
			summaryGalleryDiagramUrl(),
			spaDisplayedParticleCountForDisplay(),
			ExtractGallery.imageUrls(idOrThrow, names),
			summary?.galleryParticleCounts.orEmpty(),
			artifactBytesForDisplay()
		)
	}

	fun extractDir() =
		dir / "relion" / "Extract"

	fun extractedParticleCount(): Long =
		storedDisplayedParticleCount() ?: 0L

	override suspend fun launch(runId: Int) {

		clearArtifactBytes()

		val project = projectOrThrow()
		val newestArgs = args.newestOrThrow().args

		wwwDir.recreate()

		val upstreamJob = (inRefinements ?: inRefinement)?.resolveJob<Job>()
			?: directParentJob()
			?: throw IllegalStateException("no extraction input configured")

		// Saved table filter from particle picking: list of micrographs to extract.
		val filterSource = upstreamJob.findMicrographFilterSource()
		filterSource?.writeFiltersOrClear(
			dir,
			project.osUsername,
			chosenIdFilters(newestArgs.filterTable, newestArgs.filterCombo),
		)

		val pypArgs = launchArgValues()
		pypArgs.dataMode = "spr"
		pypArgs.extractFmt = "frealign"

		Pyp.pyp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		args.run()
		update()
	}

	fun diagramImageURL(): String =
		ExtractGallery.diagramImageUrl(idOrThrow, dir, ExtractGalleryKind.StackAvg)

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}
