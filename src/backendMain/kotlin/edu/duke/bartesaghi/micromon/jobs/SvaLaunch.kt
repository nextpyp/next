package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeStringAs
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.nodes.SvaFamily
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.readString
import edu.duke.bartesaghi.micromon.services.JobArgs
import edu.duke.bartesaghi.micromon.services.ProjectPermission
import edu.duke.bartesaghi.micromon.services.Tomography3DAVGParams
import edu.duke.bartesaghi.micromon.services.TomographySvaArgs
import io.ktor.application.ApplicationCall
import io.kvision.remote.ServiceException
import org.bson.Document
import java.nio.file.Path
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries

fun TomographySvaArgs.toDoc() = Document().also {
	it["values"] = values
	it["filter"] = filter
	it["filterCombo"] = filterCombo
}

fun TomographySvaArgs.Companion.fromDoc(doc: Document) =
	TomographySvaArgs(
		values = doc.getString("values"),
		filter = doc.getString("filter"),
		filterCombo = doc.getString("filterCombo")
	)

/**
 * [JobArgs.unrun] is a no-op when next args already exist, which leaves
 * `finished` set so the block still looks like a completed run.
 */
fun <T> JobArgs<T>.forceUnrun() {
	if (finished != null) {
		if (next == null) {
			next = finished
		}
		finished = null
	}
}

fun Job.clearSvaRunMetadata() {
	Database.instance.parameters.delete(idOrThrow)
}

fun Job.svaHasFinishedRun(): Boolean =
	finishedArgValues() != null


fun Job.applySvaModeAndIteration(pypArgs: ArgValues, mode: String) {
	pypArgs.svaMode = mode
	pypArgs.svaRefineIter = resolveSvaIteration(mode)
}

fun Job.resolveSvaIteration(mode: String): Int {
	if (mode == "0") {
		return 1
	}
	val parent = inputs.firstOrNull()?.let { try { it.resolveJob<Job>() } catch (_: Exception) { null } }
		?: return 1
	val parentMode = parentSvaMode(parent)
	val parentIter = parentSvaIteration(parent)
	return when (mode) {
		"1" -> if (parentMode == "3") (parentIter ?: 1) + 1 else 1
		else -> parentIter ?: 1
	}
}

private fun parentSvaMode(parent: Job): String? {
	SvaFamily.modeFor(parent.baseConfig.id)?.let { return it }
	val toml = parent.finishedArgValues() ?: parent.newestArgValues() ?: return null
	return Regex("""sva_mode\s*=\s*"?(\d)"?""").find(toml)?.groupValues?.get(1)
}

private fun parentSvaIteration(parent: Job): Int? {
	val toml = parent.finishedArgValues() ?: parent.newestArgValues() ?: return null
	return Regex("""sva_refine_iter\s*=\s*(\d+)""").find(toml)?.groupValues?.get(1)?.toIntOrNull()
}

fun Job.svaAvgDir() =
	dir / "3DAVG"

private val SVA_CLASS_FILE = Regex(
	"""^.+_iteration_(\d{3})_(?:refined_)?level_(\d+)_average_(\d+)\.(?:webp|mrc)$"""
)

fun Job.svaBlockIteration(): Int {
	val raw = try {
		pypParametersOrNewestArgs().svaRefineIter
	} catch (_: Exception) {
		null
	}
	return raw?.takeIf { it > 0 } ?: 1
}

fun Job.discoverSvaClassOutputs(iteration: Int? = null, refined: Boolean? = null): Pair<Int, Int>? {
	val folder = svaAvgDir().toFile()
	if (!folder.isDirectory) {
		return null
	}
	var maxIter = 0
	var maxLevel = 0
	for (name in folder.list() ?: return null) {
		val match = SVA_CLASS_FILE.matchEntire(name) ?: continue
		val fileIter = match.groupValues[1].toInt()
		if (iteration != null && fileIter != iteration) {
			continue
		}
		val isRefined = name.contains("_refined_level_")
		if (refined == true && !isRefined) {
			continue
		}
		if (refined == false && isRefined) {
			continue
		}
		maxIter = maxOf(maxIter, fileIter)
		maxLevel = maxOf(maxLevel, match.groupValues[2].toInt())
	}
	if (maxLevel <= 0) {
		return null
	}
	return maxLevel to maxOf(maxIter, 1)
}

