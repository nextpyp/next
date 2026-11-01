package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.SingleParticlePrismPypNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.PreprocessingFilterType
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson


class SingleParticlePrismPypJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config), FilteredJob, MicrographsJob {

	val args = JobArgs<SingleParticlePrismPypArgs>()
	override var latestMicrographId: String? = null
	override val eventListeners get() = Companion.eventListeners

	var inMicrographs: CommonJobData.DataId? by InputProp(config.inMicrographs)

	companion object : JobInfo {

		override val config = SingleParticlePrismPypNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = SingleParticlePrismPypData::class

		override fun fromDoc(doc: Document) = SingleParticlePrismPypJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { SingleParticlePrismPypArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { SingleParticlePrismPypArgs.fromDoc(it) }
			latestMicrographId = doc.getString("latestMicrographId")
			fromDoc(doc)
		}

		private fun SingleParticlePrismPypArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
			doc["filterTable"] = filterTable
			doc["filterCombo"] = filterCombo
		}

		private fun SingleParticlePrismPypArgs.Companion.fromDoc(doc: Document) =
			SingleParticlePrismPypArgs(
				values = doc.getString("values"),
				filterTable = doc.getString("filterTable"),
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
		SingleParticlePrismPypData(
			commonData(),
			args,
			diagramImageURL(),
			micrographCount()
		)

	private suspend fun micrographCount(): Long {
		val own = Database.instance.micrographs.count(idOrThrow)
		if (own > 0L) {
			return own
		}
		val upstreamJobId = inMicrographs?.jobId ?: return 0L
		return Database.instance.micrographs.count(upstreamJobId)
	}

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()
		val newestArgs = args.newestOrThrow().args

		wwwDir.recreate()

		val upstreamJob = inMicrographs?.resolveJob<Job>()
			?: throw IllegalStateException("no micrographs input configured")

		if (upstreamJob is FilteredJob) {
			upstreamJob.writeFiltersOrClear(
				dir,
				project.osUsername,
				chosenIdFilters(newestArgs.filterTable, newestArgs.filterCombo),
			)
		}

		val pypArgs = launchArgValues()
		pypArgs.dataMode = "spr"

		Pyp.pyp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		args.run()
		latestMicrographId = null
		update()
	}

	fun diagramImageURL(): String {
		val size = ImageSize.Small
		return "/kv/jobs/$idOrThrow/prismpyp/real/thumbnail_plot_umap/${size.id}"
	}

	override fun wipeData() {

		Database.instance.micrographs.deleteAll(idOrThrow)
		Database.instance.micrographsAvgRot.deleteAll(idOrThrow)
		Database.instance.jobPreprocessingFilters.deleteAll(idOrThrow)
		Database.instance.jobPreprocessingFilters.deleteAll("$idOrThrow/${PreprocessingFilterType.TABLE.name}")
		Database.instance.jobPreprocessingFilters.deleteAll("$idOrThrow/${PreprocessingFilterType.PLOT.name}")
		Database.instance.jobPreprocessingFilters.deleteAll("$idOrThrow/${PreprocessingFilterType.COMBO.name}")
		Database.instance.jobPreprocessingFilters.deleteAll("$idOrThrow/${PreprocessingFilterType.PRISMPYP.name}")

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
