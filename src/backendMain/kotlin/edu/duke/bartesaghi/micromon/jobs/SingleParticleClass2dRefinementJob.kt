package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.SingleParticleClass2dRefinementNodeConfig
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.projects.RepresentativeImage
import edu.duke.bartesaghi.micromon.projects.RepresentativeImageType
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.Class2dSplitIds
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
	var inRefinements: CommonJobData.DataId? by InputProp(config.refinementsIn)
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
		return SingleParticleClass2dRefinementData(
			commonData(),
			args,
			diagramImageURL(),
			allClassNums().size.toLong(),
			spaDisplayedParticleCountForDisplay()
		)
	}

	fun splitIndexes(): List<Int> {
		summary?.splitIndexes?.takeIf { it.isNotEmpty() }?.let { return it }
		return TwoDClasses.getAll(idOrThrow)
			.mapNotNull { it.splitIndex ?: Class2dSplitIds.parseSplitIndex(it.twoDClassesId) }
			.distinct()
			.sorted()
	}

	fun extractedParticleCount(): Long =
		storedDisplayedParticleCount() ?: 0L

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()
		val newestArgs = args.newestOrThrow().args

		// clear caches
		wwwDir.recreate()

		val upstreamJob = (inRefinements ?: inRefinement)?.resolveJob<Job>()
			?: directParentJob()
			?: throw IllegalStateException("no refinement input configured")

		// write the selected micrograph filter (from picking or preprocessing) for PYP
		val filterSource = upstreamJob.findMicrographFilterSource()
		if (filterSource != null) {
			newestArgs.filterTable?.let { name ->
				filterSource.writeFilter(name, dir, project.osUsername, PreprocessingFilterType.TABLE)
			}
			newestArgs.filterPrismpyp?.let { name ->
				filterSource.writeFilter(name, dir, project.osUsername, PreprocessingFilterType.PRISMPYP)
			}
		}

		// build the args for PYP
		val pypArgs = launchArgValues()
		pypArgs.dataMode = "spr"
		pypArgs.extractFmt = "frealign"

		Pyp.pyp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		// job was launched, move the args over
		args.clearRelionContinue({ it.values }) { pending, values -> pending.copy(values = values) }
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
		displayedParticleCount = null
		update()
	}

	override suspend fun afterWipeData() {
		RefinementJobs.eventListeners.sendCleared(idOrThrow)
	}

	fun classCountFromParams(): Int =
		try {
			pypParametersOrNewestArgs().relionClassifyClassCount()
		} catch (_: Throwable) {
			0
		}

	fun allClassNums(): List<Int> {
		summary?.classCount?.takeIf { it > 0 }?.let { return (1..it).toList() }
		val k = classCountFromParams()
		if (k > 0) {
			return (1..k).toList()
		}
		return TwoDClasses.getAll(idOrThrow).maxByOrNull { it.created }
			?.classes
			?.map { it.classNum }
			?: emptyList()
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
