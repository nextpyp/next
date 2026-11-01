package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeStringAs
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.mongo.getListOfNullables
import edu.duke.bartesaghi.micromon.nodes.SvaFamily
import edu.duke.bartesaghi.micromon.nodes.TomographySvaRefineNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson
import kotlin.io.path.div


class TomographySvaRefineJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<TomographySvaArgs>()
	var movieRefinement: CommonJobData.DataId? by InputProp(config.movieRefinement)
	var excludedClassNums: List<Int> = emptyList()

	companion object : JobInfo {

		override val config = TomographySvaRefineNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = TomographySvaRefineData::class

		override fun newArgValues(inData: CommonJobData.DataId): ArgValues {
			val values = super.newArgValues(inData)
			values.svaMode = "2"
			return values
		}

		override fun fromDoc(doc: Document) = TomographySvaRefineJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { TomographySvaArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { TomographySvaArgs.fromDoc(it) }
			excludedClassNums = doc.getListOfNullables<Number>("excludedClassNums")
				?.mapNotNull { it?.toInt() }
				?: emptyList()
			fromDoc(doc)
		}

	}

	override fun createDoc(doc: Document) {
		super.createDoc(doc)
		doc["finishedArgs"] = args.finished?.toDoc()
		doc["nextArgs"] = args.next?.toDoc()
		doc["excludedClassNums"] = excludedClassNums
	}

	override fun updateDoc(updates: MutableList<Bson>) {
		super.updateDoc(updates)
		updates.add(Updates.set("finishedArgs", args.finished?.toDoc()))
		updates.add(Updates.set("nextArgs", args.next?.toDoc()))
		updates.add(Updates.set("excludedClassNums", excludedClassNums))
	}

	override fun isChanged() = args.hasNext()

	fun displayedClassNums(): List<Int> {
		if (!svaHasFinishedRun()) {
			return emptyList()
		}
		val fromParent = resolvedClassSelection().first
		if (fromParent.isNotEmpty()) {
			return fromParent
		}
		val n = params()?.numClasses ?: 0
		return if (n > 0) (1..n).toList() else emptyList()
	}

	fun selectedClassNums(): List<Int> {
		val excluded = excludedClassNums.toSet()
		return displayedClassNums().filter { it !in excluded }
	}

	fun compactedSelectedClassNums(): List<Int> =
		SvaFamily.compactedClassNums(selectedClassNums(), svaClassSelectionOrder())

	fun selectionState(): SvaClassSelectionState {
		val available = displayedClassNums()
		val included = selectedClassNums()
		return SvaClassSelectionState(
			excludedClassNums = excludedClassNums,
			referenceClassNum = null,
			includedCount = included.size,
			totalCount = available.size,
			hasFinishedOutput = args.finished != null
		)
	}

	suspend fun writeSelectedClassesFile() {
		val project = projectOrThrow()
		dir.createDirsIfNeededAs(project.osUsername)
		val included = compactedSelectedClassNums()
		val text = included.joinToString("\n").let { if (it.isEmpty()) it else "$it\n" }
		(dir / "selected_classes.txt").writeStringAs(project.osUsername, text)
	}

	override suspend fun data(): TomographySvaRefineData {
		val available = displayedClassNums()
		val included = selectedClassNums()
		val latestIteration = discoverSvaClassOutputs(refined = true)?.second?.takeIf { it > 0 }
			?: (params()?.numIterations ?: 1).coerceAtLeast(1)
		return TomographySvaRefineData(
			commonData(),
			args,
			ITomography3DAVGService.refinedClassImagePath(idOrThrow, latestIteration, included.firstOrNull() ?: available.firstOrNull() ?: 1, ImageSize.Small),
			if (svaHasFinishedRun()) pypParametersOrNewestArgs().svaJobInfoString(
				classCount = displayedClassNums().size.takeIf { it > 0 }
					?: (params()?.numClasses ?: 0).takeIf { it > 0 }
			) else "",
			available,
			null,
			excludedClassNums
		)
	}

	override suspend fun launch(runId: Int) {
		val project = projectOrThrow()
		wwwDir.recreate()
		writeSelectedTiltSeriesFilter(args.newestOrThrow().args.filter, args.newestOrThrow().args.filterCombo)
		val pypArgs = launchArgValues()
		pypArgs.dataMode = "tomo"
		applySvaModeAndIteration(pypArgs, "2")
		upstreamClassify()?.let { classify ->
			val included = classify.selectedClassNums()
			val reference = classify.resolvedReferenceClassNum()
			if (included.isNotEmpty() && reference != null) {
				pypArgs.svaClassSelection = SvaFamily.formatClassSelection(included, reference)
			}
		}
		Pyp.svr.launch(project, runId, pypArgs, "Launch", "pyp_launch")
		args.run()
		update()
	}

	private fun resolvedClassSelection(): Pair<List<Int>, Int?> {
		val fromLaunch = try {
			SvaFamily.parseClassSelection(pypParametersOrNewestArgs().svaClassSelection)
		} catch (_: Exception) {
			emptyList<Int>() to null
		}
		if (fromLaunch.first.isNotEmpty()) {
			return fromLaunch
		}
		val classify = upstreamClassify() ?: return emptyList<Int>() to null
		return classify.selectedClassNums() to classify.resolvedReferenceClassNum()
	}

	private fun upstreamClassify(): TomographySvaClassifyJob? {
		var current: Job? = movieRefinement?.let { try { it.resolveJob<Job>() } catch (_: Exception) { null } }
		while (current != null) {
			if (current is TomographySvaClassifyJob) {
				return current
			}
			val parents = current.inputs.toList()
			current = if (parents.size == 1) {
				try { parents[0].resolveJob<Job>() } catch (_: Exception) { null }
			} else null
		}
		return null
	}

	override fun wipeData() {
		args.forceUnrun()
		excludedClassNums = emptyList()
		clearSvaRunMetadata()
		update()
	}

	override fun newestArgValues(): ArgValuesToml? = args.newest()?.args?.values
	override fun finishedArgValues(): ArgValuesToml? = args.finished?.values

	fun params() = svaParams()
	fun avgDir() = svaAvgDir()

	suspend fun classList(): TomographyClassSelectionClasses {
		if (!svaHasFinishedRun()) {
			return TomographyClassSelectionClasses(
				upstreamJobId = idOrThrow,
				numClasses = 0,
				numIterations = 0,
				metadataLabels = listOf(SvaThreefoldedness.METADATA_LABEL)
			)
		}
		val displayed = displayedClassNums()
		val fromClassify = upstreamClassify()?.classList()
		val byNum = fromClassify?.classes?.associateBy { it.classNum }.orEmpty()
		val classes = displayed.map { classNum ->
			byNum[classNum] ?: TwoDClassData(classNum = classNum, numParticles = 0)
		}
		return TomographyClassSelectionClasses(
			upstreamJobId = idOrThrow,
			numClasses = displayed.size,
			numIterations = params()?.numIterations ?: fromClassify?.numIterations ?: 0,
			classes = classes,
			metadataLabels = fromClassify?.metadataLabels?.ifEmpty { null }
				?: listOf(SvaThreefoldedness.METADATA_LABEL),
			displayIteration = fromClassify?.displayIteration ?: 0
		)
	}
}
