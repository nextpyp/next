package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.TomographyStackExtractNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson
import kotlin.io.path.div
import kotlin.io.path.exists


class TomographyStackExtractJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<TomographyStackExtractArgs>()
	var inMovieRefinement: CommonJobData.DataId? by InputProp(config.movieRefinement)
	var inMovieRefinements: CommonJobData.DataId? by InputProp(config.movieRefinementsIn)
	var inMovieRefinementsClasses: CommonJobData.DataId? by InputProp(config.movieRefinementsClassesIn)

	companion object : JobInfo {

		override val config = TomographyStackExtractNodeConfig
		override val dataType = JobInfo.DataType.TiltSeries
		override val dataClass = TomographyStackExtractData::class

		override fun fromDoc(doc: Document) = TomographyStackExtractJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { TomographyStackExtractArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { TomographyStackExtractArgs.fromDoc(it) }
			fromDoc(doc)
		}

		private fun TomographyStackExtractArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
			doc["filter"] = filter
			doc["filterCombo"] = filterCombo
		}

		private fun TomographyStackExtractArgs.Companion.fromDoc(doc: Document) =
			TomographyStackExtractArgs(
				values = doc.getString("values"),
				filter = doc.getString("filter"),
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

	override suspend fun data(): TomographyStackExtractData {
		val names = summary?.galleryNames.orEmpty()
		return TomographyStackExtractData(
			commonData(),
			args,
			diagramImageURL(),
			particleCountForDisplay(),
			seriesCountForDisplay(),
			ExtractGallery.imageUrls(idOrThrow, names),
			summary?.galleryParticleCounts.orEmpty(),
			artifactBytesForDisplay()
		)
	}

	fun stacksDir() =
		dir / "relion" / "stacks"

	fun extractedParticleCount(): Long =
		ExtractGallery.countStackParticles(dir)

	fun seriesCount(): Long {
		ExtractGallery.countFilms(dir)?.let { return it }
		val folder = stacksDir()
		if (folder.exists()) {
			return folder.toFile().listFiles()
				?.count { it.name.endsWith("_stack.mrcs") }
				?.toLong()
				?: 0
		}
		return ExtractGallery.readNames(dir).size.toLong()
	}

	private fun particleCountForDisplay(): Long? =
		displayCount(storedDisplayedParticleCount()) {
			extractedParticleCount().also { rememberDisplayedParticleCount(it) }
		}

	private fun seriesCountForDisplay(): Long? =
		displayCount(storedDisplayedSeriesCount()) {
			seriesCount().also { rememberDisplayedSeriesCount(it) }
		}

	override suspend fun launch(runId: Int) {

		clearArtifactBytes()

		val project = projectOrThrow()

		val newestArgs = args.newestOrThrow().args

		wwwDir.recreate()

		(inMovieRefinementsClasses ?: inMovieRefinements ?: inMovieRefinement)?.resolveJob<Job>()
			?: directParentJob()
			?: throw IllegalStateException("no extraction input configured")

		writeSelectedTiltSeriesFilter(newestArgs.filter, newestArgs.filterCombo)

		val pypArgs = launchArgValues()
		pypArgs.dataMode = "tomo"
		pypArgs.extractFmt = "frealign"
		pypArgs.extractStacks = true

		Pyp.pyp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		args.run()
		update()
	}

	fun diagramImageURL(): String =
		summaryGalleryDiagramUrl()

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}
