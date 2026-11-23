package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.use
import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.deleteAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeStringAs
import edu.duke.bartesaghi.micromon.mongo.getListOfNullables
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.SingleParticleClassSelectionNodeConfig
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.projects.RepresentativeImage
import edu.duke.bartesaghi.micromon.projects.RepresentativeImageType
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.Class2dSplitIds
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.isSymbolicLink


class SingleParticleClassSelectionJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<SingleParticleClassSelectionArgs>()
	var inRefinements: CommonJobData.DataId? by InputProp(config.refinementsIn)
	var excludedClassNums: List<Int> = emptyList()
	var finishedExcludedClassNums: List<Int>? = null
	var excludedBySplit: Map<Int, List<Int>> = emptyMap()
	var finishedExcludedBySplit: Map<Int, List<Int>>? = null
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
			excludedBySplit = parseExcludedBySplit(doc.get("excludedBySplit"))
			finishedExcludedBySplit = doc.get("finishedExcludedBySplit")?.let { parseExcludedBySplit(it) }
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

		fun parseExcludedBySplit(raw: Any?): Map<Int, List<Int>> {
			val doc = raw as? Document ?: return emptyMap()
			return doc.mapNotNull { (key, value) ->
				val split = key.toIntOrNull() ?: return@mapNotNull null
				val nums = when (value) {
					is List<*> -> value.mapNotNull { (it as? Number)?.toInt() }
					else -> emptyList()
				}
				split to nums
			}.toMap()
		}

		fun excludedBySplitDoc(map: Map<Int, List<Int>>): Document =
			Document().also { doc ->
				map.forEach { (split, nums) ->
					doc[split.toString()] = nums
				}
			}
	}

	override fun createDoc(doc: Document) {
		super.createDoc(doc)
		doc["finishedArgs"] = args.finished?.toDoc()
		doc["nextArgs"] = args.next?.toDoc()
		doc["excludedClassNums"] = excludedClassNums
		doc["finishedExcludedClassNums"] = finishedExcludedClassNums
		doc["excludedBySplit"] = excludedBySplitDoc(excludedBySplit)
		doc["finishedExcludedBySplit"] = finishedExcludedBySplit?.let { excludedBySplitDoc(it) }
		doc["selectionSource"] = selectionSource
	}

	override fun updateDoc(updates: MutableList<Bson>) {
		super.updateDoc(updates)
		updates.add(Updates.set("finishedArgs", args.finished?.toDoc()))
		updates.add(Updates.set("nextArgs", args.next?.toDoc()))
		updates.add(Updates.set("excludedClassNums", excludedClassNums))
		updates.add(Updates.set("finishedExcludedClassNums", finishedExcludedClassNums))
		updates.add(Updates.set("excludedBySplit", excludedBySplitDoc(excludedBySplit)))
		updates.add(Updates.set("finishedExcludedBySplit", finishedExcludedBySplit?.let { excludedBySplitDoc(it) }))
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
			selectedParticleCount().takeIf { it > 0L } ?: spaDisplayedParticleCountForDisplay(),
			selectedClassNums(),
			excludedBySplit,
			splitIndexes()
		)

	private var upstreamClass2dMemo: SingleParticleClass2dRefinementJob? = null
	private var upstreamClass2dMemoSet: Boolean = false

	fun findUpstreamClass2dJob(): SingleParticleClass2dRefinementJob? {
		if (upstreamClass2dMemoSet) {
			return upstreamClass2dMemo
		}
		val found = findUpstreamClass2dJobUncached()
		upstreamClass2dMemo = found
		upstreamClass2dMemoSet = true
		return found
	}

	private fun findUpstreamClass2dJobUncached(): SingleParticleClass2dRefinementJob? {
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
		TwoDClasses.cachedFinal(upstream, splitIndex = null)?.let { return it }
		val raw = upstreamIterations(upstream)
			.filter { (it.splitIndex ?: Class2dSplitIds.parseSplitIndex(it.twoDClassesId)) == null }
			.let { TwoDClasses.finalByIteration(it) }
			?: return null
		return TwoDClasses.withMetadata(upstream, raw, forceParticleCounts = true)
	}

	private fun upstreamIterations(upstream: SingleParticleClass2dRefinementJob): List<TwoDClasses> =
		if (JobDataLoadContext.skipFilesystemCounts) {
			TwoDClasses.getAll(upstream.idOrThrow)
		} else {
			TwoDClasses.forJob(upstream)
		}

	fun allClassNums(): List<Int> {
		val fromParams = findUpstreamClass2dJob()?.allClassNums().orEmpty()
		if (fromParams.isNotEmpty()) {
			return fromParams
		}
		return latestUpstreamClasses()?.classes?.map { it.classNum } ?: emptyList()
	}

	fun splitIndexes(): List<Int> =
		findUpstreamClass2dJob()?.splitIndexes().orEmpty()

	fun excludedForSplit(splitIndex: Int): List<Int> =
		ClassSelectionSplits.excludedForSplit(excludedBySplit, excludedClassNums, splitIndex)

	fun setExcludedForSplit(splitIndex: Int, excluded: List<Int>) {
		val (next, flat) = ClassSelectionSplits.withSplit(excludedBySplit, excludedClassNums, splitIndex, excluded)
		excludedBySplit = next
		if (splitIndexes().size <= 1 || splitIndex <= 1 && next.keys.all { it <= 1 }) {
			excludedClassNums = flat
		}
	}

	fun selectedClassNums(): List<Int> {
		val classNums = allClassNums()
		val splits = splitIndexes()
		if (splits.size > 1) {
			return splits.flatMap { split ->
				val excluded = excludedForSplit(split).toSet()
				classNums.filter { it !in excluded }
			}
		}
		val excluded = excludedClassNums.toSet()
		return classNums.filter { it !in excluded }
	}

	fun selectedParticleCount(): Long {
		val fromClasses = countSelectedClassParticles()
		if (fromClasses > 0L) {
			if (fromClasses != displayedParticleCount) {
				rememberDisplayedParticleCount(fromClasses)
			}
			return fromClasses
		}
		return storedDisplayedParticleCount() ?: 0L
	}

	/** Particles in the classes the user kept, from upstream 2D class occupancies. */
	private fun countSelectedClassParticles(): Long {
		val splits = splitIndexes()
		if (splits.size > 1) {
			val bySplit = latestUpstreamClassesBySplit()
			if (bySplit.isEmpty()) {
				return 0L
			}
			return splits.sumOf { split ->
				selectedParticleCountFromClasses(
					bySplit[split]?.classes.orEmpty(),
					excludedForSplit(split).toSet()
				)
			}
		}
		val classes = latestUpstreamClasses()?.classes.orEmpty()
		if (classes.isEmpty() || classes.all { it.numParticles <= 0 }) {
			return 0L
		}
		return selectedParticleCountFromClasses(classes, excludedClassNums.toSet())
	}

	fun latestUpstreamClassesBySplit(): Map<Int, TwoDClasses> {
		val upstream = findUpstreamClass2dJob() ?: return emptyMap()
		val splits = splitIndexes()
		if (splits.isNotEmpty()) {
			val cached = splits.mapNotNull { split ->
				TwoDClasses.cachedFinal(upstream, split)?.let { split to it }
			}.toMap()
			if (cached.size == splits.size) {
				return cached
			}
		}
		return upstreamIterations(upstream)
			.groupBy { it.splitIndex ?: Class2dSplitIds.parseSplitIndex(it.twoDClassesId) }
			.mapNotNull { (split, items) ->
				val key = split ?: return@mapNotNull null
				val latest = TwoDClasses.finalByIteration(items) ?: return@mapNotNull null
				key to TwoDClasses.withMetadata(upstream, latest, forceParticleCounts = true)
			}
			.toMap()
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

	/** Writes selected-class files and returns the main `selected_classes.txt` body. */
	suspend fun writeSelectedClassesFile(): String {
		val project = projectOrThrow()
		val outDir = selectDir()
		outDir.createDirsIfNeededAs(project.osUsername)
		val classNums = allClassNums()
		val splits = splitIndexes()
		if (splits.size > 1) {
			for (split in splits) {
				val excluded = excludedForSplit(split).toSet()
				val included = if (classNums.isEmpty()) emptyList() else classNums.filter { it !in excluded }
				val file = outDir / "selected_classes_split$split.txt"
				file.writeStringAs(project.osUsername, included.joinToString("\n"))
			}
		}
		val included = if (classNums.isEmpty()) {
			emptyList()
		} else {
			classNums.filter { it !in excludedClassNums }
		}
		val text = included.joinToString("\n")
		val file = outDir / "selected_classes.txt"
		file.writeStringAs(project.osUsername, text)
		return text
	}

	/**
	 * Filament selection leaves every class in run_data.star and points
	 * particles.star at that file. Replace the symlink once, streaming the
	 * rows, so a later page load does not read the star into memory.
	 * Manual selection does not do this: the run filters Class2D itself.
	 */
	suspend fun ensureSelectedParticlesStar() {
		writeSelectedParticlesStar(selectedClassNums().toSet())
	}

	private suspend fun writeSelectedParticlesStar(included: Set<Int>) {
		if (included.isEmpty()) {
			return
		}
		val source = Class2dStarParser.filamentRunData(selectDir()) ?: return
		val project = projectOrThrow()
		val dest = selectDir() / "particles.star"
		if (dest.isSymbolicLink()) {
			dest.deleteAs(project.osUsername)
		}
		val username = project.osUsername
		var kept = 0
		if (username != null) {
			Backend.instance.userProcessors.get(username).writeFile(dest).use { writer ->
				val buf = StringBuilder()
				kept = Class2dStarParser.filterParticlesByClass(source, included) { line ->
					buf.append(line)
					if (buf.length >= 32 * 1024) {
						writer.write(buf.toString())
						buf.setLength(0)
					}
				}
				if (buf.isNotEmpty()) {
					writer.write(buf.toString())
				}
			}
		} else {
			dest.toFile().bufferedWriter().use { writer ->
				kept = Class2dStarParser.filterParticlesByClass(source, included) { line ->
					writer.write(line)
				}
			}
		}
		if (kept <= 0 && dest.exists()) {
			dest.deleteAs(username)
		}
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
			excludedBySplit = emptyMap()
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
		val selected = summary?.selectedClassNums ?: return null
		if (selected.isEmpty()) {
			return null
		}
		val classNums = allClassNums().ifEmpty { selected }
		return classNums.filter { it !in selected.toSet() }
	}

	fun lastRunExcludedBySplit(): Map<Int, List<Int>>? {
		finishedExcludedBySplit?.let { return it }
		val bySplit = summary?.selectedBySplit ?: return null
		if (bySplit.size <= 1) {
			return null
		}
		val classNums = allClassNums()
		return bySplit.mapValues { (_, included) ->
			val nums = classNums.ifEmpty { included }
			nums.filter { it !in included.toSet() }
		}
	}

	fun syncStaleFromSelection(markStaleIfUnknown: Boolean = true) {
		val splits = splitIndexes()
		if (splits.size > 1) {
			val lastRun = lastRunExcludedBySplit()
			if (lastRun == null) {
				if (markStaleIfUnknown) {
					markOutputStale()
				} else if (hasFinishedOutput()) {
					stale = false
				}
				return
			}
			stale = splits.any { split ->
				excludedForSplit(split).toSet() != (lastRun[split] ?: emptyList()).toSet()
			}
			return
		}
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

	fun applyAutomaticSelectionFromSummary() {
		applyAutomaticSelectionFromOutput()
	}

	private fun applyAutomaticSelectionFromOutput(force: Boolean = false) {
		val autoSource = autoModeSource()
		val selected = summary?.selectedClassNums.orEmpty()
		val scores = summary?.classScores.orEmpty()
		val bySplit = summary?.selectedBySplit
		if (selected.isEmpty() && scores.isEmpty() && bySplit.isNullOrEmpty()) {
			if (force) {
				excludedClassNums = emptyList()
				selectionSource = autoSource ?: ClassSelectionSource.DEFAULT
				update()
			}
			return
		}
		val classNums = allClassNums().ifEmpty { selected }
		if (!bySplit.isNullOrEmpty()) {
			excludedBySplit = bySplit.mapValues { (_, included) ->
				val nums = classNums.ifEmpty { included }
				nums.filter { it !in included.toSet() }
			}
		}
		excludedClassNums = if (selected.isNotEmpty()) {
			classNums.filter { it !in selected.toSet() }
		} else {
			emptyList()
		}
		selectionSource = autoSource ?: when {
			scores.isNotEmpty() -> ClassSelectionSource.RANKER
			else -> ClassSelectionSource.METADATA
		}
		update()
	}

	fun applyScores(classes: List<TwoDClassData>): List<TwoDClassData> {
		val scores = summary?.classScores.orEmpty()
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
		ensureSelectedParticlesStar()
		finishedExcludedClassNums = excludedClassNums
		finishedExcludedBySplit = excludedBySplit.takeIf { it.isNotEmpty() }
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
		excludedBySplit = emptyMap()
		finishedExcludedBySplit = null
		selectionSource = ClassSelectionSource.DEFAULT
		stale = true
		displayedParticleCount = null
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
