package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.User
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.authJobOrThrow
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.TomographyMergeDataNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyImportDataPureNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyPreprocessingNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyPurePreprocessingNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyWarpPreprocessingNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.sessions.TomographySession
import edu.duke.bartesaghi.micromon.sessions.authSessionForReadOrThrow
import edu.duke.bartesaghi.micromon.sessions.pypNamesOrThrow
import org.bson.Document
import org.bson.conversions.Bson


class TomographyMergeDataJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config), FilteredJob, TiltSeriesesJob {

	val args = JobArgs<TomographyMergeDataArgs>()
	override var latestTiltSeriesId: String? = null
	override val eventListeners get() = Companion.eventListeners

	companion object : JobInfo {

		override val config = TomographyMergeDataNodeConfig
		override val dataType = JobInfo.DataType.TiltSeries
		override val dataClass = TomographyMergeDataData::class

		override fun fromDoc(doc: Document) = TomographyMergeDataJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			fromDoc(doc)
			args.finished = doc.getDocument("finishedArgs")?.let { mergeDataArgsFromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { mergeDataArgsFromDoc(it) }
			latestTiltSeriesId = doc.getString("latestTiltSeriesId")
		}

		private fun TomographyMergeDataArgs.toDoc() = Document().also { doc ->
			doc["sources"] = sources.map { source ->
				Document().apply {
					put("type", source.type.name.lowercase())
					put("id", source.id)
					source.gainReference?.let { put("gainReference", it) }
				}
			}
			doc["values"] = values
		}

		private fun mergeDataArgsFromDoc(doc: Document) =
			TomographyMergeDataArgs(
				doc.getList("sources", Document::class.java)?.map { sourceDoc ->
					val type = when (sourceDoc.getString("type")) {
						"session" -> TomographyMergeSourceType.Session
						"preprocessing" -> TomographyMergeSourceType.Preprocessing
						else -> throw IllegalArgumentException("unknown merge source type in database")
					}
					TomographyMergeDataSource(
						type,
						sourceDoc.getString("id"),
						sourceDoc.getString("gainReference")
					)
				} ?: emptyList(),
				doc.getString("values") ?: ""
			)

		val eventListeners = TiltSeriesEventListeners(this)

		private val VALID_SOURCE_JOB_CONFIG_IDS = setOf(
			TomographyPreprocessingNodeConfig.id,
			TomographyPurePreprocessingNodeConfig.id,
			TomographyWarpPreprocessingNodeConfig.id,
			TomographyMergeDataNodeConfig.id,
			TomographyImportDataPureNodeConfig.id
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

	override suspend fun data() =
		TomographyMergeDataData(
			commonData(),
			args,
			diagramImageURL(),
			Database.instance.tiltSeries.count(idOrThrow),
			Database.instance.particles.countAllParticles(idOrThrow, ParticlesList.AutoParticles)
		)

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()

		wwwDir.recreate()

		val newestArgs = args.newestOrThrow().args
		if (newestArgs.sources.isEmpty()) {
			throw IllegalArgumentException("merge requires at least one source")
		}

		val user = Database.instance.users.getUser(userId)
			?: throw NoSuchElementException("no logged in user")

		val dataParent = newestArgs.sources
			.map { resolveSourcePath(user, it) }
			.joinToString(",")

		val pypArgs = launchArgValues()
		pypArgs.dataMode = "tomo"
		pypArgs.dataImport = true
		pypArgs.dataParent = dataParent

		val gainReferences = newestArgs.sources.map { it.gainReference }
		if (gainReferences.any { !it.isNullOrEmpty() }) {
			pypArgs.args.gainReference?.let { gainArg ->
				pypArgs[gainArg] = gainReferences.toDataGainCommaSeparated()
			}
		}

		Pyp.pyp.launch(project, runId, pypArgs, "Import Tomography Merge", "pyp_import")

		args.run()
		latestTiltSeriesId = null
		update()
	}

	override fun wipeData() {
		args.unrun()
		latestTiltSeriesId = null
		update()
	}

	private fun resolveSourcePath(user: User, source: TomographyMergeDataSource): String =
		when (source.type) {
			TomographyMergeSourceType.Session -> {
				val session = user.authSessionForReadOrThrow(source.id) as TomographySession
				session.pypDir(session.newestArgs().pypNamesOrThrow()).toString()
			}
			TomographyMergeSourceType.Preprocessing -> {
				val job = Job.fromIdOrThrow(source.id)
				if (job.baseConfig.id !in Companion.VALID_SOURCE_JOB_CONFIG_IDS) {
					throw IllegalArgumentException("job ${source.id} is not a valid merge source block")
				}
				user.authProjectOrThrow(ProjectPermission.Read, job.userId, job.projectId)
				user.authJobOrThrow(ProjectPermission.Read, source.id)
				job.dir.toString()
			}
		}

	fun diagramImageURL(): String {

		val size = ImageSize.Small

		return latestTiltSeriesId
			?.let { "/kv/jobs/$idOrThrow/data/$it/image/${size.id}" }
			?: "/img/placeholder/${size.id}"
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
