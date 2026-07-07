package edu.duke.bartesaghi.micromon.pyp

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.exists
import edu.duke.bartesaghi.micromon.files.toDoc
import edu.duke.bartesaghi.micromon.jobs.RefinementJobs
import edu.duke.bartesaghi.micromon.jobs.TomographyMcoreRefineJob
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.services.ReconstructionMetaData
import edu.duke.bartesaghi.micromon.services.ReconstructionPlots
import edu.duke.bartesaghi.micromon.symlink
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.text.NumberFormat
import java.time.Instant
import java.util.Locale
import kotlin.io.path.div
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

object McoreRefinementSync {

	private val log = LoggerFactory.getLogger(McoreRefinementSync::class.java)
	private val chainOffsetFile = "m/mcore_chain_iteration_offset"
	private const val FirstIteration = 2

	private data class SpeciesInfo(val dir: Path, val name: String)

	suspend fun sync(job: TomographyMcoreRefineJob) {
		val species = findSpecies(job.dir) ?: return
		val versions = listVersionDirs(species.dir, species.name)
		if (versions.isEmpty()) {
			return
		}

		val offset = readChainIterationOffset(job.dir)
		val mapsDir = job.dir / "frealign" / "maps"
		val logDir = job.dir / "frealign" / "log"
		Files.createDirectories(mapsDir)
		Files.createDirectories(logDir)

		for ((index, versionDir) in versions.withIndex()) {
			val versionIndex = index + 1
			val displayIteration = versionIndex + FirstIteration - 1
			if (versionIndex <= offset) {
				linkVersion(job, species.name, versionDir, displayIteration, mapsDir)
			} else {
				publishVersion(job, species.name, versionDir, displayIteration, mapsDir, logDir)
			}
		}
	}

	private fun findSpecies(jobDir: Path): SpeciesInfo? {
		val speciesRoot = jobDir / "m" / "species"
		if (!speciesRoot.isDirectory()) {
			return null
		}
		val speciesDir = Files.list(speciesRoot)
			.filter { it.isDirectory() }
			.sorted()
			.findFirst()
			.orElse(null)
			?: return null

		val speciesFile = Files.list(speciesDir)
			.filter { it.fileName.toString().endsWith(".species") }
			.findFirst()
			.orElse(null)
		val speciesName = speciesFile?.fileName?.toString()
			?.removeSuffix(".species")
			?: speciesDir.fileName.toString().substringBeforeLast('_')
		return SpeciesInfo(speciesDir, speciesName)
	}

	private fun versionMarker(versionDir: Path, speciesName: String): Path? {
		listOf("_half1.mrc", "_filtsharp.mrc", "_filt.mrc").forEach { suffix ->
			val path = versionDir / "${speciesName}$suffix"
			if (path.isRegularFile()) {
				return path
			}
		}
		return null
	}

	private fun listVersionDirs(speciesDir: Path, speciesName: String): List<Path> {
		val versionsDir = speciesDir / "versions"
		val versionDirs = if (versionsDir.isDirectory()) {
			Files.list(versionsDir)
				.filter { it.isDirectory() }
				.sorted { a, b ->
					val am = versionMarker(a, speciesName)?.let { Files.getLastModifiedTime(it) }?.toMillis() ?: 0L
					val bm = versionMarker(b, speciesName)?.let { Files.getLastModifiedTime(it) }?.toMillis() ?: 0L
					am.compareTo(bm)
				}
				.toList()
		} else {
			emptyList()
		}

		val rootHalf1 = speciesDir / "${speciesName}_half1.mrc"
		if (!rootHalf1.isRegularFile()) {
			return versionDirs
		}
		if (versionDirs.isEmpty()) {
			return listOf(speciesDir)
		}

		val latestVersionMtime = versionMarker(versionDirs.last(), speciesName)
			?.let { Files.getLastModifiedTime(it).toMillis() }
			?: 0L
		return if (Files.getLastModifiedTime(rootHalf1).toMillis() > latestVersionMtime + 1000) {
			versionDirs + speciesDir
		} else {
			versionDirs
		}
	}

