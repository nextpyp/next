package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionClass3dNodeConfig
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.projects.RepresentativeImage
import edu.duke.bartesaghi.micromon.projects.RepresentativeImageType
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson


class SingleParticleRelionClass3dJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<SingleParticleRelionClass3dArgs>()
	var inRefinement: CommonJobData.DataId? by InputProp(config.refinement)
	var inRefinements: CommonJobData.DataId? by InputProp(config.refinementsIn)
	var latestReconstructionId: String? = null
	var jobInfoString: String? = null

	companion object : JobInfo {

		override val config = SingleParticleRelionClass3dNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = SingleParticleRelionClass3dData::class

		override fun fromDoc(doc: Document) = SingleParticleRelionClass3dJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { SingleParticleRelionClass3dArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { SingleParticleRelionClass3dArgs.fromDoc(it) }
			latestReconstructionId = doc.getString("latestReconstructionId")
			jobInfoString = doc.getString("jobInfoString")
			fromDoc(doc)
		}

		private fun SingleParticleRelionClass3dArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
		}

		private fun SingleParticleRelionClass3dArgs.Companion.fromDoc(doc: Document) =
			SingleParticleRelionClass3dArgs(
				doc.getString("values")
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
		updates.add(Updates.set("latestReconstructionId", latestReconstructionId))
		updates.add(Updates.set("jobInfoString", jobInfoString))
	}

	override fun isChanged() = args.hasNext()

	override suspend fun data() =
		SingleParticleRelionClass3dData(
			commonData(),
			args,
			diagramImageURL(),
			try {
				jobInfoWithSourceParticleCounts(jobInfoString ?: "")
			} catch (_: Throwable) {
				jobInfoString ?: ""
			}
		)

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()

		wwwDir.recreate()

		(inRefinements ?: inRefinement)?.resolveJob<Job>()
			?: throw IllegalStateException("no refinement input configured")

		val pypArgs = launchArgValues()
		pypArgs.dataMode = "spr"
		pypArgs.extractFmt = "frealign"

		Pyp.csp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		args.clearRelionContinue({ it.values }) { pending, values -> pending.copy(values = values) }
		args.run()
		update()
	}

	private fun latestReconstruction(): Reconstruction? =
		latestReconstructionId
			?.let { Reconstruction.get(idOrThrow, it) }

	override fun representativeImage() =
		latestReconstruction()?.representativeImage()

	override fun representativeImageUrl(repImage: RepresentativeImage) =
		Reconstruction.representativeImageUrl(idOrThrow, repImage)

	override suspend fun finished() {
		Project.representativeImages[userId, projectId, RepresentativeImageType.Map, idOrThrow] = representativeImage()
	}

	override fun wipeData() {
		Database.instance.reconstructions.deleteAll(idOrThrow)
		Database.instance.refinements.deleteAll(idOrThrow)
		args.unrun()
		latestReconstructionId = null
		jobInfoString = null
		Project.representativeImages[userId, projectId, RepresentativeImageType.Map, idOrThrow] = null
		update()
	}

	fun diagramImageURL(): String =
		representativeImage()?.let { representativeImageUrl(it) }
			?: "img/placeholder/${ImageSize.Small.id}"

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}
