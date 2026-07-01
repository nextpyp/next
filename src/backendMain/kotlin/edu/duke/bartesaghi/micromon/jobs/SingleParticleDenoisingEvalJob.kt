package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.SingleParticleDenoisingEvalNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.PreprocessingFilterType
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson


class SingleParticleDenoisingEvalJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config), MicrographsJob {

	val args = JobArgs<SingleParticleDenoisingEvalArgs>()
	override var latestMicrographId: String? = null
	override val eventListeners get() = Companion.eventListeners

	var inMicrographs: CommonJobData.DataId? by InputProp(config.inMicrographs)
	var inModel: CommonJobData.DataId? by InputProp(config.inModel)

	companion object : JobInfo {

		override val config = SingleParticleDenoisingEvalNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = SingleParticleDenoisingEvalData::class

		override fun fromDoc(doc: Document) = SingleParticleDenoisingEvalJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { SingleParticleDenoisingEvalArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { SingleParticleDenoisingEvalArgs.fromDoc(it) }
			latestMicrographId = doc.getString("latestMicrographId")
			fromDoc(doc)
		}

		private fun SingleParticleDenoisingEvalArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
			doc["filterTable"] = filterTable
			doc["filterPrismpyp"] = filterPrismpyp
		}

		private fun SingleParticleDenoisingEvalArgs.Companion.fromDoc(doc: Document) =
			SingleParticleDenoisingEvalArgs(
				values = doc.getString("values"),
				filterTable = doc.getString("filterTable"),
				filterPrismpyp = doc.getString("filterPrismpyp")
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
		SingleParticleDenoisingEvalData(
			commonData(),
			args,
			diagramImageURL(),
			Database.instance.micrographs.count(idOrThrow)
		)

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()
		val newestArgs = args.newestOrThrow().args

		// clear caches
		wwwDir.recreate()

		// get the input job (either the trained model or the micrographs directly)
		val upstreamJob = (inModel ?: inMicrographs)?.resolveJob<Job>()
			?: throw IllegalStateException("no input configured")

		if (upstreamJob is FilteredJob) {
			newestArgs.filterTable?.let { name ->
				upstreamJob.writeFilter(name, dir, project.osUsername, PreprocessingFilterType.TABLE)
			}
			newestArgs.filterPrismpyp?.let { name ->
				upstreamJob.writeFilter(name, dir, project.osUsername, PreprocessingFilterType.PRISMPYP)
			}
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
		// show the denoised (_den.webp) image, since that's this block's output
		return latestMicrographId
			?.let { "/kv/jobs/$idOrThrow/data/$it/denoised/${size.id}" }

			// or just use a placeholder
			?: return "/img/placeholder/${size.id}"
	}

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
