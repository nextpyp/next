package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.iconStyled
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.services.RunStatus
import edu.duke.bartesaghi.micromon.services.Services
import io.kvision.html.*
import io.kvision.modal.Modal


/** What the Jobs panel knows about a block's failed latest run. */
data class BlockRunFailure(
	val runId: Int,
	val blockLabel: String?,
	/** The launch error from the live finish message, when the run failed this session. */
	val launchError: String?,
	/** Cluster jobs that failed, or have failed elements, in submission order. */
	val failedJobs: List<ClusterJobRef>,
	/** The run's last cluster job, for a failure no cluster job owns. */
	val lastJob: ClusterJobRef?,
) {

	data class ClusterJobRef(
		val clusterJobId: String,
		val name: String,
		val startedAtMs: Long?,
		val arraySize: Int?,
		val numFailed: Int,
		val status: RunStatus,
	)

	/** Changes when anything the banner shows could change. */
	val key: String get() =
		"$runId|${launchError ?: ""}|" + failedJobs.joinToString(",") { "${it.clusterJobId}:${it.status}:${it.numFailed}" }
}


/**
 * Red banner at the top of a block page when the block's latest run failed: the failing step, the
 * last error line, and a link straight to that job's log (or the launch error).
 *
 * It reads what the Jobs panel already holds, plus the existing cluster-job log service for the error
 * line, and hides as soon as the latest run of the block is no longer a failed one.
 */
class FailedRunBanner(private val jobsMonitor: JobsMonitor) {

	private sealed interface Target {
		data class Log(val job: BlockRunFailure.ClusterJobRef) : Target
		data class LaunchError(val message: String) : Target
	}

	private data class Summary(
		val step: String,
		val line: String?,
		val target: Target?,
	)

	private var elem: Div? = null
	private var jobId: String? = null
	private var shownKey: String? = null
	private var token = 0

	/** Shows the banner for [jobId] in [elem], a slot between the block-page bar and its content. */
	fun attach(elem: Div, jobId: String) {
		this.elem = elem
		this.jobId = jobId
		shownKey = null
		token++
		elem.removeAll()
		elem.visible = false
		refresh()
	}

	fun detach() {
		elem = null
		jobId = null
		shownKey = null
		token++
	}

	/** Call after any Jobs-panel change; cheap when nothing changed. */
	fun refresh() {
		val elem = elem ?: return
		val jobId = jobId ?: return

		val failure = jobsMonitor.latestRunFailure(jobId)
		if (failure == null) {
			if (shownKey != null || elem.visible) {
				shownKey = null
				token++
				elem.removeAll()
				elem.visible = false
			}
			return
		}

		val key = failure.key
		if (key == shownKey) {
			return
		}
		shownKey = key
		val t = ++token

		// each failure's logs are read once per page load, not on every visit to the block
		val cacheKey = "$jobId|$key"
		summaries[cacheKey]?.let {
			render(elem, failure, it, reading = false)
			return
		}

		// show the step at once; the error line follows when the log has been read
		render(elem, failure, Summary(firstStep(failure), null, null), reading = true)
		AppScope.launch {
			val summary = try {
				summarize(failure).also { summary ->
					// a job still writing its log may give a better line later: keep only final ones
					if (failure.failedJobs.none { it.status == RunStatus.Running }) {
						summaries[cacheKey] = summary
					}
				}
			} catch (_: Throwable) {
				Summary(firstStep(failure), null, defaultTarget(failure))
			}
			if (t == token && this@FailedRunBanner.elem === elem) {
				render(elem, failure, summary, reading = false)
			}
		}
	}

	private fun firstStep(failure: BlockRunFailure): String =
		failure.failedJobs.firstOrNull()?.name
			?: failure.lastJob?.name.takeIf { failure.launchError == null }
			?: "Launch"

	private fun defaultTarget(failure: BlockRunFailure): Target? =
		failure.launchError?.let { Target.LaunchError(it) }
			?: (failure.failedJobs.firstOrNull() ?: failure.lastJob)?.let { Target.Log(it) }

