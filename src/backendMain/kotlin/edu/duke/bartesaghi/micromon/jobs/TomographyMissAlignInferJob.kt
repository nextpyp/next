package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.deleteDirRecursivelyAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writerAs
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.TomographyMissAlignInferNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson
import kotlin.io.path.div


class TomographyMissAlignInferJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config), FilteredJob, TiltSeriesesJob {

	val args = JobArgs<TomographyMissAlignInferArgs>()
	override var latestTiltSeriesId: String? = null
	override val eventListeners get() = Companion.eventListeners

	var inTomograms: CommonJobData.DataId? by InputProp(config.tomograms)
	var inModel: CommonJobData.DataId? by InputProp(config.inModel)

	companion object : JobInfo {

		override val config = TomographyMissAlignInferNodeConfig
		override val dataType = JobInfo.DataType.TiltSeries
		override val dataClass = TomographyMissAlignInferData::class

		override fun fromDoc(doc: Document) = TomographyMissAlignInferJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { TomographyMissAlignInferArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { TomographyMissAlignInferArgs.fromDoc(it) }
			latestTiltSeriesId = doc.getString("latestTiltSeriesId")
			fromDoc(doc)
		}

		private fun TomographyMissAlignInferArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
			doc["filter"] = filter
			doc["filterCombo"] = filterCombo
		}

		private fun TomographyMissAlignInferArgs.Companion.fromDoc(doc: Document) =
			TomographyMissAlignInferArgs(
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
		TomographyMissAlignInferData(
			commonData(),
			args,
			diagramImageURL(),
			Database.instance.tiltSeries.count(idOrThrow)
		)

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()
		val newestArgs = args.newestOrThrow().args

		wwwDir.recreate()

		val upstreamJob = inTomograms?.resolveJob<Job>()
			?: throw IllegalStateException("no tomograms input configured")

		if (upstreamJob is FilteredJob) {
			upstreamJob.writeFiltersOrClear(dir, project.osUsername, chosenIdFilters(newestArgs.filter, newestArgs.filterCombo))
		}

		run {
			val excludeDir = dir / "next"
			val suffix = "_exclude_views.next"

			excludeDir.deleteDirRecursivelyAs(project.osUsername)
			excludeDir.createDirsIfNeededAs(project.osUsername)

			val exclusionsByTiltSeries = Database.instance.tiltExclusions.getForJob(idOrThrow)
			if (exclusionsByTiltSeries != null) {
				for ((tiltSeriesId, exclusionsByTiltIndex) in exclusionsByTiltSeries) {
					val file = excludeDir / "$tiltSeriesId$suffix"
					file.writerAs(project.osUsername).use { writer ->
						for ((tiltIndex, isExcluded) in exclusionsByTiltIndex) {
							if (isExcluded) {
								writer.write("0\t0\t$tiltIndex\n")
							}
						}
					}
				}
			}
		}

		val pypArgs = launchArgValues()
		pypArgs.dataMode = "tomo"

		// When a MissAlign train block is wired, prefer its model run over pretrained.
		inModel?.resolveJob<Job>()?.let { modelJob ->
			pypArgs["tomo_missalign", "use_pretrained"] = false
			// Train writes iteration checkpoints under warp/warp_tiltseries.
			pypArgs["tomo_missalign", "model_run"] = (modelJob.dir / "warp" / "warp_tiltseries").toString()
		}

		Pyp.pyp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		args.run()
		latestTiltSeriesId = null
		update()
	}

	fun diagramImageURL(): String {

		val size = ImageSize.Small

		return latestTiltSeriesId
			?.let { "/kv/jobs/$idOrThrow/data/$it/image/${size.id}" }
			?: return "/img/placeholder/${size.id}"
	}

	override fun wipeData() {

		Database.instance.tiltSeries.deleteAll(idOrThrow)
		Database.instance.tiltSeriesAvgRot.deleteAll(idOrThrow)
		Database.instance.tiltSeriesDriftMetadata.deleteAll(idOrThrow)
		Database.instance.jobPreprocessingFilters.deleteAll(idOrThrow)
		Database.instance.jobPreprocessingFilters.deleteAll("$idOrThrow/${PreprocessingFilterType.TABLE.name}")
		Database.instance.jobPreprocessingFilters.deleteAll("$idOrThrow/${PreprocessingFilterType.PLOT.name}")
		Database.instance.jobPreprocessingFilters.deleteAll("$idOrThrow/${PreprocessingFilterType.COMBO.name}")
		Database.instance.tiltExclusions.delete(idOrThrow)

		args.unrun()
		latestTiltSeriesId = null
		update()
	}

	override val filterableJobId get() = idOrThrow
	override val filters get() = PreprocessingFilters.ofJob(idOrThrow)

	override fun resolveFilter(filter: PreprocessingFilter): List<String> =
		FilteredJob.resolveFilterTiltSeries(idOrThrow, filter)

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}