fun Job.svaClassVolumePath(iter: Int, classNum: Int, refined: Boolean = false, ext: String = "webp"): Path {
	val avg = svaAvgDir()
	val kind = if (refined) "refined_level" else "level"
	val iterTok = "%03d".format(iter)
	val fileIndex = if (refined) {
		SvaFamily.refinedFileIndex(classNum, svaClassSelectionOrder())
	} else {
		classNum - 1
	}
	val clsTok = "%03d".format(fileIndex)
	val level = svaParams()?.classes
	if (level != null && level > 0) {
		val exact = avg / "${dir.fileName}_iteration_${iterTok}_${kind}_${level}_average_${clsTok}.$ext"
		if (exact.toFile().isFile) {
			return exact
		}
	}
	val needle = "_iteration_${iterTok}_${kind}_"
	val tail = "_average_${clsTok}.$ext"
	val match = avg.toFile().listFiles()?.firstOrNull { file ->
		file.isFile && file.name.contains(needle) && file.name.endsWith(tail)
	}
	return match?.toPath()
		?: avg / "${dir.fileName}_iteration_${iterTok}_${kind}_${level ?: 0}_average_${clsTok}.$ext"
}

fun Job.findUpstreamSvaClassify(): TomographySvaClassifyJob? {
	var current: Job? = inputs.firstOrNull()?.let { try { it.resolveJob<Job>() } catch (_: Exception) { null } }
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

/** Persist classify-gallery includes so PYP class-select can filter the particle list. */
suspend fun Job.writeUpstreamClassifySelection(downstreamName: String) {
	val classify = findUpstreamSvaClassify() ?: return
	classify.writeSelectedClassesFile()
	val selected = classify.selectedClassNums()
	if (classify.allClassNums().isEmpty()) {
		throw ServiceException("No classes found on the upstream STA classification block")
	}
	if (selected.isEmpty()) {
		throw ServiceException(
			"Include at least one class on the STA classification View tab before running $downstreamName"
		)
	}
	val project = projectOrThrow()
	dir.createDirsIfNeededAs(project.osUsername)
	val text = selected.joinToString("\n").let { if (it.isEmpty()) it else "$it\n" }
	(dir / "selected_classes.txt").writeStringAs(project.osUsername, text)
}

fun Job.svaClassSelectionOrder(): List<Int> {
	val raw = try {
		pypParametersOrNewestArgs().svaClassSelection
	} catch (_: Exception) {
		null
	}
	return SvaFamily.parseClassSelectionOrder(raw)
}

/**
 * Class occupancies from MPI_Classification `Class N(count):` log lines.
 * Prefers on-disk PYP logs, then cluster stdout / streamed pypLog.
 */
fun Job.svaClassOccupanciesFromLogs(): Map<Int, Int> {
	// Membership is logged ("Class N(count):") before the block is marked
	// finished, while references are still being written. Read it then so
	// the gallery does not keep the classes.txt fallback, which counts
	// unassigned particles as class 1.
	val fromFiles = SvaClassOccupancy.latestByClass(svaRunLogText())
	if (fromFiles.isNotEmpty()) {
		return fromFiles
	}
	return svaMode1LogFallback(SvaClassOccupancy.LOG_NEEDLE) { SvaClassOccupancy.latestByClass(it) }
}

/** 3-foldedness or reference-distance scores from on-disk PYP logs, then cluster stdout. */
fun Job.svaClassScoresFromLogs(): SvaThreefoldedness.Scores {
	if (!svaHasFinishedRun()) {
		return SvaThreefoldedness.Scores.Empty
	}
	val fromFiles = SvaThreefoldedness.latestScores(svaRunLogText())
	if (fromFiles.isNotEmpty()) {
		return fromFiles
	}
	val fromFold = svaMode1LogFallback("3-foldedness") { SvaThreefoldedness.latestByClass(it) }
	if (fromFold.isNotEmpty()) {
		return SvaThreefoldedness.Scores(fromFold, SvaThreefoldedness.METADATA_LABEL)
	}
	val fromDist = svaMode1LogFallback("Distances to") { SvaThreefoldedness.latestByClass(it) }
	if (fromDist.isNotEmpty()) {
		return SvaThreefoldedness.Scores(fromDist, SvaThreefoldedness.DISTANCE_LABEL)
	}
	return SvaThreefoldedness.Scores.Empty
}

fun Job.svaThreefoldednessFromLogs(): Map<Int, Double> =
	svaClassScoresFromLogs().values

private fun <V> Job.svaMode1LogFallback(
	needle: String,
	parse: (Sequence<String>) -> Map<Int, V>
): Map<Int, V> {
	val jobs = ClusterJob.getByMicromonJob(idOrThrow)
	val mode1 = jobs.filter { SvaThreefoldedness.looksLikeMode1(it.webName, it.clusterName) }
	val search = (if (mode1.isNotEmpty()) mode1 else jobs)
		.sortedByDescending { it.getLog()?.finishedTimestamp() ?: 0L }
	for (clusterJob in search) {
		val streamed = try {
			Database.instance.pypLog.msgsContaining(clusterJob.idOrThrow, needle)
		} catch (_: Exception) {
			emptyList()
		}
		val fromStream = parse(streamed.asSequence())
		if (fromStream.isNotEmpty()) {
			return fromStream
		}
		val stored = clusterJob.getLog()?.result?.out.orEmpty()
		val fromStored = parse(stored.lineSequence())
		if (fromStored.isNotEmpty()) {
			return fromStored
		}
	}
	return emptyMap()
}

private fun Job.svaRunLogText(): String {
	val logDir = dir / "log"
	if (!logDir.exists()) {
		return ""
	}
	val preferred = logDir / "sva_run.log"
	val others = try {
		logDir.listDirectoryEntries("*.log").filter { it != preferred }
	} catch (_: Exception) {
		emptyList()
	}
	val sb = StringBuilder()
	for (path in listOf(preferred) + others) {
		if (!path.isRegularFile()) continue
		val text = try {
			path.readString()
		} catch (_: Exception) {
			continue
		}
		if (text.isBlank()) continue
		sb.append(text)
		if (!text.endsWith('\n')) {
			sb.append('\n')
		}
	}
	return sb.toString()
}

fun Job.svaParams(): Tomography3DAVGParams? {
	val values = pypParameters()
		?: newestArgValues()?.toArgValues(Backend.instance.pypArgsWithMicromon)
	val classifyOnly = baseConfig.id == SvaFamily.CLASSIFY_ID
	val blockIter = if (classifyOnly) svaBlockIteration() else null
	val discovered = discoverSvaClassOutputs(
		iteration = blockIter,
		refined = if (classifyOnly) false else null
	)
	if (values == null && discovered == null) {
		return null
	}
	return try {
		Tomography3DAVGParams(
			classes = discovered?.first ?: values?.svaClassNum ?: 0,
			iterations = blockIter
				?: discovered?.second
				?: values?.svaIterations?.coerceAtLeast(1)
				?: 1,
			centeringIterations = values?.svaCenteringIterations ?: 1,
			applySymmetry = values?.svaApplySymmetry ?: true
		)
	} catch (_: Exception) {
		discovered?.let { (classes, iterations) ->
			Tomography3DAVGParams(classes, iterations, 1, true)
		}
	}
}

fun seedSvaMode(values: ArgValuesToml, mode: String): ArgValuesToml {
	// Use the full PYP arg set: sva_mode is hidden on the split blocks, so
	// filter(configId) omits it and ArgValues.svaMode throws.
	val av = values.toArgValues(Backend.instance.pypArgsWithMicromon)
	av.svaMode = mode
	return av.toToml()
}

fun ApplicationCall.authSvaAveragingJob(jobId: String, permission: ProjectPermission): AuthInfo<Job> {
	val auth = authJob<Job>(jobId, permission)
	if (!SvaFamily.isAveraging(auth.job.baseConfig.id)) {
		throw WrongJobTypeException(auth.job, Tomography3DAVGJob::class)
	}
	return auth
}
