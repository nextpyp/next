package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.authJobOrThrow
import edu.duke.bartesaghi.micromon.mongo.authProjectOrThrow
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.SingleParticleMergeDataNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticlePreprocessingNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.User
import edu.duke.bartesaghi.micromon.sessions.SingleParticleSession
import edu.duke.bartesaghi.micromon.sessions.authSessionForReadOrThrow
import edu.duke.bartesaghi.micromon.sessions.pypNamesOrThrow
import org.bson.Document
import org.bson.conversions.Bson


class SingleParticleMergeDataJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config), FilteredJob, MicrographsJob {

	val args = JobArgs<SingleParticleMergeDataArgs>()
	override var latestMicrographId: String? = null
	override val eventListeners get() = Companion.eventListeners

	companion object : JobInfo {

		override val config = SingleParticleMergeDataNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = SingleParticleMergeDataData::class

		override fun fromDoc(doc: Document) = SingleParticleMergeDataJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			fromDoc(doc)
			args.finished = doc.getDocument("finishedArgs")?.let { mergeDataArgsFromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { mergeDataArgsFromDoc(it) }
			latestMicrographId = doc.getString("latestMicrographId")
		}

		private fun SingleParticleMergeDataArgs.toDoc() = Document().also { doc ->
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
			SingleParticleMergeDataArgs(
				doc.getList("sources", Document::class.java)?.map { sourceDoc ->
					val type = when (sourceDoc.getString("type")) {
						"session" -> SingleParticleMergeSourceType.Session
						"preprocessing" -> SingleParticleMergeSourceType.Preprocessing
						else -> throw IllegalArgumentException("unknown merge source type in database")
					}
					SingleParticleMergeDataSource(
						type,
						sourceDoc.getString("id"),
						sourceDoc.getString("gainReference")
					)
				} ?: emptyList(),
				doc.getString("values") ?: ""
			)

		val eventListeners = MicrographEventListeners(this)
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
		SingleParticleMergeDataData(
			commonData(),
			args,
			diagramImageURL(),
			Database.instance.micrographs.count(idOrThrow),
			Database.instance.particles.countAllParticles(idOrThrow, ParticlesList.AutoParticles)
		)

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()

		// clear caches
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

		// build the args for PYP
		val pypArgs = launchArgValues()
		pypArgs.dataMode = "spr"
		pypArgs.dataImport = true
		pypArgs.dataRetrieve = true
		pypArgs.dataParent = dataParent

		val gainReferences = newestArgs.sources.map { it.gainReference }
		if (gainReferences.any { !it.isNullOrEmpty() }) {
			pypArgs.args.gainReference?.let { gainArg ->
				pypArgs[gainArg] = gainReferences.toDataGainCommaSeparated()
			}
		}

		Pyp.pyp.launch(project, runId, pypArgs, "Import Single Particle Merge", "pyp_import")

		// job was launched, move the args over
		args.run()
		latestMicrographId = null
		update()
	}

	override fun wipeData() {
		args.unrun()
		latestMicrographId = null
		update()
	}

	private fun resolveSourcePath(user: User, source: SingleParticleMergeDataSource): String =
		when (source.type) {
			SingleParticleMergeSourceType.Session -> {
				val session = user.authSessionForReadOrThrow(source.id) as SingleParticleSession
				session.pypDir(session.newestArgs().pypNamesOrThrow()).toString()
			}
			SingleParticleMergeSourceType.Preprocessing -> {
				val job = Job.fromIdOrThrow(source.id)
				if (job.baseConfig.id != SingleParticlePreprocessingNodeConfig.id) {
					throw IllegalArgumentException("job ${source.id} is not a pre-processing block")
				}
				user.authProjectOrThrow(ProjectPermission.Read, job.userId, job.projectId)
				user.authJobOrThrow(ProjectPermission.Read, source.id) // read access to source block
				job.dir.toString()
			}
		}

	fun diagramImageURL(): String {

		val size = ImageSize.Small

		return latestMicrographId
			?.let { "/kv/jobs/$idOrThrow/data/$it/image/${size.id}" }
			?: "/img/placeholder/${size.id}"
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
