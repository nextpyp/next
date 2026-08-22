package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.files.XF
import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.jobs.TomographyDenoisingEvalJob
import edu.duke.bartesaghi.micromon.jobs.TomographyPickingJob
import edu.duke.bartesaghi.micromon.jobs.TomographySegmentationClosedJob
import edu.duke.bartesaghi.micromon.jobs.TomographySegmentationOpenJob
import edu.duke.bartesaghi.micromon.nodes.TomographyDenoisingEvalNodeConfig

private const val MotionFallbackMaxDepth = 8

/**
 * Tilt-series documents on some downstream jobs (e.g. denoising eval, segmentation) may not include XF samples;
 * average motion should come from the upstream job that holds the same [tiltSeriesId] with motion data.
 * Walks the chain (e.g. segmentation closed → picking → preprocessing) when intermediate jobs also omit XF.
 */
fun tiltSeriesMotionXfFallback(
	job: Job,
	tiltSeriesId: String,
	jobCache: MutableMap<String, Job?> = HashMap()
): XF? =
	tiltSeriesMotionXfFallback(job, tiltSeriesId, depth = 0, jobCache)

fun tiltSeriesMotionXfFallbackIfMissing(
	job: Job,
	tiltSeries: TiltSeries,
	jobCache: MutableMap<String, Job?> = HashMap()
): XF? =
	if (tiltSeries.xf.samples.isEmpty()) {
		tiltSeriesMotionXfFallback(job, tiltSeries.tiltSeriesId, jobCache)
	} else {
		null
	}

private fun tiltSeriesMotionXfFallback(
	job: Job,
	tiltSeriesId: String,
	depth: Int,
	jobCache: MutableMap<String, Job?>
): XF? {
	if (depth > MotionFallbackMaxDepth) {
		return null
	}
	val upstreamJobId = when (val j = job) {
		is TomographyDenoisingEvalJob ->
			j.inTomograms?.jobId
				// legacy: addNode stored the tomograms [DataId] under [inModel] by mistake
				?: j.inModel?.takeIf { it.dataId == TomographyDenoisingEvalNodeConfig.tomograms.id }?.jobId
		is TomographySegmentationOpenJob ->
			j.inTomograms?.jobId
		is TomographySegmentationClosedJob ->
			j.inParticles?.jobId
		is TomographyPickingJob ->
			j.inTomograms?.jobId
		else -> null
	} ?: return null
	if (upstreamJobId == job.idOrThrow) {
		return null
	}
	TiltSeries.get(upstreamJobId, tiltSeriesId)?.xf?.takeIf { it.samples.isNotEmpty() }?.let {
		return it
	}
	val upstreamJob = jobCache.getOrPut(upstreamJobId) { Job.fromId(upstreamJobId) }
		?: return null
	return tiltSeriesMotionXfFallback(upstreamJob, tiltSeriesId, depth + 1, jobCache)
}