	private fun linkVersion(
		job: TomographyMcoreRefineJob,
		speciesName: String,
		versionDir: Path,
		iteration: Int,
		mapsDir: Path
	) {
		val classNum = 1
		val name = Reconstruction.filenameFragment(job, classNum, iteration)
		val half1 = versionDir / "${speciesName}_half1.mrc"
		val half2 = versionDir / "${speciesName}_half2.mrc"
		var sharp = versionDir / "${speciesName}_filtsharp.mrc"
		if (!sharp.isRegularFile()) {
			sharp = versionDir / "${speciesName}_filt.mrc"
		}
		if (!half1.isRegularFile() || !sharp.isRegularFile()) {
			log.warn("Skipping linked M-core version {} in {}: missing maps", iteration, versionDir)
			return
		}

		linkMap(half1, mapsDir / "${name}_half1.mrc")
		if (half2.isRegularFile()) {
			linkMap(half2, mapsDir / "${name}_half2.mrc")
		}
		linkMap(sharp, mapsDir / "${name}_filtsharp.mrc")
		linkMap(sharp, mapsDir / "${name}.mrc")
		log.debug("Linked upstream M-core reconstruction {} as {} (not published)", iteration, name)
	}

	private suspend fun publishVersion(
		job: TomographyMcoreRefineJob,
		speciesName: String,
		versionDir: Path,
		iteration: Int,
		mapsDir: Path,
		logDir: Path
	) {
		val classNum = 1
		val name = Reconstruction.filenameFragment(job, classNum, iteration)
		val half1 = versionDir / "${speciesName}_half1.mrc"
		val half2 = versionDir / "${speciesName}_half2.mrc"
		var sharp = versionDir / "${speciesName}_filtsharp.mrc"
		if (!sharp.isRegularFile()) {
			sharp = versionDir / "${speciesName}_filt.mrc"
		}
		if (!half1.isRegularFile() || !sharp.isRegularFile()) {
			log.warn("Skipping M-core version {} in {}: missing maps", iteration, versionDir)
			return
		}

		materialize(half1, mapsDir / "${name}_half1.mrc")
		if (half2.isRegularFile()) {
			materialize(half2, mapsDir / "${name}_half2.mrc")
		}
		materialize(sharp, mapsDir / "${name}_filtsharp.mrc")
		materialize(sharp, mapsDir / "${name}.mrc")
		materialize(sharp, mapsDir / "${name}_crop.mrc")

		val fscStar = versionDir / "${speciesName}_fsc.star"
		val speciesFile = versionDir / "${speciesName}.species"
		val particlesStar = versionDir / "${speciesName}_particles.star"
		val resolution = readGlobalResolution(
			if (speciesFile.isRegularFile()) speciesFile else speciesDirParentSpecies(speciesName, versionDir)
		)
		val particles = countStarParticles(particlesStar)
		val fsc = parseFscStar(fscStar)

		val metadata = ReconstructionMetaData(
			particlesTotal = particles.toDouble(),
			particlesUsed = particles.toDouble(),
			phaseResidual = 0.0,
			occ = 0.0,
			logp = 0.0,
			sigma = resolution
		)
		val plots = emptyPlots()

		Database.instance.reconstructions.write(job.idOrThrow, name) {
			set("jobId", job.idOrThrow)
			set("reconstructionId", name)
			set("timestamp", Instant.now().toEpochMilli())
			set("classNum", classNum)
			set("iteration", iteration)
			set("metadata", metadata.toDoc())
			set("fsc", fsc)
			set("plots", plots.toDoc())
		}

		val formatter = NumberFormat.getIntegerInstance(Locale.US)
		Database.instance.jobs.update(
			job.idOrThrow,
			Updates.set("latestReconstructionId", name),
			Updates.set(
				"jobInfoString",
				"Iteration $iteration: ${formatter.format(particles)} particles, ${"%.1f".format(resolution)} A"
			)
		)

		(logDir / "${name}_mreconst.log").toFile().writeText(
			buildString {
				appendLine("M-core version ${versionDir.fileName} (iteration $iteration)")
				appendLine("Global resolution: ${"%.2f".format(resolution)} A")
				appendLine("Particles: $particles")
			}
		)

		RefinementJobs.eventListeners.sendReconstruction(job.idOrThrow, name)
		refreshMapPreview(job, name, mapsDir)
	}

