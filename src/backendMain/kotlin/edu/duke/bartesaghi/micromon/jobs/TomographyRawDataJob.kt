package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.linux.userprocessor.globCountAsOrNull
import edu.duke.bartesaghi.micromon.linux.userprocessor.globForEachAsOrNull
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.TomographyRawDataNodeConfig
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.projects.RepresentativeImage
import edu.duke.bartesaghi.micromon.projects.RepresentativeImageType
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.waitForExistence
import org.bson.Document
import org.bson.conversions.Bson
import java.nio.file.Paths
import kotlin.time.Duration.Companion.seconds


class TomographyRawDataJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<TomographyRawDataArgs>()

	companion object : JobInfo {

		override val config = TomographyRawDataNodeConfig
		override val dataType = JobInfo.DataType.TiltSeries
		override val dataClass = TomographyRawDataData::class

		override fun fromDoc(doc: Document) = TomographyRawDataJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			fromDoc(doc)
			args.finished = doc.getDocument("finishedArgs")?.let { TomographyRawDataArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { TomographyRawDataArgs.fromDoc(it) }
		}

		private fun TomographyRawDataArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
		}

		private fun TomographyRawDataArgs.Companion.fromDoc(doc: Document) =
			TomographyRawDataArgs(
				doc.getString("values")
			)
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
	}

	override fun isChanged() = args.hasNext()

	override suspend fun data() =
		TomographyRawDataData(
			commonData(),
			args,
			args.map { it.display() },
			diagramImageURL()
		)

	private suspend fun TomographyRawDataArgs.display(): TomographyRawDataDisplay {

		if (JobDataLoadContext.skipFilesystemCounts) {
			return TomographyRawDataDisplay(null)
		}

		val values = values.toArgValues(args())

		val paths = parseDataPathCommaSeparated(values.dataPath)
		if (paths.isEmpty()) {
			return TomographyRawDataDisplay(null)
		}

		val project = this@TomographyRawDataJob.projectOrThrow()
		val movieSource = values.movieSource ?: "pattern"
		val moviePattern = values.moviePattern ?: "TILTSERIES_SCANORD_ANGLE.tif"
		val noFrames = values.movieNoFrames == true

		suspend fun countDataPathFiles(): Pair<Int, Boolean> {
			var total = 0
			var countedAny = false
			for (storedPath in paths) {
				val (displayPath, recursive) = parseDisplayDataPath(storedPath)
				Paths.get(displayPath).globCountAsOrNull(project.osUsername, recursive)?.matched?.let { matched ->
					total += matched
					countedAny = true
				}
			}
			return total to countedAny
		}

		if (!noFrames && movieSource == "mdoc") {
			val mdocs = parseCommaSeparatedAligned(values.dataPathMdoc).filter { it.isNotEmpty() }
			var mdocTotal = 0
			var countedMdocs = false
			for (mdocPath in mdocs) {
				Paths.get(mdocPath).globCountAsOrNull(project.osUsername, recursive = false)?.matched?.let { matched ->
					mdocTotal += matched
					countedMdocs = true
				}
			}
			if (countedMdocs) {
				val (fileTotal, countedFiles) = countDataPathFiles()
				return TomographyRawDataDisplay(
					numTiltSeries = mdocTotal,
					numFiles = fileTotal.takeIf { countedFiles }
				)
			}
		}

		if (!noFrames && movieSource != "mdoc" && moviePattern.isNotBlank()) {
			// walk every file (no cap) but keep only the distinct series IDs, not the file names
			val matcher = movieFilenameMatcher(moviePattern)
			if (matcher != null) {
				val series = HashSet<String>()
				var numMatched = 0
				for (storedPath in paths) {
					val (displayPath, recursive) = parseDisplayDataPath(storedPath)
					Paths.get(displayPath).globForEachAsOrNull(project.osUsername, recursive) { name ->
						matcher(name)?.let { match ->
							numMatched += 1
							match.series?.let { series.add(it) }
						}
					}
				}
				if (series.isNotEmpty()) {
					return TomographyRawDataDisplay(
						numTiltSeries = series.size,
						numFiles = numMatched
					)
				}
			}
		}

		val (total, countedAny) = countDataPathFiles()
		return TomographyRawDataDisplay(
			numTiltSeries = total.takeIf { countedAny },
			numFiles = total.takeIf { countedAny }
		)
	}

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()

		// clear caches
		wwwDir.recreate()

		// build the args for PYP
		val pypArgs = launchArgValues()
		pypArgs.dataMode = "tomo"

		Pyp.gyp.launch(project, runId, pypArgs, "Check gain reference", "pyp_gainref")

		// job was launched, move the args over
		args.run()
		update()
	}

	override fun representativeImage() =
		RepresentativeImage()

	override fun representativeImageUrl(repImage: RepresentativeImage) =
		JobsService.gainCorrectedImageUrl(idOrThrow, ImageSize.Small)

	override suspend fun finished() {

		// actually wait for the image file to show up in the filesystem,
		// since sometimes distributed filesystems (eg NFS) can be slower than pyp->website signals
		GainCorrectedImage.path(this)
			.waitForExistence(15.seconds)
			.orWarn()

		// update the representative image
		Project.representativeImages[userId, projectId, RepresentativeImageType.GainCorrected, idOrThrow] = representativeImage()
	}

	override fun wipeData() {

		// no data to wipe

		// also reset the finished args
		args.unrun()
		update()
	}

	fun diagramImageURL(): String =
		representativeImageUrl(representativeImage())

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}
