package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.TomographyMissAlignTrainNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson
import org.slf4j.LoggerFactory


class TomographyMissAlignTrainJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config), TiltSeriesesJob {

	val args = JobArgs<TomographyMissAlignTrainArgs>()
	override var latestTiltSeriesId: String? = null
	override val eventListeners get() = Companion.eventListeners

	var inTomograms: CommonJobData.DataId? by InputProp(config.tomograms)

	companion object : JobInfo {

		override val config = TomographyMissAlignTrainNodeConfig
		override val dataType = JobInfo.DataType.TiltSeries
		override val dataClass = TomographyMissAlignTrainData::class

		override fun fromDoc(doc: Document) = TomographyMissAlignTrainJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { TomographyMissAlignTrainArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { TomographyMissAlignTrainArgs.fromDoc(it) }
			latestTiltSeriesId = doc.getString("latestTiltSeriesId")
			fromDoc(doc)
		}

		private fun TomographyMissAlignTrainArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
			doc["filter"] = filter
			doc["filterCombo"] = filterCombo
		}

		private fun TomographyMissAlignTrainArgs.Companion.fromDoc(doc: Document) =
			TomographyMissAlignTrainArgs(
				doc.getString("values"),
				doc.getString("filter"),
				doc.getString("filterCombo")
			)

		val eventListeners = TiltSeriesEventListeners(this)

		/** Open block views that want training metrics as pyp sends them. */
		class MetricsListeners {

			private val log = LoggerFactory.getLogger("MetricsListeners[${config.id}]")

			inner class Listener(val jobId: String) : AutoCloseable {

				var onMetrics: (suspend (MissAlignTrainingMetrics) -> Unit)? = null

				override fun close() {
					synchronized(listenersByJob) {
						listenersByJob[jobId]?.remove(this)
					}
				}
			}

			private val listenersByJob = HashMap<String,MutableList<Listener>>()

			fun add(jobId: String) =
				Listener(jobId).also {
					synchronized(listenersByJob) {
						listenersByJob.getOrPut(jobId) { ArrayList() }.add(it)
					}
				}

			suspend fun send(jobId: String, metrics: MissAlignTrainingMetrics) {
				val listeners = synchronized(listenersByJob) {
					listenersByJob[jobId]?.toList()
				} ?: return
				for (listener in listeners) {
					try {
						listener.onMetrics?.invoke(metrics)
					} catch (ex: Throwable) {
						log.error("training metrics listener failed", ex)
					}
				}
			}
		}
		val metricsListeners = MetricsListeners()
	}

	/** The latest training curves pyp sent for this job, if any. */
	fun trainingMetrics(): MissAlignTrainingMetrics? =
		Database.instance.missAlignTrainingMetrics.getJson(idOrThrow)
			?.let { TomographyMissAlignTrainService.parseTrainingMetrics(it) }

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
		TomographyMissAlignTrainData(
			commonData(),
			args,
			diagramImageURL()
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

		val pypArgs = launchArgValues()
		pypArgs.dataMode = "tomo"

		// a new run trains from scratch, so drop the previous run's curves
		Database.instance.missAlignTrainingMetrics.delete(idOrThrow)

		Pyp.pyp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		args.run()
		latestTiltSeriesId = null
		update()
	}

	fun diagramImageURL(): String =
		ITomographyMissAlignTrainService.trainResultsPath(idOrThrow)

	override fun wipeData() {
		Database.instance.tiltSeries.deleteAll(idOrThrow)
		Database.instance.missAlignTrainingMetrics.delete(idOrThrow)
		args.unrun()
		latestTiltSeriesId = null
		update()
	}

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}