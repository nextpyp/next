package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.linux.userprocessor.createDirsIfNeededAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.globListAsOrNull
import edu.duke.bartesaghi.micromon.linux.userprocessor.writerAs
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.use
import java.nio.file.Paths
import kotlin.io.path.div


/**
 * Session-equivalent handoff: when filenames omit SCANORD and/or ANGLE, write
 * `raw/{series}.rawtlt` and/or `raw/{series}.order` so PYP preprocess can load them
 * (see pyp_daemon stream_tilt_angles / stream_tilt_order → raw sidecars).
 */
object MovieTiltSchemeJobs {

	private const val LIST_LIMIT = 100_000

	suspend fun write(job: Job, osUsername: String?, argValues: ArgValues) {

		if (argValues.movieNoFrames == true) {
			return
		}
		if (argValues.movieSource == "mdoc") {
			return
		}

		val pattern = argValues.moviePattern
			?.takeIf { it.isNotBlank() }
			?: return
		if (pattern.contains("SCANORD") && pattern.contains("ANGLE")) {
			return
		}

		val schemeText = argValues.movieTiltScheme
		if (schemeText.isBlank()) {
			return
		}
		val scheme = parseTiltScheme(schemeText)
		if (scheme.isEmpty) {
			return
		}

		val filenames = listDataPathFilenames(osUsername, argValues.dataPath)
		if (filenames.isEmpty()) {
			Backend.log.warn("Tilt scheme sidecars: no movies found under data_path for job ${job.idOrThrow}")
			return
		}

		val sidecars = buildTiltSchemeSidecars(filenames, pattern, scheme)
		if (sidecars.isEmpty()) {
			Backend.log.warn(
				"Tilt scheme sidecars: could not resolve .rawtlt/.order for pattern=$pattern job=${job.idOrThrow}"
			)
			return
		}

		val rawDir = job.dir / "raw"
		rawDir.createDirsIfNeededAs(osUsername)

		for (sidecar in sidecars) {
			val rawtlt = sidecar.rawtlt
			if (rawtlt != null) {
				(rawDir / "${sidecar.series}.rawtlt").writerAs(osUsername).use { writer ->
					for (line in rawtlt) {
						writer.write(line)
						writer.write("\n")
					}
				}
			}
			val order = sidecar.order
			if (order != null) {
				(rawDir / "${sidecar.series}.order").writerAs(osUsername).use { writer ->
					for (line in order) {
						writer.write(line)
						writer.write("\n")
					}
				}
			}
		}

		Backend.log.info(
			"Wrote tilt scheme sidecars for ${sidecars.size} tilt-series under $rawDir (job=${job.idOrThrow})"
		)
	}

	private suspend fun listDataPathFilenames(osUsername: String?, dataPath: String?): List<String> {
		val names = ArrayList<String>()
		for (storedPath in parseDataPathCommaSeparated(dataPath)) {
			val (displayPath, recursive) = parseDisplayDataPath(storedPath)
			val listed = Paths.get(displayPath).globListAsOrNull(osUsername, recursive, LIST_LIMIT)
				?: continue
			names.addAll(listed.names)
		}
		return names
	}
}
