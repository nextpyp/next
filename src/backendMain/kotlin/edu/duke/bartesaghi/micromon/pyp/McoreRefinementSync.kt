package edu.duke.bartesaghi.micromon.pyp

import com.fasterxml.jackson.databind.ObjectMapper
import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.exists
import edu.duke.bartesaghi.micromon.files.readReconstructionMetadata
import edu.duke.bartesaghi.micromon.files.readReconstructionPlotData
import edu.duke.bartesaghi.micromon.files.toDoc
import edu.duke.bartesaghi.micromon.jobs.RefinementJobs
import edu.duke.bartesaghi.micromon.jobs.TomographyMcoreRefineJob
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.services.ReconstructionMetaData
import edu.duke.bartesaghi.micromon.services.ReconstructionPlots
import org.bson.Document
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.text.NumberFormat
import java.time.Instant
import java.util.Locale
import kotlin.io.path.div
import kotlin.io.path.isDirectory
import kotlin.io.path.isSymbolicLink

object McoreRefinementSync {

	private val log = LoggerFactory.getLogger(McoreRefinementSync::class.java)
	private val mapper = ObjectMapper()
	private const val FirstIteration = 2

	private data class SpeciesInfo(val dir: Path, val name: String)

	private data class PlotPayload(
		val plots: Map<String, Any>,
		val metadata: Map<String, Any>,
	)

	suspend fun sync(job: TomographyMcoreRefineJob) {
		// Intentionally a no-op. Publishing reconstructions from inherited
		// m/species maps at Launch/UI-load time caused premature Maps-tab
		// entries. New reconstructions are published by pyp's MCore stdout
		// observer via write_reconstruction.
		log.debug("Skipping M-core reconstruction disk sync for job {}", job.idOrThrow)
		return

		@Suppress("UNREACHABLE_CODE")
		val species = findSpecies(job.dir) ?: return
		val versions = listVersionDirs(species.dir, species.name)
		if (versions.isEmpty()) {
			return
		}

		val mapsDir = job.dir / "frealign" / "maps"
		val logDir = job.dir / "frealign" / "log"
		Files.createDirectories(mapsDir)
		Files.createDirectories(logDir)

		val publishedNames = mutableSetOf<String>()
		var localVersionIndex = 0
		for ((index, versionDir) in versions.withIndex()) {
			if (versionIsSymlinkedFromUpstream(versionDir, species.name)) {
				log.debug(
					"Skipping upstream-chained M-core version {} ({})",
					index + 1,
					versionDir.fileName,
				)
				continue
			}
			localVersionIndex += 1
			val displayIteration = localVersionIndex + FirstIteration - 1
			publishVersion(job, species.name, versionDir, displayIteration, mapsDir, logDir)
				?.let { publishedNames.add(it) }
		}

		// drop reconstruction records (and orphaned map files) left over from earlier runs that
		// produced more/differently-numbered iterations, so the "latest" thumbnail can't point at
		// an iteration this block no longer has
		if (publishedNames.isNotEmpty()) {
			pruneStaleReconstructions(job, publishedNames, mapsDir)
		}

		refreshJobInfoString(job, mapsDir)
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
			.filter { path -> path.fileName.toString().endsWith(".species") }
			.findFirst()
			.orElse(null)
		val speciesName = speciesFile?.fileName?.toString()
			?.removeSuffix(".species")
			?: speciesDir.fileName.toString().substringBeforeLast('_')
		return SpeciesInfo(speciesDir, speciesName)
	}

	private fun mapExists(path: Path): Boolean =
		Files.exists(path) && !Files.isDirectory(path)

