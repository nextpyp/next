package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.SingleParticleClass2dRefinementNodeConfig
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.projects.RepresentativeImage
import edu.duke.bartesaghi.micromon.projects.RepresentativeImageType
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.PreprocessingFilterType
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson


class SingleParticleClass2dRefinementJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<SingleParticleClass2dRefinementArgs>()
	var inRefinement: CommonJobData.DataId? by InputProp(config.refinement)
	var latestTwoDClassesId: String? = null

	companion object : JobInfo {

		override val config = SingleParticleClass2dRefinementNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = SingleParticleClass2dRefinementData::class

		override fun fromDoc(doc: Document) = SingleParticleClass2dRefinementJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { SingleParticleClass2dRefinementArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { SingleParticleClass2dRefinementArgs.fromDoc(it) }
			latestTwoDClassesId = doc.getString("latestTwoDClassesId")
			fromDoc(doc)
		}

		private fun SingleParticleClass2dRefinementArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
			doc["filterTable"] = filterTable
			doc["filterPrismpyp"] = filterPrismpyp
		}

		private fun SingleParticleClass2dRefinementArgs.Companion.fromDoc(doc: Document): SingleParticleClass2dRefinementArgs {
			val values = doc.getString("values")
			val filterTable = doc.getString("filterTable")
			val filterPrismpyp = doc.getString("filterPrismpyp")
			return SingleParticleClass2dRefinementArgs(
				values = values,
				filterTable = filterTable,
				filterPrismpyp = filterPrismpyp
			)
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
		updates.add(Updates.set("latestTwoDClassesId", latestTwoDClassesId))
	}

	override fun isChanged() = args.hasNext()

	override suspend fun data(): SingleParticleClass2dRefinementData {
		// Traverse upstream job chain to find the source preprocessing job with micrograph/particle data
		var numMicrographs = 0L
		var numParticles = 0L
		var upstream: Job? = inRefinement?.let { try { it.resolveJob<Job>() } catch (_: Exception) { null } }
		while (upstream != null) {
			val count = Database.instance.micrographs.count(upstream.idOrThrow)
			if (count > 0L) {
				numMicrographs = count
				numParticles = Database.instance.particles.countAllParticles(upstream.idOrThrow, ParticlesList.AutoParticles)
				break
			}
			val parentInputs = upstream.inputs.toList()
			upstream = if (parentInputs.size == 1) {
				try { parentInputs[0].resolveJob<Job>() } catch (_: Exception) { null }
			} else null
		}
		return SingleParticleClass2dRefinementData(
			commonData(),
			args,
			diagramImageURL(),
			numMicrographs,
			numParticles
		)
	}

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()
		val newestArgs = args.newestOrThrow().args

		// clear caches
		wwwDir.recreate()

		val upstreamJob = inRefinement?.resolveJob<Job>()
			?: throw IllegalStateException("no refinement input configured")

		// write out filters from the upstream job, if needed
		if (upstreamJob is FilteredJob) {
			val tableName = newestArgs.filterTable
			if (tableName != null) {
				upstreamJob.writeFilter(tableName, dir, project.osUsername, PreprocessingFilterType.TABLE)
			}
			newestArgs.filterPrismpyp?.let { name ->
				upstreamJob.writeFilter(name, dir, project.osUsername, PreprocessingFilterType.PRISMPYP)
			}
		}

		// build the args for PYP
		val pypArgs = launchArgValues()
		pypArgs.dataMode = "spr"
		pypArgs.extractFmt = "frealign"

		Pyp.pyp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		// job was launched, move the args over
		args.run()
		update()
	}

	override fun representativeImage(): RepresentativeImage? =
		latestTwoDClassesId?.let { id ->
			RepresentativeImage(Document().apply { this["twoDClassesId"] = id })
		}

	override fun representativeImageUrl(repImage: RepresentativeImage): String? =
		repImage.params?.getString("twoDClassesId")
			?.let { "/kv/jobs/${idOrThrow}/2dClasses/$it/image/${ImageSize.Small.id}" }

	override suspend fun finished() {

		// update the representative image
		Project.representativeImages[userId, projectId, RepresentativeImageType.Map, idOrThrow] = representativeImage()
	}

	override fun wipeData() {

		// remove 2D class data
		Database.instance.twoDClasses.deleteAll(idOrThrow)

		// also reset the finished args
		args.unrun()
		latestTwoDClassesId = null
		update()
	}

	override suspend fun afterWipeData() {
		RefinementJobs.eventListeners.sendCleared(idOrThrow)
	}

	fun diagramImageURL(): String =
		latestTwoDClassesId
			?.let { "/kv/jobs/${idOrThrow}/2dClasses/$it/image/${ImageSize.Small.id}" }
			?: "img/placeholder/${ImageSize.Small.id}"

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}
