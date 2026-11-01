package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeStringAs
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.mongo.getListOfNullables
import edu.duke.bartesaghi.micromon.nodes.TomographySvaClassifyNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.div


class TomographySvaClassifyJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<TomographySvaArgs>()
	var movieRefinement: CommonJobData.DataId? by InputProp(config.movieRefinement)
	var excludedClassNums: List<Int> = emptyList()
	var referenceClassNum: Int? = null
	var finishedExcludedClassNums: List<Int>? = null
	var finishedReferenceClassNum: Int? = null

	companion object : JobInfo {

		override val config = TomographySvaClassifyNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = TomographySvaClassifyData::class

		override fun newArgValues(inData: CommonJobData.DataId): ArgValues {
			val values = super.newArgValues(inData)
			values.svaMode = "1"
			return values
		}

		override fun fromDoc(doc: Document) = TomographySvaClassifyJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { TomographySvaArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { TomographySvaArgs.fromDoc(it) }
			excludedClassNums = doc.getListOfNullables<Number>("excludedClassNums")
				?.mapNotNull { it?.toInt() }
				?: emptyList()
			referenceClassNum = (doc.get("referenceClassNum") as? Number)?.toInt()
			finishedExcludedClassNums = doc.getListOfNullables<Number>("finishedExcludedClassNums")
				?.mapNotNull { it?.toInt() }
			finishedReferenceClassNum = (doc.get("finishedReferenceClassNum") as? Number)?.toInt()
			fromDoc(doc)
		}

		private val occupancyCache = ConcurrentHashMap<String, Map<Int, Int>>()
		private val threefoldCache = ConcurrentHashMap<String, SvaThreefoldedness.Scores>()

		fun clearResultCaches(jobId: String) {
			occupancyCache.keys.removeIf { it.startsWith("$jobId:") }
			threefoldCache.keys.removeIf { it.startsWith("$jobId:") }
		}
	}

	override fun createDoc(doc: Document) {
		super.createDoc(doc)
		doc["finishedArgs"] = args.finished?.toDoc()
		doc["nextArgs"] = args.next?.toDoc()
		doc["excludedClassNums"] = excludedClassNums
		doc["referenceClassNum"] = referenceClassNum
		doc["finishedExcludedClassNums"] = finishedExcludedClassNums
		doc["finishedReferenceClassNum"] = finishedReferenceClassNum
	}

	override fun updateDoc(updates: MutableList<Bson>) {
		super.updateDoc(updates)
		updates.add(Updates.set("finishedArgs", args.finished?.toDoc()))
		updates.add(Updates.set("nextArgs", args.next?.toDoc()))
		updates.add(Updates.set("excludedClassNums", excludedClassNums))
		updates.add(Updates.set("referenceClassNum", referenceClassNum))
		updates.add(Updates.set("finishedExcludedClassNums", finishedExcludedClassNums))
		updates.add(Updates.set("finishedReferenceClassNum", finishedReferenceClassNum))
	}

	override fun isChanged() = args.hasNext()

	fun allClassNums(): List<Int> {
		if (!svaHasFinishedRun()) {
			return emptyList()
		}
		val n = params()?.numClasses ?: 0
		return if (n > 0) (1..n).toList() else emptyList()
	}

	fun selectedClassNums(): List<Int> {
		val excluded = excludedClassNums.toSet()
		return allClassNums().filter { it !in excluded }
	}

	fun resolvedReferenceClassNum(): Int? {
		val included = selectedClassNums()
		if (included.isEmpty()) {
			return null
		}
		return referenceClassNum?.takeIf { it in included } ?: included.minOrNull()
	}

	suspend fun writeSelectedClassesFile() {
		val project = projectOrThrow()
		dir.createDirsIfNeededAs(project.osUsername)
		val included = selectedClassNums()
		val text = included.joinToString("\n").let { if (it.isEmpty()) it else "$it\n" }
		(dir / "selected_classes.txt").writeStringAs(project.osUsername, text)
	}

	fun selectionState(): SvaClassSelectionState {
		val included = selectedClassNums()
		return SvaClassSelectionState(
			excludedClassNums = excludedClassNums,
			referenceClassNum = resolvedReferenceClassNum(),
			includedCount = included.size,
			totalCount = allClassNums().size,
			stale = finishedExcludedClassNums != null && (
				excludedClassNums.toSet() != finishedExcludedClassNums!!.toSet()
					|| referenceClassNum != finishedReferenceClassNum
				),
			hasFinishedOutput = args.finished != null
		)
	}

	override suspend fun data() =
		TomographySvaClassifyData(
			commonData(),
			args,
			ITomography3DAVGService.classImagePath(idOrThrow, 1, 1, ImageSize.Small),
			if (svaHasFinishedRun()) pypParametersOrNewestArgs().svaJobInfoString(
				classCount = (params()?.numClasses ?: 0).takeIf { it > 0 }
			) else "",
			excludedClassNums,
			resolvedReferenceClassNum(),
			selectedClassNums(),
			selectedParticleCount()
		)

	override suspend fun launch(runId: Int) {
		val project = projectOrThrow()
		wwwDir.recreate()
		writeSelectedTiltSeriesFilter(args.newestOrThrow().args.filter, args.newestOrThrow().args.filterCombo)
		val pypArgs = launchArgValues()
		pypArgs.dataMode = "tomo"
		applySvaModeAndIteration(pypArgs, "1")
		Pyp.svc.launch(project, runId, pypArgs, "Launch", "pyp_launch")
		args.run()
		update()
	}

	override suspend fun finished() {
		writeSelectedClassesFile()
		finishedExcludedClassNums = excludedClassNums
		finishedReferenceClassNum = resolvedReferenceClassNum()
		stale = false
		update()
	}

	override fun wipeData() {
		args.forceUnrun()
		excludedClassNums = emptyList()
		referenceClassNum = null
		finishedExcludedClassNums = null
		finishedReferenceClassNum = null
		clearResultCaches(idOrThrow)
		clearSvaRunMetadata()
		update()
	}

	override fun newestArgValues(): ArgValuesToml? = args.newest()?.args?.values
	override fun finishedArgValues(): ArgValuesToml? = args.finished?.values

	fun params() = svaParams()
	fun avgDir() = svaAvgDir()

	suspend fun classList(): TomographyClassSelectionClasses {
		val params = params()
		val n = params?.numClasses ?: 0
		val occupancies = classOccupancies()
		if (!svaHasFinishedRun() && occupancies.isEmpty()) {
			return TomographyClassSelectionClasses(
				upstreamJobId = idOrThrow,
				numClasses = 0,
				numIterations = 0,
				metadataLabels = listOf(SvaThreefoldedness.METADATA_LABEL)
			)
		}
		val blockIter = svaBlockIteration()
		val scores = classThreefoldedness()
		val label = SvaThreefoldedness.labelFor(scores, blockIter)
		val classes = (1..n).map { classNum ->
			TwoDClassData(
				classNum = classNum,
				numParticles = occupancies[classNum] ?: 0,
				metadata = scores.values[classNum]?.let { mapOf(label to it) }
					?: emptyMap()
			)
		}
		return TomographyClassSelectionClasses(
			upstreamJobId = idOrThrow,
			numClasses = n,
			numIterations = blockIter,
			classes = classes,
			metadataLabels = listOf(label),
			displayIteration = blockIter
		)
	}

	suspend fun classMetadata(): TomographyClassSelectionClasses {
		val base = classList()
		val scores = classThreefoldedness()
		val label = SvaThreefoldedness.labelFor(scores, base.displayIteration)
		return base.copy(
			classes = base.classes.map { cls ->
				val value = scores.values[cls.classNum]
				if (value != null) {
					cls.copy(metadata = mapOf(label to value))
				} else {
					cls
				}
			},
			metadataLabels = listOf(label)
		)
	}

	private suspend fun selectedParticleCount(): Long {
		val selected = selectedClassNums().toSet()
		if (selected.isEmpty()) {
			return 0L
		}
		return classOccupancies()
			.filterKeys { it in selected }
			.values
			.sum()
			.toLong()
	}

	private suspend fun classOccupancies(): Map<Int, Int> {
		// Do not cache. A classes.txt read before the membership log is
		// available would otherwise stick for the rest of the process, and
		// cutOffset 0 includes particles that were never assigned.
		val fromLogs = svaClassOccupanciesFromLogs()
		if (fromLogs.isNotEmpty()) {
			return fromLogs
		}
		val dataset = dir.fileName.toString()
		val avg = avgDir()
		val candidates = listOf(
			avg / "${dataset}_iteration_${(params()?.numIterations ?: 1).toString().padStart(3, '0')}_classes.txt",
			avg / "${dataset}_iteration_${(params()?.numIterations ?: 1).toString().padStart(3, '0')}_refined_classes.txt"
		)
		for (path in candidates) {
			if (!path.toFile().isFile) continue
			val parsed = try {
				SvaParticleClassFilter.parse(path.toFile().readText())
			} catch (_: Exception) {
				continue
			}
			val counts = parsed.countsByClass()
			if (counts.isNotEmpty()) {
				return counts
			}
		}
		return emptyMap()
	}

	private suspend fun classThreefoldedness(): SvaThreefoldedness.Scores {
		val key = "${idOrThrow}:${params()?.numClasses ?: 0}:${params()?.numIterations ?: 0}"
		threefoldCache[key]?.let { return it }
		val scores = svaClassScoresFromLogs()
		if (scores.isNotEmpty()) {
			threefoldCache[key] = scores
		}
		return scores
	}
}
