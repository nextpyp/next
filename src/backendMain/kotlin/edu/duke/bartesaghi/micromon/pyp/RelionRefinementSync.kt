package edu.duke.bartesaghi.micromon.pyp

import com.fasterxml.jackson.databind.ObjectMapper
import edu.duke.bartesaghi.micromon.files.readReconstructionMetadata
import edu.duke.bartesaghi.micromon.files.readReconstructionPlotData
import edu.duke.bartesaghi.micromon.files.toDoc
import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.nodes.SingleParticleHelixInimodel2dNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleInitialRefineRelionNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionClass3dNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyInitialRefineRelionNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyRelionClass3dNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyRelionRefinementNodeConfig
import edu.duke.bartesaghi.micromon.services.ReconstructionMetaData
import edu.duke.bartesaghi.micromon.services.ReconstructionPlots
import org.bson.Document
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.div
import kotlin.io.path.isDirectory

object RelionRefinementSync {

	private val log = LoggerFactory.getLogger(RelionRefinementSync::class.java)
	private val mapper = ObjectMapper()

	private data class PlotPayload(
		val plots: Map<String, Any>,
		val metadata: Map<String, Any>
	)

	suspend fun sync(job: Job) {
		val jobKind = when (job.baseConfig.id) {
			SingleParticleInitialRefineRelionNodeConfig.id,
			TomographyInitialRefineRelionNodeConfig.id -> "initial"
			SingleParticleHelixInimodel2dNodeConfig.id -> "helix"
			SingleParticleRelionRefinementNodeConfig.id,
			TomographyRelionRefinementNodeConfig.id -> "refine3d"
			SingleParticleRelionClass3dNodeConfig.id,
			TomographyRelionClass3dNodeConfig.id -> "class3d"
			else -> return
		}

		val relionDir = job.dir / "relion"
		if (!relionDir.isDirectory()) {
			return
		}

		Reconstruction.getAll(job.idOrThrow) { reconstructions ->
			reconstructions
				.filter { plotsLookEmpty(it.plots) }
				.forEach { reconstruction ->
					backfillPlots(job.dir, reconstruction, jobKind)
				}
		}
	}

	private fun backfillPlots(jobDir: Path, reconstruction: Reconstruction, jobKind: String) {
		val payload = runBackfillScript(jobDir, reconstruction.reconstructionId, reconstruction.iteration, jobKind)
			?: return

		val plotsDoc = Document(payload.plots)
		val metadataDoc = Document(payload.metadata)
		val plots = plotsDoc.readReconstructionPlotData()
		if (plotsLookEmpty(plots)) {
			return
		}

		val metadata = metadataDoc.readReconstructionMetadata()
		Database.instance.reconstructions.write(reconstruction.jobId, reconstruction.reconstructionId) {
			set("metadata", metadata.toDoc())
			set("plots", plots.toDoc())
		}

		log.info(
			"Backfilled Relion orientation plots for {} iteration {}",
			reconstruction.reconstructionId,
			reconstruction.iteration
		)
	}

	private fun runBackfillScript(
		jobDir: Path,
		reconstructionId: String,
		iteration: Int,
		jobKind: String
	): PlotPayload? {
		val script = """
			import json, sys
			from pyp.refine.relion import relion5
			plots, metadata = relion5.backfill_relion_reconstruction_plots(
			    ${jsonQuote(jobDir.toString())},
			    ${jsonQuote(reconstructionId)},
			    $iteration,
			    job_kind=${jsonQuote(jobKind)},
			)
			if plots is None or metadata is None:
			    sys.exit(2)
			print(json.dumps({"plots": plots, "metadata": metadata}))
		""".trimIndent()

		return try {
			val process = ProcessBuilder("python3", "-c", script)
				.directory(jobDir.toFile())
				.redirectErrorStream(true)
				.start()
			val output = process.inputStream.bufferedReader().readText()
			val exitCode = process.waitFor()
			if (exitCode != 0) {
				log.debug(
					"Relion plot backfill skipped for {} (exit {}): {}",
					reconstructionId,
					exitCode,
					output.trim().take(500)
				)
				return null
			}
			val jsonLine = output.lineSequence().lastOrNull { it.startsWith("{") } ?: return null
			mapper.readValue(jsonLine, PlotPayload::class.java)
		} catch (ex: Exception) {
			log.debug("Relion plot backfill failed for {}", reconstructionId, ex)
			null
		}
	}

	private fun jsonQuote(value: String): String =
		mapper.writeValueAsString(value)

	private fun plotsLookEmpty(plots: ReconstructionPlots): Boolean {
		if (plots.defRotHistogram.size > 1) {
			return false
		}
		val firstRow = plots.defRotHistogram.firstOrNull() ?: return true
		return firstRow.size <= 1
	}
}
