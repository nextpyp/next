package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.SingleParticleHelixToolboxNodeConfig
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.projects.RepresentativeImage
import edu.duke.bartesaghi.micromon.projects.RepresentativeImageType
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson


/** Status written when relion_helix_toolbox publishes a map and its rise and twist. */
interface HelixToolboxStatus : ImageHandlerStatus {
	var helicalSymmetry: String?
}


class SingleParticleHelixToolboxJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config), HelixToolboxStatus {

	val args = JobArgs<SingleParticleHelixToolboxArgs>()
	var inRefinements: CommonJobData.DataId? by InputProp(config.refinements)
	override var latestReconstructionId: String? = null
	override var mapSize: String? = null
	override var densityRange: String? = null
	override var helicalSymmetry: String? = null

	companion object : JobInfo {

		override val config = SingleParticleHelixToolboxNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = SingleParticleHelixToolboxData::class

		override fun fromDoc(doc: Document) = SingleParticleHelixToolboxJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { SingleParticleHelixToolboxArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { SingleParticleHelixToolboxArgs.fromDoc(it) }
			latestReconstructionId = doc.getString("latestReconstructionId")
			mapSize = doc.getString("mapSize")
			densityRange = doc.getString("densityRange")
			helicalSymmetry = doc.getString("helicalSymmetry")
			fromDoc(doc)
		}

		private fun SingleParticleHelixToolboxArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
		}

		private fun SingleParticleHelixToolboxArgs.Companion.fromDoc(doc: Document) =
			SingleParticleHelixToolboxArgs(
				doc.getString("values")
			)
	}

	override fun createDoc(doc: Document) {
		super.createDoc(doc)
		doc["finishedArgs"] = args.finished?.toDoc()
		doc["nextArgs"] = args.next?.toDoc()
		doc["mapSize"] = mapSize
		doc["densityRange"] = densityRange
		doc["helicalSymmetry"] = helicalSymmetry
	}

	override fun updateDoc(updates: MutableList<Bson>) {
		super.updateDoc(updates)
		updates.add(Updates.set("finishedArgs", args.finished?.toDoc()))
		updates.add(Updates.set("nextArgs", args.next?.toDoc()))
		updates.add(Updates.set("latestReconstructionId", latestReconstructionId))
		updates.add(Updates.set("mapSize", mapSize))
		updates.add(Updates.set("densityRange", densityRange))
		updates.add(Updates.set("helicalSymmetry", helicalSymmetry))
	}

	override fun isChanged() = args.hasNext()

	override suspend fun data() =
		SingleParticleHelixToolboxData(
			commonData(),
			args,
			diagramImageURL(),
			mapSize.orEmpty(),
			densityRange.orEmpty(),
			helicalSymmetry.orEmpty()
		)

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()

		wwwDir.recreate()

		val pypArgs = launchArgValues()

		Pyp.rht.launch(project, runId, pypArgs, "Launch", "pyp_launch")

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

	fun diagramImageURL(): String =
		representativeImage()?.let { representativeImageUrl(it) }
			?: "img/placeholder/${ImageSize.Small.id}"

	override suspend fun finished() {
		Project.representativeImages[userId, projectId, RepresentativeImageType.Map, idOrThrow] = representativeImage()
	}

	override fun wipeData() {

		Database.instance.reconstructions.deleteAll(idOrThrow)
		Database.instance.refinements.deleteAll(idOrThrow)

		args.unrun()
		latestReconstructionId = null
		mapSize = null
		densityRange = null
		helicalSymmetry = null
		update()
	}

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}
