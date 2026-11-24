package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.mongo.getListOfNullables
import edu.duke.bartesaghi.micromon.nodes.TomographyMiloEvalNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson


class TomographyMiloEvalJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config), TiltSeriesesJob {

	val args = JobArgs<TomographyMiloEvalArgs>()
	override var latestTiltSeriesId: String? = null
	override val eventListeners get() = Companion.eventListeners

	var inTomograms: CommonJobData.DataId? by InputProp(config.tomograms)
	var inModel: CommonJobData.DataId? by InputProp(config.model)

	/** Null means every cluster is selected. */
	var selectedClusters: List<Int>? = null

	companion object : JobInfo {

		override val config = TomographyMiloEvalNodeConfig
		override val dataType = JobInfo.DataType.TiltSeries
		override val dataClass = TomographyMiloEvalData::class

		override fun fromDoc(doc: Document) = TomographyMiloEvalJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { TomographyMiloEvalArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { TomographyMiloEvalArgs.fromDoc(it) }
			selectedClusters = doc.getListOfNullables<Number>("selectedClusters")
				?.mapNotNull { it?.toInt() }
			fromDoc(doc)
		}

		private fun TomographyMiloEvalArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
			doc["filter"] = filter
			doc["filterCombo"] = filterCombo
		}

		private fun TomographyMiloEvalArgs.Companion.fromDoc(doc: Document) =
			TomographyMiloEvalArgs(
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
		selectedClusters?.let { doc["selectedClusters"] = it }
	}

	override fun updateDoc(updates: MutableList<Bson>) {
		super.updateDoc(updates)
		updates.add(Updates.set("finishedArgs", args.finished?.toDoc()))
		updates.add(Updates.set("nextArgs", args.next?.toDoc()))
		if (selectedClusters != null) {
			updates.add(Updates.set("selectedClusters", selectedClusters))
		} else {
			updates.add(Updates.unset("selectedClusters"))
		}
	}

	override fun isChanged() = args.hasNext()

	override suspend fun data(): TomographyMiloEvalData {
		importLegacyClassSelectionFromDownstream()
		return TomographyMiloEvalData(
			commonData(),
			args,
			diagramImageURL(),
			args.finished
				?.let { Database.instance.particles.countAllParticles(idOrThrow, ParticlesList.AutoParticles) }
				?: 0,
			resolvedSelectedClusters(),
			numClusters(),
			clusterInfos()
		)
	}

	fun numClusters(): Int {
		// what pyp actually produced wins over any parameter source
		MiloClusterCounts.numClusters(dir)?.let { return it }

		val fromParams = pypParameters()?.detectMiloNumClustersOrNull
		if (fromParams != null && fromParams > 0) {
			return fromParams
		}
		// this block's own args next: upstream blocks (eg MiLoPYP train) hide this
		// parameter, so their stored value is usually just the default (60)
		val own = (finishedArgValues() ?: newestArgValues())
			?.toArgValues(Backend.instance.pypArgsWithMicromon)
			?.detectMiloNumClustersOrNull
		if (own != null && own > 0) {
			return own
		}
		for (input in listOf(inModel, inTomograms)) {
			val job = try {
				input?.resolveJob<Job>()
			} catch (_: Throwable) {
				null
			} ?: continue
			val values = (job.finishedArgValues() ?: job.newestArgValues())
				?.toArgValues(Backend.instance.pypArgsWithMicromon)
				?: continue
			val n = values.detectMiloNumClustersOrNull
			if (n != null && n > 0) {
				return n
			}
		}
		return 0
	}

	fun resolvedSelectedClusters(): List<Int> {
		val n = numClusters()
		if (n <= 0) {
			return emptyList()
		}
		val selected = selectedClusters ?: (1..n).toList()
		return selected.filter { it in 1..n }.distinct().sorted()
	}

	fun clusterInfos(): List<MiloClusterInfo> {
		val n = numClusters()
		if (n <= 0) {
			return emptyList()
		}
		val counts = MiloClusterCounts.read(dir, n)
		return (1..n).map { clusterNum ->
			MiloClusterInfo(clusterNum, counts.getOrElse(clusterNum - 1) { 0 })
		}
	}

	fun clusterSelection(): MiloClusterSelection {
		importLegacyClassSelectionFromDownstream()
		return MiloClusterSelection(
			selectedClusters = resolvedSelectedClusters(),
			numClusters = numClusters(),
			clusters = clusterInfos()
		)
	}

	/**
	 * Older MiLoPYP (train) blocks stored the iterate class filter as Class labels.
	 * Copy that onto this eval block once, if the user has not already used the cluster matrix.
	 */
	private fun importLegacyClassSelectionFromDownstream() {
		if (selectedClusters != null) {
			return
		}
		val n = numClusters()
		if (n <= 0) {
			return
		}
		val included = try {
			Job.allFromProject(userId, projectId)
				.filterIsInstance<TomographyMiloTrainJob>()
				.filter { it.inputs.hasJob(idOrThrow) }
				.mapNotNull { it.legacyIncludedClusters(n) }
				.firstOrNull()
		} catch (_: Throwable) {
			null
		} ?: return
		try {
			selectedClusters = included
			update()
		} catch (_: Throwable) {
			selectedClusters = included
		}
	}

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()
		val newestArgs = args.newestOrThrow().args

		// clear caches
		wwwDir.recreate()

		// get the input jobs
		val upstreamJob = (inModel ?: inTomograms)?.resolveJob<Job>()
			?: throw IllegalStateException("no input configured")

		// write out the filter from the upstream job, if needed
		if (upstreamJob is FilteredJob) {
			upstreamJob.writeFiltersOrClear(dir, project.osUsername, chosenIdFilters(newestArgs.filter, newestArgs.filterCombo))
		}

		// build the args for PYP
		val pypArgs = launchArgValues()
		pypArgs.dataMode = "tomo"

		Pyp.pyp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		// job was launched, move the args over
		args.run()
		update()
	}

	fun diagramImageURL(): String =
		ITomographyMiloEvalService.results2dPath(idOrThrow, ImageSize.Small)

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
