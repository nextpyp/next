package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.TomographyMiloTrainNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson


class TomographyMiloTrainJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config), TiltSeriesesJob {

	val args = JobArgs<TomographyMiloTrainArgs>()
	override var latestTiltSeriesId: String? = null
	override val eventListeners get() = Companion.eventListeners

	var inTomograms: CommonJobData.DataId? by InputProp(config.tomograms)
	var inMovieParticles: CommonJobData.DataId? by InputProp(config.movieParticles)

	companion object : JobInfo {

		override val config = TomographyMiloTrainNodeConfig
		override val dataType = JobInfo.DataType.TiltSeries
		override val dataClass = TomographyMiloTrainData::class

		override fun fromDoc(doc: Document) = TomographyMiloTrainJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { TomographyMiloTrainArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { TomographyMiloTrainArgs.fromDoc(it) }
			fromDoc(doc)
		}

		private fun TomographyMiloTrainArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
			doc["filter"] = filter
			doc["filterCombo"] = filterCombo
		}

		private fun TomographyMiloTrainArgs.Companion.fromDoc(doc: Document) =
			TomographyMiloTrainArgs(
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
	}

	override fun isChanged() = args.hasNext()

	override suspend fun data(): TomographyMiloTrainData {
		try {
			recordLegacyClassSelectionOnParent()
		} catch (_: Throwable) {
			// Keep the train page usable if the parent eval cannot be updated.
		}
		return TomographyMiloTrainData(
			commonData(),
			args,
			diagramImageURL()
		)
	}

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()
		val newestArgs = args.newestOrThrow().args

		// clear caches
		wwwDir.recreate()

		// get the input jobs
		val upstreamJob = (inTomograms ?: inMovieParticles)?.resolveJob<Job>()
			?: throw IllegalStateException("no input configured")

		// write out the filter from the upstream job, if needed
		if (upstreamJob is FilteredJob) {
			upstreamJob.writeFiltersOrClear(dir, project.osUsername, chosenIdFilters(newestArgs.filter, newestArgs.filterCombo))
		}

		// build the args for PYP
		val pypArgs = launchArgValues()
		pypArgs.dataMode = "tomo"

		// Iterate uses the parent MiLoPYP (eval) cluster selection instead of the Class labels field.
		recordLegacyClassSelectionOnParent()
		applyParentClassLabels(pypArgs)

		Pyp.pyp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		// job was launched, move the args over
		args.run()
		update()
	}

	private fun applyParentClassLabels(pypArgs: ArgValues) {
		val useIterative = try {
			pypArgs.detectMiloUseIterative == true
		} catch (_: NoSuchElementException) {
			false
		}
		if (!useIterative) {
			return
		}
		val miloEval = parentMiloEval() ?: return
		val selected = miloEval.resolvedSelectedClusters()
		if (selected.isEmpty()) {
			return
		}
		try {
			pypArgs.detectMiloLabels = selected.joinToString(",")
			pypArgs.detectMiloExcludeLabels = false
		} catch (_: NoSuchElementException) {
			// detect_milo.labels is missing from this pyp_config
		}
	}

	/**
	 * Copy saved Class labels / Exclude labels onto the parent eval cluster selection
	 * so older train blocks keep working after those fields were removed from the form.
	 */
	fun recordLegacyClassSelectionOnParent() {
		val miloEval = parentMiloEval() ?: return
		if (miloEval.selectedClusters != null) {
			return
		}
		val included = legacyIncludedClusters(miloEval.numClusters()) ?: return
		miloEval.selectedClusters = included
		miloEval.update()
	}

	fun legacyIncludedClusters(numClusters: Int): List<Int>? {
		val values = newestMiloArgValues() ?: return null
		val useIterative = try {
			values.detectMiloUseIterative == true
		} catch (_: NoSuchElementException) {
			false
		}
		if (!useIterative) {
			return null
		}
		val labels = try {
			parseDetectMiloClassLabels(values.detectMiloLabels)
		} catch (_: NoSuchElementException) {
			return null
		}
		if (labels.isEmpty()) {
			return null
		}
		val exclude = try {
			values.detectMiloExcludeLabels == true
		} catch (_: NoSuchElementException) {
			false
		}
		return includedMiloClusters(labels, exclude, numClusters)
			.takeIf { it.isNotEmpty() }
	}

	private fun newestMiloArgValues(): ArgValues? {
		val toml = newestArgValues() ?: return null
		return try {
			toml.toArgValues(Backend.instance.pypArgsWithMicromon)
		} catch (_: Throwable) {
			null
		}
	}

	private fun parentMiloEval(): TomographyMiloEvalJob? {
		for (input in inputs) {
			val job = try {
				input.resolveJob<Job>()
			} catch (_: Exception) {
				null
			} ?: continue
			if (job is TomographyMiloEvalJob) {
				return job
			}
		}
		return null
	}

	fun diagramImageURL(): String =
		ITomographyMiloTrainService.resultsPath(idOrThrow)

	override fun wipeData() {

		Database.instance.particles.deleteAllParticles(idOrThrow)
		Database.instance.particleLists.deleteAll(idOrThrow)

		// also reset the finished args
		args.unrun()
		update()
	}

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}
