package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeStringAs
import edu.duke.bartesaghi.micromon.mongo.getListOfNullables
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.SingleParticleClassSelectionNodeConfig
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.projects.RepresentativeImage
import edu.duke.bartesaghi.micromon.projects.RepresentativeImageType
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson
import kotlin.io.path.div


class SingleParticleClassSelectionJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<SingleParticleClassSelectionArgs>()
	var inRefinements: CommonJobData.DataId? by InputProp(config.refinementsIn)
	var excludedClassNums: List<Int> = emptyList()
	var finishedExcludedClassNums: List<Int>? = null
	var selectionSource: String = ClassSelectionSource.DEFAULT

	companion object : JobInfo {

		override val config = SingleParticleClassSelectionNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = SingleParticleClassSelectionData::class

		override fun fromDoc(doc: Document) = SingleParticleClassSelectionJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { SingleParticleClassSelectionArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { SingleParticleClassSelectionArgs.fromDoc(it) }
			excludedClassNums = doc.getListOfNullables<Number>("excludedClassNums")
				?.mapNotNull { it?.toInt() }
				?: emptyList()
			finishedExcludedClassNums = doc.getListOfNullables<Number>("finishedExcludedClassNums")
				?.mapNotNull { it?.toInt() }
			selectionSource = doc.getString("selectionSource") ?: ClassSelectionSource.DEFAULT
			fromDoc(doc)
		}

		private fun SingleParticleClassSelectionArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
		}

		private fun SingleParticleClassSelectionArgs.Companion.fromDoc(doc: Document) =
			SingleParticleClassSelectionArgs(
				doc.getString("values")
			)
	}

	override fun createDoc(doc: Document) {
		super.createDoc(doc)
		doc["finishedArgs"] = args.finished?.toDoc()
		doc["nextArgs"] = args.next?.toDoc()
		doc["excludedClassNums"] = excludedClassNums
		doc["finishedExcludedClassNums"] = finishedExcludedClassNums
		doc["selectionSource"] = selectionSource
	}

	override fun updateDoc(updates: MutableList<Bson>) {
		super.updateDoc(updates)
		updates.add(Updates.set("finishedArgs", args.finished?.toDoc()))
		updates.add(Updates.set("nextArgs", args.next?.toDoc()))
		updates.add(Updates.set("excludedClassNums", excludedClassNums))
		updates.add(Updates.set("finishedExcludedClassNums", finishedExcludedClassNums))
		updates.add(Updates.set("selectionSource", selectionSource))
	}

	override fun isChanged() = args.hasNext()

	override suspend fun data() =
		SingleParticleClassSelectionData(
			commonData(),
			args,
			diagramImageURL(),
			excludedClassNums,
			selectionSource,
			selectedParticleCount(),
			selectedClassNums()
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

	fun latestUpstreamClasses(): TwoDClasses? {
		val upstream = findUpstreamClass2dJob() ?: return null
		val raw = TwoDClasses.getAll(upstream.idOrThrow).maxByOrNull { it.created } ?: return null
		return TwoDClasses.withMetadata(upstream, raw)
	}

	fun allClassNums(): List<Int> {
		val fromParams = findUpstreamClass2dJob()?.allClassNums().orEmpty()
		if (fromParams.isNotEmpty()) {
			return fromParams
		}
		return latestUpstreamClasses()?.classes?.map { it.classNum } ?: emptyList()
	}

	fun selectedClassNums(): List<Int> {
		val excluded = excludedClassNums.toSet()
		return allClassNums().filter { it !in excluded }
	}

	fun selectedParticleCount(): Long {
		val excluded = excludedClassNums.toSet()
		if (!stale) {
			val fromSelect = Class2dStarParser.countParticleRows(selectDir() / "particles.star")
			if (fromSelect > 0) {
				return fromSelect.toLong()
			}
		}
		val fromClasses = selectedParticleCountFromClasses(
			latestUpstreamClasses()?.classes.orEmpty(),
			excluded
		)
		if (fromClasses > 0L) {
			return fromClasses
		}
		return Class2dStarParser.countParticleRows(selectDir() / "particles.star").toLong()
	}

	fun selectDir() =
		dir / "relion" / "Select"

	fun newestSelectArgs(): ArgValues? {
		val toml = args.newest()?.args?.values ?: return null
		return try {
			toml.toArgValues(baseConfig.jobInfo.args())
		} catch (_: Exception) {
			null
		}
	}

	fun autoModeSource(): String? {
		val values = newestSelectArgs() ?: return null
		fun enabled(groupId: String, argId: String): Boolean {
			val arg = values.args.arg(groupId, argId) ?: return false
			return (values[arg] as? Boolean) ?: (arg.default?.value as? Boolean) ?: false
		}
		return when {
			enabled("select_ranker", "class_ranker") -> ClassSelectionSource.RANKER
			enabled("select_metadata", "enable") -> ClassSelectionSource.METADATA
			enabled("select_filaments", "enable") -> ClassSelectionSource.FILAMENTS
			else -> null
		}
	}

	fun rankerThreshold(): Double {
		val values = newestSelectArgs() ?: return 0.15
		val arg = values.args.arg("select_ranker", "min_score") ?: return 0.15
		return (values[arg] as? Double)
			?: (arg.default?.value as? Double)
			?: 0.15
	}

	suspend fun writeSelectedClassesFile() {
		val project = projectOrThrow()
		val outDir = selectDir()
		outDir.createDirsIfNeededAs(project.osUsername)
		val classNums = allClassNums()
		val included = if (classNums.isEmpty()) {
			emptyList()
		} else {
			classNums.filter { it !in excludedClassNums }
		}
		val file = outDir / "selected_classes.txt"
		file.writeStringAs(project.osUsername, included.joinToString("\n"))
	}

	fun hasFinishedOutput(): Boolean =
		args.finished != null

	fun loadAutomaticSelectionIfNeeded() {
		if (!hasFinishedOutput()) {
			return
		}
		if (selectionSource == ClassSelectionSource.MANUAL) {
			return
		}
		applyAutomaticSelectionFromOutput()
	}

	fun restoreAutomaticSelection() {
		if (!hasFinishedOutput()) {
			excludedClassNums = emptyList()
			selectionSource = autoModeSource() ?: ClassSelectionSource.DEFAULT
			update()
			return
		}
		applyAutomaticSelectionFromOutput(force = true)
		syncStaleFromSelection(markStaleIfUnknown = false)
		update()
	}

	fun lastRunExcludedClassNums(): List<Int>? {
		finishedExcludedClassNums?.let { return it }
		if (!hasFinishedOutput()) {
			return null
		}
		val parsed = Class2dStarParser.parseSelection(selectDir())
		if (parsed.selectedClassNums.isEmpty()) {
			return null
		}
		val classNums = allClassNums().ifEmpty { parsed.selectedClassNums.toList() }
		return classNums.filter { it !in parsed.selectedClassNums }
	}

	fun syncStaleFromSelection(markStaleIfUnknown: Boolean = true) {
		val lastRun = lastRunExcludedClassNums()
		if (lastRun == null) {
			if (markStaleIfUnknown) {
				markOutputStale()
			} else if (hasFinishedOutput()) {
				stale = false
			}
			return
		}
		stale = excludedClassNums.toSet() != lastRun.toSet()
	}

	fun markOutputStale() {
		if (hasFinishedOutput() && !stale) {
			stale = true
		}
	}

	private fun applyAutomaticSelectionFromOutput(force: Boolean = false) {
		val autoSource = autoModeSource()
		val parsed = Class2dStarParser.parseSelection(selectDir())
		if (parsed.selectedClassNums.isEmpty() && parsed.scores.isEmpty()) {
			if (force) {
				excludedClassNums = emptyList()
				selectionSource = autoSource ?: ClassSelectionSource.DEFAULT
				update()
			}
			return
		}
		val classNums = allClassNums().ifEmpty { parsed.selectedClassNums.toList() }
		excludedClassNums = if (parsed.selectedClassNums.isNotEmpty()) {
			classNums.filter { it !in parsed.selectedClassNums }
		} else {
			emptyList()
		}
		selectionSource = autoSource ?: when {
			parsed.scores.isNotEmpty() -> ClassSelectionSource.RANKER
			else -> ClassSelectionSource.METADATA
		}
		update()
	}

	fun applyScores(classes: List<TwoDClassData>): List<TwoDClassData> {
		val scores = Class2dStarParser.parseSelection(selectDir()).scores
		if (scores.isEmpty()) {
			return classes
		}
		return classes.map { cls ->
			cls.copy(classScore = scores[cls.classNum] ?: cls.classScore)
		}
	}

	override suspend fun launch(runId: Int) {

		wwwDir.recreate()
		writeSelectedClassesFile()

		val pypArgs = launchArgValues()
		pypArgs.dataMode = "spr"
		Pyp.pyp.launch(projectOrThrow(), runId, pypArgs, "Launch", "pyp_launch")

		args.run()
		update()
	}

	override fun representativeImage(): RepresentativeImage? =
		findUpstreamClass2dJob()?.representativeImage()

	override fun representativeImageUrl(repImage: RepresentativeImage): String? =
		findUpstreamClass2dJob()?.representativeImageUrl(repImage)

	override suspend fun finished() {
		if (autoModeSource() != null || selectionSource != ClassSelectionSource.MANUAL) {
			loadAutomaticSelectionIfNeeded()
		}
		writeSelectedClassesFile()
		finishedExcludedClassNums = excludedClassNums
		stale = false
		update()
		Project.representativeImages[userId, projectId, RepresentativeImageType.Map, idOrThrow] = representativeImage()
	}

	override fun wipeData() {
		// JobArgs.unrun() is a no-op when next args already exist. Always drop
		// finished args so a wipe cannot keep looking like a completed run.
		if (args.finished != null) {
			if (args.next == null) {
				args.next = args.finished
			}
			args.finished = null
		}
		excludedClassNums = emptyList()
		finishedExcludedClassNums = null
		selectionSource = ClassSelectionSource.DEFAULT
		stale = true
		update()
	}

	fun diagramImageURL(): String =
		findUpstreamClass2dJob()?.diagramImageURL()
			?: "img/placeholder/${ImageSize.Small.id}"

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}
