package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.exists
import edu.duke.bartesaghi.micromon.linux.Filesystem
import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.listFolderFastAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.readStringAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.writeStringAs
import edu.duke.bartesaghi.micromon.mongo.getListOfNullables
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.TomographyClassSelectionNodeConfig
import edu.duke.bartesaghi.micromon.readString
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.projects.RepresentativeImage
import edu.duke.bartesaghi.micromon.projects.RepresentativeImageType
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.remote.ServiceException
import org.bson.Document
import org.bson.conversions.Bson
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.div
import kotlin.io.path.extension
import kotlin.io.path.name


class TomographyClassSelectionJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<TomographyClassSelectionArgs>()
	var inMovieRefinement: CommonJobData.DataId? by InputProp(config.movieRefinementIn)
	var excludedClassNums: List<Int> = emptyList()
	var finishedExcludedClassNums: List<Int>? = null
	var numParticles: Long = 0

	companion object : JobInfo {

		override val config = TomographyClassSelectionNodeConfig
		override val dataType = JobInfo.DataType.TiltSeries
		override val dataClass = TomographyClassSelectionData::class

		override fun args(): Args {
			val all = Backend.instance.pypArgsWithMicromon
			return if (all.block(config.configId) != null) {
				all.filter(config.configId)
			} else {
				Args(emptyList(), emptyList(), emptyList())
			}
		}

		override fun fromDoc(doc: Document) = TomographyClassSelectionJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { TomographyClassSelectionArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { TomographyClassSelectionArgs.fromDoc(it) }
			excludedClassNums = doc.getListOfNullables<Number>("excludedClassNums")
				?.mapNotNull { it?.toInt() }
				?: emptyList()
			finishedExcludedClassNums = doc.getListOfNullables<Number>("finishedExcludedClassNums")
				?.mapNotNull { it?.toInt() }
			numParticles = (doc.get("numParticles") as? Number)?.toLong() ?: 0L
			fromDoc(doc)
		}

		private fun TomographyClassSelectionArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
		}

		private fun TomographyClassSelectionArgs.Companion.fromDoc(doc: Document) =
			TomographyClassSelectionArgs(
				doc.getString("values")
			)

		private val occupancyCache = ConcurrentHashMap<String, Map<Int, Int>>()
		private val threefoldCache = ConcurrentHashMap<String, Map<Int, Double>>()
	}

	override fun createDoc(doc: Document) {
		super.createDoc(doc)
		doc["finishedArgs"] = args.finished?.toDoc()
		doc["nextArgs"] = args.next?.toDoc()
		doc["excludedClassNums"] = excludedClassNums
		doc["finishedExcludedClassNums"] = finishedExcludedClassNums
		doc["numParticles"] = numParticles
	}

	override fun updateDoc(updates: MutableList<Bson>) {
		super.updateDoc(updates)
		updates.add(Updates.set("finishedArgs", args.finished?.toDoc()))
		updates.add(Updates.set("nextArgs", args.next?.toDoc()))
		updates.add(Updates.set("excludedClassNums", excludedClassNums))
		updates.add(Updates.set("finishedExcludedClassNums", finishedExcludedClassNums))
		updates.add(Updates.set("numParticles", numParticles))
	}

	override fun isChanged() = args.hasNext()

	override suspend fun data() =
		TomographyClassSelectionData(
			commonData(),
			args,
			diagramImageURL(),
			excludedClassNums,
			selectedParticleCount(),
			selectedClassNums(),
			galleryImageURLs()
		)

	fun selectedParticleCount(): Long {
		if (hasFinishedOutput() && !stale) {
			return numParticles
		}
		val excluded = excludedClassNums.toSet()
		val cached = occupancyCache[occupancyCacheKey()]
			?: return numParticles
		return cached
			.filterKeys { it !in excluded }
			.values
			.sum()
			.toLong()
			.takeIf { it > 0L }
			?: numParticles
	}

	private fun occupancyCacheKey(): String {
		val upstream = findUpstream3DAVGJob()
		val params = upstream?.svaParams()
		return "${upstream?.idOrThrow ?: idOrThrow}:${params?.numClasses ?: 0}:${params?.numIterations ?: 0}"
	}

	fun findUpstream3DAVGJob(): Job? {
		var current: Job? = inMovieRefinement?.let { try { it.resolveJob<Job>() } catch (_: Exception) { null } }
		while (current != null) {
			if (current is Tomography3DAVGJob || current is TomographySvaClassifyJob) {
				return current
			}
			val parentInputs = current.inputs.toList()
			current = if (parentInputs.size == 1) {
				try { parentInputs[0].resolveJob<Job>() } catch (_: Exception) { null }
			} else null
		}
		return null
	}

	fun allClassNums(): List<Int> {
		val n = findUpstream3DAVGJob()?.svaParams()?.numClasses ?: 0
		return if (n > 0) (1..n).toList() else emptyList()
	}

	fun selectedClassNums(): List<Int> {
		val excluded = excludedClassNums.toSet()
		return allClassNums().filter { it !in excluded }
	}

	fun frealignDir() =
		dir / "frealign"

	fun selectedClassesFile() =
		dir / "selected_classes.txt"

	fun particlesFile() =
		frealignDir() / "${dir.fileName}_original_volumes.txt"

	fun hasFinishedOutput(): Boolean =
		args.finished != null

	fun syncStaleFromSelection() {
		val lastRun = finishedExcludedClassNums
		if (lastRun == null) {
			if (hasFinishedOutput() && !stale) {
				stale = true
			}
			return
		}
		stale = excludedClassNums.toSet() != lastRun.toSet()
	}

	suspend fun writeSelectedClassesFile() {
		val project = projectOrThrow()
		dir.createDirsIfNeededAs(project.osUsername)
		val included = selectedClassNums()
		selectedClassesFile().writeStringAs(project.osUsername, included.joinToString("\n").let { if (it.isEmpty()) it else "$it\n" })
	}

	/** Up to four selected-class webps for the diagram node thumbnail. */
	fun galleryImageURLs(size: ImageSize = ImageSize.Small): List<String> {
		val upstream = findUpstream3DAVGJob() ?: return emptyList()
		val iter = (upstream.svaParams()?.numIterations ?: 0).coerceAtLeast(1)
		return selectedClassNums().take(4).map { classNum ->
			ITomography3DAVGService.classImagePath(upstream.idOrThrow, iter, classNum, size)
		}
	}

	fun diagramImageURL(): String =
		galleryImageURLs().firstOrNull()
			?: "img/placeholder/${ImageSize.Small.id}"

	suspend fun classOccupancies(): Map<Int, Int> {
		val key = occupancyCacheKey()
		occupancyCache[key]?.let { return it }
		val upstream = findUpstream3DAVGJob()
		val fromLogs = upstream?.svaClassOccupanciesFromLogs().orEmpty()
		if (fromLogs.isNotEmpty()) {
			occupancyCache[key] = fromLogs
			return fromLogs
		}
		val parsed = loadUpstreamParticleList() ?: return emptyMap()
		val counts = parsed.countsByClass()
		if (counts.isNotEmpty()) {
			occupancyCache[key] = counts
		}
		return counts
	}

	/**
	 * 3-foldedness from the parent 3DAVG mode-1 logs.
	 *
	 * Prefers the live [StreamLog] copy in `pypLog`, then the finished stdout
	 * stored on the cluster job in `slurmLog`, then any leftover `out-*.log` file.
	 */
	suspend fun classThreefoldedness(): Map<Int, Double> {
		val key = occupancyCacheKey()
		threefoldCache[key]?.let { return it }
		val upstream = findUpstream3DAVGJob() ?: return emptyMap()
		val fromLogs = upstream.svaThreefoldednessFromLogs()
		if (fromLogs.isNotEmpty()) {
			threefoldCache[key] = fromLogs
			return fromLogs
		}
		val jobs = ClusterJob.getByMicromonJob(upstream.idOrThrow)
		if (jobs.isEmpty()) {
			return emptyMap()
		}
		val mode1 = jobs.filter { SvaThreefoldedness.looksLikeMode1(it.webName, it.clusterName) }
		val search = if (mode1.isNotEmpty()) {
			listOfNotNull(
				mode1.maxWithOrNull(
					compareBy<ClusterJob> { SvaThreefoldedness.iterationFromName(it.webName) ?: -1 }
						.thenBy { it.logTimestamp() }
				)
			)
		} else {
			jobs.sortedByDescending { it.logTimestamp() }
		}
		for (clusterJob in search) {
			val values = threefoldednessFrom(clusterJob)
			if (values.isNotEmpty()) {
				threefoldCache[key] = values
				return values
			}
		}
		return emptyMap()
	}

	private fun ClusterJob.logTimestamp(): Long =
		getLog()?.finishedTimestamp()
			?: getLog()?.submittedTimestamp()
			?: 0L

	private suspend fun threefoldednessFrom(clusterJob: ClusterJob): Map<Int, Double> {
		val streamed = try {
			edu.duke.bartesaghi.micromon.mongo.Database.instance.pypLog
				.msgsContaining(clusterJob.idOrThrow, "3-foldedness")
		} catch (_: Exception) {
			emptyList()
		}
		val fromStream = SvaThreefoldedness.latestByClass(streamed.asSequence())
		if (fromStream.isNotEmpty()) {
			return fromStream
		}
		val stored = StringBuilder()
		fun appendLog(log: ClusterJob.Log?) {
			val out = log?.result?.out
			if (!out.isNullOrBlank()) {
				stored.append(out)
				if (!out.endsWith('\n')) {
					stored.append('\n')
				}
			}
		}
		appendLog(clusterJob.getLog())
		if (clusterJob.commands.isArray) {
			val n = clusterJob.commands.arraySize ?: 0
			for (i in 1..n) {
				appendLog(clusterJob.getLog(i))
			}
		}
		val fromStored = SvaThreefoldedness.latestByClass(stored.toString())
		if (fromStored.isNotEmpty()) {
			return fromStored
		}
		return SvaThreefoldedness.latestByClass(readLeftoverClusterLogs(clusterJob))
	}

	private suspend fun readLeftoverClusterLogs(clusterJob: ClusterJob): String {
		val texts = ArrayList<String>()
		suspend fun readPath(path: Path) {
			if (!path.exists()) return
			val text = try {
				path.readStringAs(clusterJob.osUsername)
			} catch (_: Exception) {
				try {
					path.readString()
				} catch (_: Exception) {
					return
				}
			}
			if (text.isNotBlank()) {
				texts.add(text)
			}
		}
		if (clusterJob.commands.isArray) {
			val n = clusterJob.commands.arraySize ?: 0
			for (i in 1..n) {
				readPath(clusterJob.outPath(i))
			}
		} else {
			readPath(clusterJob.outPath())
		}
		return texts.joinToString("\n")
	}

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()
		wwwDir.recreate()

		val selected = selectedClassNums()
		if (allClassNums().isEmpty()) {
			throw ServiceException("No classes found on the upstream Sub-tomogram averaging block")
		}
		if (selected.isEmpty()) {
			throw ServiceException("Select at least one class before running Class Selection")
		}

		writeSelectedClassesFile()

		val pypArgs = launchArgValues()
		pypArgs.dataMode = "tomo"
		Pyp.pyp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		args.run()
		update()
	}

	override fun representativeImage(): RepresentativeImage? =
		findUpstream3DAVGJob()?.representativeImage()

	override fun representativeImageUrl(repImage: RepresentativeImage): String? =
		findUpstream3DAVGJob()?.representativeImageUrl(repImage)
			?: diagramImageURL()

	override suspend fun finished() {
		writeSelectedClassesFile()
		numParticles = countParticlesInOutput()
		finishedExcludedClassNums = excludedClassNums
		stale = false
		update()
		Project.representativeImages[userId, projectId, RepresentativeImageType.Map, idOrThrow] = representativeImage()
	}

	override fun wipeData() {
		if (args.finished != null) {
			if (args.next == null) {
				args.next = args.finished
			}
			args.finished = null
		}
		excludedClassNums = emptyList()
		finishedExcludedClassNums = null
		numParticles = 0
		stale = true
		update()
	}

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values

	/** Counts the particles PYP kept, falling back to the upstream occupancies of the selected classes. */
	private suspend fun countParticlesInOutput(): Long {
		val osUsername = projectOrThrow().osUsername
		val path = particlesFile()
		if (path.exists()) {
			val rows = try {
				SvaParticleClassFilter.parse(path.readStringAs(osUsername)).rows.size.toLong()
			} catch (_: Exception) {
				0L
			}
			if (rows > 0L) {
				return rows
			}
		}
		val selected = selectedClassNums().toSet()
		return classOccupancies()
			.filterKeys { it in selected }
			.values
			.sum()
			.toLong()
	}

	private suspend fun loadUpstreamParticleList(): SvaParticleClassFilter.ParsedList? {
		val upstream = findUpstream3DAVGJob() ?: return null
		val osUsername = projectOrThrow().osUsername
		val dirs = listOf(upstream.svaAvgDir(), upstream.dir / "frealign", upstream.dir)
		val ranked = ArrayList<Pair<Int, Path>>()
		for (folder in dirs) {
			if (!folder.exists()) continue
			val files = folder.listFolderFastAs(osUsername)
				?.filter { it.type == Filesystem.File.Type.Reg }
				?: continue
			for (file in files) {
				val path: Path = folder / file.name
				if (!SvaParticleClassFilter.looksLikeParticleList(file.name, path.extension)) {
					continue
				}
				val score = SvaParticleClassFilter.nameScore(file.name)
				if (score < 0) continue
				ranked.add(score to path)
			}
		}
		ranked.sortByDescending { it.first }
		for ((_, path) in ranked.take(3)) {
			val text = try {
				path.readStringAs(osUsername)
			} catch (_: Exception) {
				continue
			}
			if (text.isBlank()) continue
			val parsed = try {
				SvaParticleClassFilter.parse(text)
			} catch (_: Exception) {
				continue
			}
			if (SvaParticleClassFilter.scoreCandidate(path, parsed) >= 0) {
				return parsed
			}
		}
		return null
	}
}
