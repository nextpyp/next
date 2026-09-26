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
import kotlin.io.path.div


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
		val fromManifest = TwoDClasses.splitsManifest(this)
		if (fromManifest.isNotEmpty()) {
			return fromManifest
		}
		return TwoDClasses.getAll(idOrThrow)
			.mapNotNull { it.splitIndex ?: Class2dSplitIds.parseSplitIndex(it.twoDClassesId) }
			.distinct()
			.sorted()
	}

	fun extractedParticleCount(): Long {
		storedDisplayedParticleCount()?.let { return it }
		val counted = countExtractedParticlesFromFiles()
		rememberDisplayedParticleCount(counted)
		return counted
	}

	private fun countExtractedParticlesFromFiles(): Long {
		val fromExtract = Class2dStarParser.countParticleRows(dir / "relion" / "Extract" / "particles.star")
		if (fromExtract > 0) {
			return fromExtract.toLong()
		}
		val extractParent = directParentJob() as? SingleParticleRelionExtractJob
		if (extractParent != null) {
			val fromParent = extractParent.extractedParticleCount()
			if (fromParent > 0L) {
				return fromParent
			}
		}

		val splitSums = splitIndexes().sumOf { split ->
			val splitDir = TwoDClasses.class2dDir(this, "split${split}_")
			val latest = splitDir.toFile().listFiles()
				?.filter { it.name.endsWith("_data.star") }
				?.maxByOrNull { it.name }
			latest?.let { Class2dStarParser.countParticleRows(it.toPath()) }?.toLong() ?: 0L
		}
		if (splitSums > 0L) {
			return splitSums
		}

		val stem = latestTwoDClassesId
		if (stem != null) {
			val dataStar = Class2dStarParser.locateStar(
				TwoDClasses.class2dDir(this, stem),
				Class2dSplitIds.fileStem(stem),
				listOf("_data.star")
			)
			val fromClass2d = dataStar?.let { Class2dStarParser.countParticleRows(it) } ?: 0
			if (fromClass2d > 0) {
				return fromClass2d.toLong()
			}
		}

		val fromSelect = Class2dStarParser.countParticleRows(dir / "relion" / "Select" / "particles.star")
		if (fromSelect > 0) {
			return fromSelect.toLong()
		}

		val parent = directParentJob()
		if (parent is SingleParticleClassSelectionJob) {
			val selected = parent.selectedParticleCount()
			if (selected > 0L) {
				return selected
			}
			val parentSelect = Class2dStarParser.countParticleRows(parent.selectDir() / "particles.star")
			if (parentSelect > 0) {
				return parentSelect.toLong()
			}
		}

		return 0L
	}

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
		val k = classCountFromParams()
		if (k > 0) {
			return (1..k).toList()
		}
		return TwoDClasses.getAll(idOrThrow).maxByOrNull { it.created }
			?.let { TwoDClasses.withMetadata(this, it) }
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