	private fun refreshMapPreview(job: TomographyMcoreRefineJob, name: String, mapsDir: Path) {
		val webp = mapsDir / "${name}_map.webp"
		if (webp.exists()) {
			return
		}
		try {
			ProcessBuilder(
				"python3",
				"-c",
				"import os; os.chdir('${job.dir}'); " +
					"from pyp.system import project_params; " +
					"from pyp.postprocess.mcore_refine import refresh_map_previews; " +
					"p=project_params.load_parameters('.'); " +
					"refresh_map_previews(p) if p and p != 0 else None"
			)
				.directory(job.dir.toFile())
				.start()
				.waitFor()
		} catch (ex: Exception) {
			log.debug("Could not generate M-core map preview for {}", name, ex)
		}
	}

	private fun speciesDirParentSpecies(speciesName: String, versionDir: Path): Path =
		versionDir.parent / "${speciesName}.species"

	private fun readChainIterationOffset(jobDir: Path): Int {
		val marker = jobDir / chainOffsetFile
		if (!marker.isRegularFile()) {
			return 0
		}
		return marker.toFile().readText().trim().toIntOrNull() ?: 0
	}

	private fun linkMap(source: Path, target: Path) {
		Files.createDirectories(target.parent)
		if (target.exists()) {
			Files.delete(target)
		}
		try {
			source.toAbsolutePath().symlink(target)
		} catch (_: Exception) {
			Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING)
		}
	}

	private fun materialize(source: Path, target: Path) {
		Files.createDirectories(target.parent)
		if (target.exists()) {
			Files.delete(target)
		}
		try {
			Files.createLink(target, source)
		} catch (_: Exception) {
			Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING)
		}
	}

	private fun readGlobalResolution(speciesFile: Path): Double {
		if (!speciesFile.isRegularFile()) {
			return 0.0
		}
		val match = Regex("""<Param Name="GlobalResolution" Value="([^"]*)"""")
			.find(speciesFile.toFile().readText())
			?: return 0.0
		return match.groupValues[1].toDoubleOrNull() ?: 0.0
	}

	private fun countStarParticles(starFile: Path): Int {
		if (!starFile.isRegularFile()) {
			return 0
		}
		var inData = false
		var count = 0
		starFile.toFile().forEachLine { line ->
			val trimmed = line.trim()
			when {
				trimmed.startsWith("data_") -> inData = true
				!inData || trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("_") -> Unit
				else -> count++
			}
		}
		return count
	}

	private fun parseFscStar(starFile: Path): List<List<Double>> {
		if (!starFile.isRegularFile()) {
			return listOf(listOf(0.0, 0.0))
		}
		val headers = mutableListOf<String>()
		val rows = mutableListOf<List<Double>>()
		var inLoop = false
		starFile.toFile().forEachLine { line ->
			val trimmed = line.trim()
			when {
				trimmed == "loop_" -> {
					headers.clear()
					inLoop = true
				}
				trimmed.startsWith("data_") -> inLoop = false
				inLoop && trimmed.startsWith("_") -> headers.add(trimmed.split(Regex("\\s+"))[0])
				inLoop && headers.isNotEmpty() && trimmed.isNotEmpty() && !trimmed.startsWith("#") -> {
					val parts = trimmed.split(Regex("\\s+"))
					if (parts.size >= headers.size) {
						val row = headers.zip(parts).toMap()
						val resolution = row.entries.firstOrNull { it.key.contains("Resolution") }
							?.value?.toDoubleOrNull()
						val fsc = row.entries.firstOrNull {
							it.key.contains("FSCMasked") || it.key.contains("FSCCorrected")
						}?.value?.toDoubleOrNull()
						if (resolution != null && fsc != null && resolution.isFinite() && resolution > 0) {
							rows.add(listOf(resolution, fsc))
						}
					}
				}
			}
		}
		return rows.ifEmpty { listOf(listOf(0.0, 0.0)) }
	}

	private fun emptyHistogram() =
		ReconstructionPlots.Histogram(listOf(0.0), listOf(0.0, 1.0))

	private fun emptyPlots() = ReconstructionPlots(
		defRotHistogram = listOf(listOf(0.0)),
		defRotScores = listOf(listOf(0.0)),
		rotHist = emptyHistogram(),
		defHist = emptyHistogram(),
		scoresHist = emptyHistogram(),
		occHist = emptyHistogram(),
		logpHist = emptyHistogram(),
		sigmaHist = emptyHistogram(),
	)
}