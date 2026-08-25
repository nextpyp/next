package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.jobs.Job
import java.nio.file.Path
import kotlin.io.path.div


class GainCorrectedImage {

	companion object {

		fun path(job: Job): Path =
			job.dir / "gain_corrected.webp"

		/** The frame average before the gain reference was applied. */
		fun frameAveragePath(job: Job): Path =
			job.dir / "frame_average.webp"

		/** The gain reference as stored on disk, before any flip or rotation. */
		fun gainReferencePath(job: Job): Path =
			job.dir / "gain_reference.webp"

		/** Describes which movie and gain reference the previews above were made from. */
		fun gainCheckPath(job: Job): Path =
			job.dir / "gain_check.json"
	}
}
