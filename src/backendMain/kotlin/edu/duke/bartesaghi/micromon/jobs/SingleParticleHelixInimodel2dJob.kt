package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.readStringAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeStringAs
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.SingleParticleHelixInimodel2dNodeConfig
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.projects.RepresentativeImage
import edu.duke.bartesaghi.micromon.projects.RepresentativeImageType
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile


class SingleParticleHelixInimodel2dJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<SingleParticleHelixInimodel2dArgs>()
	var inRefinements: CommonJobData.DataId? by InputProp(config.refinementsIn)
	var latestReconstructionId: String? = null
	var jobInfoString: String? = null

	companion object : JobInfo {

		override val config = SingleParticleHelixInimodel2dNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = SingleParticleHelixInimodel2dData::class

		override fun fromDoc(doc: Document) = SingleParticleHelixInimodel2dJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { SingleParticleHelixInimodel2dArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { SingleParticleHelixInimodel2dArgs.fromDoc(it) }
			latestReconstructionId = doc.getString("latestReconstructionId")
			jobInfoString = doc.getString("jobInfoString")
			fromDoc(doc)
		}

		private fun SingleParticleHelixInimodel2dArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
		}

		private fun SingleParticleHelixInimodel2dArgs.Companion.fromDoc(doc: Document) =
			SingleParticleHelixInimodel2dArgs(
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
		SingleParticleHelixInimodel2dData(
			commonData(),
			args,
			diagramImageURL(),
			// Show class count from PYP ("N classes"), not rewritten particle totals.
			jobInfoString ?: ""
		)

	fun findUpstreamClass2dJob(): SingleParticleClass2dRefinementJob? {
		var current: Job? = inRefinements?.let { try { it.resolveJob<Job>() } catch (_: Exception) { null } }
		while (current != null) {
			if (current is SingleParticleClass2dRefinementJob) {
				return current
			}
			val parentInputs = current.inputs.toList()
			current = if (parentInputs.size == 1) {
				try { parentInputs[0].resolveJob<Job>() } catch (_: Exception) { null }
			} else null
		}
		return null
	}

	fun findUpstreamClassSelectionJob(): SingleParticleClassSelectionJob? {
		// Walk ancestors so Stack operations (or other blocks) between Class
		// Selection and helix still inherit the real selected-class list.
		var current: Job? = inRefinements?.let { try { it.resolveJob<Job>() } catch (_: Exception) { null } }
		while (current != null) {
			if (current is SingleParticleClassSelectionJob) {
				return current
			}
			val parentInputs = current.inputs.toList()
			current = if (parentInputs.size == 1) {
				try { parentInputs[0].resolveJob<Job>() } catch (_: Exception) { null }
			} else null
		}
		return null
	}

	fun selectDir() =
		dir / "relion" / "Select"

	/**
	 * After Class Selection, copy that block's selected classes.
	 * After 2D Classification, write every class so PYP uses the full set.
	 */
	suspend fun writeSelectedClassesFile() {
		val project = projectOrThrow()
		val outDir = selectDir()
		outDir.createDirsIfNeededAs(project.osUsername)
		val file = outDir / "selected_classes.txt"
		val parentSelection = findUpstreamClassSelectionJob()
		val text = if (parentSelection != null) {
			parentSelection.writeSelectedClassesFile()
			val src = parentSelection.selectDir() / "selected_classes.txt"
			if (src.exists() && src.isRegularFile()) {
				src.readStringAs(project.osUsername)
			} else {
				parentSelection.selectedClassNums().joinToString("\n")
			}
		} else {
			findUpstreamClass2dJob()?.allClassNums()?.joinToString("\n").orEmpty()
		}
		file.writeStringAs(project.osUsername, text)
	}

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()

		wwwDir.recreate()

		inRefinements?.resolveJob<Job>()
			?: throw IllegalStateException("no 2D classification input configured")

		writeSelectedClassesFile()

		val pypArgs = launchArgValues()
		pypArgs.dataMode = "spr"

		Pyp.pyp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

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
