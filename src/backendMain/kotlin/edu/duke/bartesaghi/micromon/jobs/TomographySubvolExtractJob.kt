package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.TomographySubvolExtractNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson
import kotlin.io.path.div
import kotlin.io.path.exists


class TomographySubvolExtractJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<TomographySubvolExtractArgs>()
	var inMovieRefinement: CommonJobData.DataId? by InputProp(config.movieRefinement)

	companion object : JobInfo {

		override val config = TomographySubvolExtractNodeConfig
		override val dataType = JobInfo.DataType.TiltSeries
		override val dataClass = TomographySubvolExtractData::class

		override fun fromDoc(doc: Document) = TomographySubvolExtractJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { TomographySubvolExtractArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { TomographySubvolExtractArgs.fromDoc(it) }
			fromDoc(doc)
		}

		private fun TomographySubvolExtractArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
		}

		private fun TomographySubvolExtractArgs.Companion.fromDoc(doc: Document) =
			TomographySubvolExtractArgs(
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
	}

	override fun isChanged() = args.hasNext()

	override fun wipeData() {
		super.wipeData()

		// also reset the finished args
		args.unrun()
		update()
	}

	override suspend fun data() =
		TomographySubvolExtractData(
			commonData(),
			args,
			// Resolve the thumb on the bulk project load so it is not gated on lazy counts.
			diagramImageURL(),
			particleCountForDisplay(),
			seriesCountForDisplay(),
			ExtractGallery.imageUrls(idOrThrow, ExtractGallery.galleryNames(dir, ExtractGalleryKind.ZProj))
		)

	fun extractedCount(): Long {
		val sva = dir / "sva"
		if (!sva.exists()) {
			return 0
		}
		return sva.toFile().listFiles()
			?.count { it.isFile && (it.name.endsWith(".rec") || (it.name.endsWith(".txt") && !it.name.endsWith("_stack.txt"))) }
			?.toLong()
			?: 0
	}

	fun seriesCount(): Long {
		ExtractGallery.countFilms(dir)?.let { return it }
		return ExtractGallery.readNames(dir).size.toLong()
	}

	private fun particleCountForDisplay(): Long? =
		displayCount(storedDisplayedParticleCount()) {
			extractedCount().also { rememberDisplayedParticleCount(it) }
		}

	private fun seriesCountForDisplay(): Long? =
		displayCount(storedDisplayedSeriesCount()) {
			seriesCount().also { rememberDisplayedSeriesCount(it) }
		}

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()

		wwwDir.recreate()

		inMovieRefinement?.resolveJob<Job>()
			?: directParentJob()
			?: throw IllegalStateException("no extraction input configured")

		val pypArgs = launchArgValues()
		pypArgs.dataMode = "tomo"
		if (pypArgs.tomoExtFmt.isNullOrBlank() || pypArgs.tomoExtFmt == "none") {
			pypArgs.tomoExtFmt = "3DAVG"
		}

		Pyp.pyp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		args.run()
		update()
	}

	fun diagramImageURL(): String =
		ExtractGallery.diagramImageUrl(idOrThrow, dir, ExtractGalleryKind.ZProj)

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}