	private fun versionMarker(versionDir: Path, speciesName: String): Path? {
		listOf("_half1.mrc", "_filtsharp.mrc", "_filt.mrc").forEach { suffix ->
			val path = versionDir / "${speciesName}$suffix"
			if (mapExists(path)) {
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

		if (versionDirs.isNotEmpty()) {
			return versionDirs
		}

		val rootHalf1 = speciesDir / "${speciesName}_half1.mrc"
		return if (mapExists(rootHalf1)) {
			listOf(speciesDir)
		} else {
			emptyList()
		}
	}

	private fun versionIsSymlinkedFromUpstream(versionDir: Path, speciesName: String): Boolean {
		listOf("_half1.mrc", "_filtsharp.mrc", "_filt.mrc").forEach { suffix ->
			val path = versionDir / "${speciesName}$suffix"
			if (path.isSymbolicLink()) {
				return true
			}
		}
		return false
	}

	private suspend fun publishVersion(
		job: TomographyMcoreRefineJob,
		speciesName: String,
		versionDir: Path,
		iteration: Int,
		mapsDir: Path,
		logDir: Path
	): String? {
		val classNum = 1
		val name = Reconstruction.filenameFragment(job, classNum, iteration)
		val half1 = versionDir / "${speciesName}_half1.mrc"
		val half2 = versionDir / "${speciesName}_half2.mrc"
		var sharp = versionDir / "${speciesName}_filtsharp.mrc"
		if (!mapExists(sharp)) {
			sharp = versionDir / "${speciesName}_filt.mrc"
		}
		if (!mapExists(half1) || !mapExists(sharp)) {
			log.warn("Skipping M-core version {} in {}: missing maps", iteration, versionDir)
			return null
		}

		materialize(half1, mapsDir / "${name}_half1.mrc")
		if (mapExists(half2)) {
			materialize(half2, mapsDir / "${name}_half2.mrc")
		}
		materialize(sharp, mapsDir / "${name}_filtsharp.mrc")
		materialize(sharp, mapsDir / "${name}.mrc")
		materialize(sharp, mapsDir / "${name}_crop.mrc")

		val fscStar = versionDir / "${speciesName}_fsc.star"
		val speciesFile = versionDir / "${speciesName}.species"
		val particlesStar = versionDir / "${speciesName}_particles.star"
		val resolution = readGlobalResolution(
			when {
				mapExists(speciesFile) -> speciesFile
				else -> speciesDirParentSpecies(speciesName, versionDir)
			}
		)
		val particles = countStarParticles(particlesStar)
		val fsc = parseFscStar(fscStar)

		val existing = Reconstruction.get(job.idOrThrow, name)
		val loadedPlots = if (existing?.plots != null && !plotsLookEmpty(existing.plots)) {
			null
		} else {
			loadMcorePlots(job, particlesStar, name, resolution)
		}
		val plots = when {
			existing?.plots != null && !plotsLookEmpty(existing.plots) -> existing.plots
			loadedPlots != null -> Document(loadedPlots.plots).readReconstructionPlotData()
			else -> emptyPlots()
		}
		val metadata = (loadedPlots?.metadata?.let { Document(it).readReconstructionMetadata() }
			?: existing?.metadata
			?: ReconstructionMetaData(
				particlesTotal = particles.toDouble(),
				particlesUsed = particles.toDouble(),
				phaseResidual = 0.0,
				occ = 0.0,
				logp = 0.0,
				sigma = resolution,
			)).let { current ->
			if (resolution > 0) {
				current.copy(sigma = resolution)
			} else {
				current
			}
		}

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

		(logDir / "${name}_mreconst.log").toFile().writeText(
			buildString {
				appendLine("M-core version ${versionDir.fileName} (iteration $iteration)")
				appendLine("Global resolution: ${"%.2f".format(resolution)} A")
				appendLine("Particles: $particles")
			}
		)

		RefinementJobs.eventListeners.sendReconstruction(job.idOrThrow, name)
		refreshMapPreview(job, name, mapsDir)
		refreshMcoreBild(job, particlesStar, name, mapsDir)

		return name
	}

	private fun pruneStaleReconstructions(
		job: TomographyMcoreRefineJob,
		publishedNames: Set<String>,
		mapsDir: Path,
	) {
		val stale = Reconstruction.getAll(job.idOrThrow) { reconstructions ->
			reconstructions
				.map { it.reconstructionId }
				.filter { it !in publishedNames }
				.toList()
		}
		if (stale.isEmpty()) {
			return
		}
		for (name in stale) {
			Database.instance.reconstructions.delete(job.idOrThrow, name)
			deleteMapArtifacts(mapsDir, name)
		}
		log.info("Pruned {} stale M-core reconstruction(s) for job {}", stale.size, job.idOrThrow)
	}

	private fun deleteMapArtifacts(mapsDir: Path, name: String) {
		if (!mapsDir.isDirectory()) {
			return
		}
		try {
			Files.list(mapsDir)
				.filter { it.fileName.toString().startsWith(name) }
				.toList()
				.forEach { path ->
					try {
						Files.deleteIfExists(path)
					} catch (_: Exception) {
					}
				}
		} catch (ex: Exception) {
			log.debug("Failed to clean stale M-core map artifacts for {}", name, ex)
		}
	}

	private fun refreshJobInfoString(job: TomographyMcoreRefineJob, mapsDir: Path) {
		// pick the newest iteration whose map preview actually exists, so the block thumbnail always
		// resolves to a real image; only fall back to the raw newest iteration if none have a preview
		val latest = Reconstruction.getAll(job.idOrThrow) { reconstructions ->
			val all = reconstructions.toList()
			all
				.filter { mapExists(mapsDir / "${it.reconstructionId}_map.webp") }
				.maxByOrNull { it.iteration }
				?: all.maxByOrNull { it.iteration }
		} ?: return

		val metadata = latest.metadata
		val formatter = NumberFormat.getIntegerInstance(Locale.US)
		val particles = formatter.format(metadata.particlesUsed.toInt())
		val jobInfoString = if (metadata.sigma > 0) {
			"Iteration ${latest.iteration}: $particles particles, ${"%.1f".format(metadata.sigma)} A"
		} else {
			"Iteration ${latest.iteration}: $particles particles"
		}

		Database.instance.jobs.update(
			job.idOrThrow,
			Updates.set("latestReconstructionId", latest.reconstructionId),
			Updates.set("jobInfoString", jobInfoString),
		)
		job.latestReconstructionId = latest.reconstructionId
		job.jobInfoString = jobInfoString
	}

	private fun loadMcorePlots(
		job: TomographyMcoreRefineJob,
		particlesStar: Path,
		reconstructionName: String,
		resolution: Double,
	): PlotPayload? {
		if (!mapExists(particlesStar)) {
			return null
		}

		val script = """
			import json, sys
			from pyp.postprocess.mcore_refine import backfill_mcore_reconstruction_plots
			plots, metadata = backfill_mcore_reconstruction_plots(
			    ${jsonQuote(job.dir.toString())},
			    ${jsonQuote(particlesStar.toString())},
			    ${jsonQuote(reconstructionName)},
			    resolution=$resolution,
			)
			if plots is None or metadata is None:
			    sys.exit(2)
			print(json.dumps({"plots": plots, "metadata": metadata}))
		""".trimIndent()

		return try {
			val process = ProcessBuilder("python3", "-c", script)
				.directory(job.dir.toFile())
				.redirectErrorStream(true)
				.start()
			val output = process.inputStream.bufferedReader().readText()
			val exitCode = process.waitFor()
			if (exitCode != 0) {
				log.debug(
					"M-core plot backfill skipped for {} (exit {}): {}",
					reconstructionName,
					exitCode,
					output.trim().take(500)
				)
				return null
			}
			val jsonLine = output.lineSequence().lastOrNull { it.startsWith("{") } ?: return null
			mapper.readValue(jsonLine, PlotPayload::class.java)
		} catch (ex: Exception) {
			log.debug("M-core plot backfill failed for {}", reconstructionName, ex)
			null
		}
	}

	private fun jsonQuote(value: String): String =
		mapper.writeValueAsString(value)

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

	private fun refreshMcoreBild(
		job: TomographyMcoreRefineJob,
		particlesStar: Path,
		name: String,
		mapsDir: Path,
	) {
		val bild = mapsDir / "${name}.bild"
		if (bild.exists() || !mapExists(particlesStar)) {
			return
		}
		try {
			val script = """
				import sys
				from pyp.postprocess.mcore_refine import backfill_mcore_bild
				ok = backfill_mcore_bild(
				    ${jsonQuote(job.dir.toString())},
				    ${jsonQuote(particlesStar.toString())},
				    ${jsonQuote(name)},
				)
				sys.exit(0 if ok else 2)
			""".trimIndent()
			val process = ProcessBuilder("python3", "-c", script)
				.directory(job.dir.toFile())
				.redirectErrorStream(true)
				.start()
			val output = process.inputStream.bufferedReader().readText()
			val exitCode = process.waitFor()
			if (exitCode != 0) {
				log.debug(
					"M-core BILD backfill skipped for {} (exit {}): {}",
					name,
					exitCode,
					output.trim().take(500)
				)
			}
		} catch (ex: Exception) {
			log.debug("M-core BILD backfill failed for {}", name, ex)
		}
	}

	private fun speciesDirParentSpecies(speciesName: String, versionDir: Path): Path =
		versionDir.parent / "${speciesName}.species"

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
		if (!mapExists(speciesFile)) {
			return 0.0
		}
		val match = Regex("""<Param Name="GlobalResolution" Value="([^"]*)"""")
			.find(speciesFile.toFile().readText())
			?: return 0.0
		return match.groupValues[1].toDoubleOrNull() ?: 0.0
	}

	private fun countStarParticles(starFile: Path): Int {
		if (!mapExists(starFile)) {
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
		if (!mapExists(starFile)) {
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

	private fun plotsLookEmpty(plots: ReconstructionPlots): Boolean {
		if (plots.defRotHistogram.size > 1) {
			return false
		}
		val firstRow = plots.defRotHistogram.firstOrNull() ?: return true
		return firstRow.size <= 1
	}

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
