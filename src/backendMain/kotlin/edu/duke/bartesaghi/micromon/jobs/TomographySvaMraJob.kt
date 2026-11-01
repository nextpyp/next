package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.TomographySvaMraNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson


class TomographySvaMraJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<TomographySvaArgs>()
	var movieRefinement: CommonJobData.DataId? by InputProp(config.movieRefinement)

	companion object : JobInfo {

		override val config = TomographySvaMraNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = TomographySvaMraData::class

		override fun newArgValues(inData: CommonJobData.DataId): ArgValues {
			val values = super.newArgValues(inData)
			values.svaMode = "3"
			return values
		}

		override fun fromDoc(doc: Document) = TomographySvaMraJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { TomographySvaArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { TomographySvaArgs.fromDoc(it) }
			fromDoc(doc)
		}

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

	override suspend fun data() =
		TomographySvaMraData(
			commonData(),
			args,
			ITomography3DAVGService.referencesImagePath(idOrThrow, 1, ImageSize.Small),
			if (svaHasFinishedRun()) pypParametersOrNewestArgs().svaJobInfoString() else ""
		)

	override suspend fun launch(runId: Int) {
		val project = projectOrThrow()
		wwwDir.recreate()
		writeSelectedTiltSeriesFilter(args.newestOrThrow().args.filter, args.newestOrThrow().args.filterCombo)
		val pypArgs = launchArgValues()
		pypArgs.dataMode = "tomo"
		applySvaModeAndIteration(pypArgs, "3")
		upstreamRefine()?.let { refine ->
			val selected = refine.compactedSelectedClassNums()
			if (selected.isNotEmpty()) {
				pypArgs.svaClassSelection = selected.joinToString(",")
			}
		}
		Pyp.svm.launch(project, runId, pypArgs, "Launch", "pyp_launch")
		args.run()
		update()
	}

	private fun upstreamRefine(): TomographySvaRefineJob? {
		var current: Job? = movieRefinement?.let { try { it.resolveJob<Job>() } catch (_: Exception) { null } }
		while (current != null) {
			if (current is TomographySvaRefineJob) {
				return current
			}
			val parents = current.inputs.toList()
			current = if (parents.size == 1) {
				try { parents[0].resolveJob<Job>() } catch (_: Exception) { null }
			} else null
		}
		return null
	}

	override fun wipeData() {
		args.forceUnrun()
		clearSvaRunMetadata()
		update()
	}

	override fun newestArgValues(): ArgValuesToml? = args.newest()?.args?.values
	override fun finishedArgValues(): ArgValuesToml? = args.finished?.values

	fun params() = svaParams()
	fun avgDir() = svaAvgDir()
}
