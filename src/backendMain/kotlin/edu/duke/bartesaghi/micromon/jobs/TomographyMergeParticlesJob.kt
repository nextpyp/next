package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.User
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.authJobOrThrow
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.TomographyMergeParticlesNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.sessions.TomographySession
import edu.duke.bartesaghi.micromon.sessions.authSessionForReadOrThrow
import edu.duke.bartesaghi.micromon.sessions.pypNamesOrThrow
import org.bson.Document
import org.bson.conversions.Bson


class TomographyMergeParticlesJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config), FilteredJob, TiltSeriesesJob {

	val args = JobArgs<TomographyMergeParticlesArgs>()
	override var latestTiltSeriesId: String? = null
	override val eventListeners get() = Companion.eventListeners

	companion object : JobInfo {

		override val config = TomographyMergeParticlesNodeConfig
		override val dataType = JobInfo.DataType.TiltSeries
		override val dataClass = TomographyMergeParticlesData::class

		override fun fromDoc(doc: Document) = TomographyMergeParticlesJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			fromDoc(doc)
			args.finished = doc.getDocument("finishedArgs")?.let { mergeParticlesArgsFromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { mergeParticlesArgsFromDoc(it) }
			latestTiltSeriesId = doc.getString("latestTiltSeriesId")
		}

		private fun TomographyMergeParticlesArgs.toDoc() = Document().also { doc ->
			doc["sources"] = sources.map { source ->
				Document().apply {
					put("id", source.id)
					put("type", source.type.name.lowercase())
				}
			}
			doc["values"] = values
		}

		private fun mergeParticlesArgsFromDoc(doc: Document) =
			TomographyMergeParticlesArgs(
				doc.getList("sources", Document::class.java)?.map { sourceDoc ->
					val type = when (sourceDoc.getString("type")) {
						null, "block" -> TomographyMergeParticlesSourceType.Block
						"session" -> TomographyMergeParticlesSourceType.Session
						else -> throw IllegalArgumentException("unknown particles source type in database")
					}
					TomographyMergeParticlesSource(sourceDoc.getString("id"), type)
				} ?: emptyList(),
				doc.getString("values") ?: ""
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

	override suspend fun data() =
		TomographyMergeParticlesData(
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
			throw IllegalArgumentException("import requires at least one source")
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

		Pyp.pyp.launch(project, runId, pypArgs, "Import Tomography Particles", "pyp_import")

		args.run()
		latestTiltSeriesId = null
		update()
	}

	override fun wipeData() {
		args.unrun()
		latestTiltSeriesId = null
		update()
	}

	private fun resolveSourcePath(user: User, source: TomographyMergeParticlesSource): String =
		when (source.type) {
			TomographyMergeParticlesSourceType.Session -> {
				val session = user.authSessionForReadOrThrow(source.id) as? TomographySession
					?: throw IllegalArgumentException("session ${source.id} is not a tomography session")
				session.pypDir(session.newestArgs().pypNamesOrThrow()).toString()
			}
			TomographyMergeParticlesSourceType.Block -> {
				val job = Job.fromIdOrThrow(source.id)
				if (job.baseConfig.id !in config.validSourceNodeIds) {
					throw IllegalArgumentException("job ${source.id} does not produce particles")
				}
				user.authProjectOrThrow(ProjectPermission.Read, job.userId, job.projectId)
				user.authJobOrThrow(ProjectPermission.Read, source.id) // read access to source block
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