	private suspend fun summarize(failure: BlockRunFailure): Summary {

		// a launch refused before any cluster job failed, eg a validation error
		if (failure.failedJobs.isEmpty()) {
			failure.launchError?.let { err ->
				return Summary("Launch", errorLine(err), Target.LaunchError(err))
			}
			val last = failure.lastJob
				?: return Summary("Launch", null, null)
			return Summary(last.name, outputErrorLine(last), Target.Log(last))
		}

		// a refused submission (eg sbatch: "CPU count per node can not be satisfied") is the cause,
		// even when the Launch job failed after it: it is in that job's launch details
		val logs = failure.failedJobs.map { job ->
			job to try {
				Services.clusterJobs.log(job.clusterJobId)
			} catch (_: Throwable) {
				null
			}
		}
		for ((job, log) in logs) {
			log ?: continue
			log.submitFailure?.let { return Summary(job.name, errorLine(it), Target.Log(job)) }
			log.launchResult?.takeIf { !it.success }?.let {
				return Summary(job.name, errorLine(it.out), Target.Log(job))
			}
		}

		failure.launchError?.let { err ->
			return Summary("Launch", errorLine(err), Target.LaunchError(err))
		}

		val (job, log) = logs.first()
		val text = when {
			log == null -> null
			log.arraySize != null -> log.failedArrayIds.firstOrNull()?.let { arrayId ->
				try {
					Services.clusterJobs.arrayLog(job.clusterJobId, arrayId).log
				} catch (_: Throwable) {
					null
				}
			}
			else -> log.log
		}
		return Summary(job.name, text?.let { errorLine(it) }, Target.Log(job))
	}

	private suspend fun outputErrorLine(job: BlockRunFailure.ClusterJobRef): String? =
		try {
			val log = Services.clusterJobs.log(job.clusterJobId)
			(log.submitFailure ?: log.launchResult?.takeIf { !it.success }?.out ?: log.log)
				?.let { errorLine(it) }
		} catch (_: Throwable) {
			null
		}

	private fun render(elem: Div, failure: BlockRunFailure, summary: Summary, reading: Boolean) {
		elem.removeAll()
		elem.visible = true
		elem.iconStyled("fas fa-exclamation-circle", classes = setOf("failed-run-icon"))
		elem.span("Failed in ${summary.step}", classes = setOf("failed-run-step"))
		val line = summary.line
		when {
			line != null -> elem.span(line, classes = setOf("failed-run-line")) {
				title = line
			}
			reading -> elem.span("Reading the log…", classes = setOf("failed-run-line", "failed-run-pending"))
			else -> elem.span("", classes = setOf("failed-run-line"))
		}
		when (val target = summary.target) {
			is Target.Log -> elem.button("View log", icon = "far fa-file-alt", style = ButtonStyle.LINK, classes = setOf("failed-run-link")).apply {
				title = "Open the ${target.job.name} log"
				onClick { event ->
					event.stopPropagation()
					// open on the tab the viewer picks for this job: Launch for a refused
					// submission, Output otherwise, rather than the last tab used elsewhere
					Storage.clusterJobLogTabIndex = null
					jobsMonitor.openClusterJobLog(
						target.job.clusterJobId,
						target.job.name,
						failure.blockLabel,
						target.job.startedAtMs,
					)
				}
			}
			is Target.LaunchError -> elem.button("View error", icon = "far fa-file-alt", style = ButtonStyle.LINK, classes = setOf("failed-run-link")).apply {
				title = "Show the launch error"
				onClick { event ->
					event.stopPropagation()
					val win = Modal(
						caption = "Job launch failed",
						escape = true,
						closeButton = true,
						classes = setOf("dashboard-popup")
					)
					win.div(target.message)
					win.show()
				}
			}
			null -> Unit
		}
	}

	companion object {

		/** Summaries already read, by block id and failure key; kept for the whole page load. */
		private val summaries = HashMap<String, Summary>()

		private val ansi =Regex("\u001B\\[[0-9;]*[A-Za-z]")
		private val exceptionLine = Regex("""^\s*[A-Za-z_][\w.]*(Error|Exception|Exit)\b.*""")
		private val errorWord = Regex("""\b(error|failed|failure|fatal)\b""", RegexOption.IGNORE_CASE)
		private val noise = Regex("""(DeprecationWarning|UserWarning|FutureWarning|\b0 errors?\b)""", RegexOption.IGNORE_CASE)
		private const val maxLength = 300

		/**
		 * The line that says what went wrong: the last Python exception line, else the last line that
		 * mentions an error, else the last line.
		 */
		fun errorLine(text: String): String? {
			val lines = text.lineSequence()
				.map { it.replace(ansi, "").trimEnd() }
				.filter { it.isNotBlank() }
				.toList()
			val line = lines.lastOrNull { exceptionLine.matches(it) && !noise.containsMatchIn(it) }
				?: lines.lastOrNull { errorWord.containsMatchIn(it) && !noise.containsMatchIn(it) }
				?: lines.lastOrNull()
				?: return null
			val trimmed = line.trim()
			return if (trimmed.length > maxLength) trimmed.take(maxLength) + "…" else trimmed
		}
	}
}
