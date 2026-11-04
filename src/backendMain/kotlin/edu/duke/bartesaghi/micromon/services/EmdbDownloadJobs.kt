package edu.duke.bartesaghi.micromon.services

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap


/** In-memory progress for an EMDB download, so the browser can poll instead of waiting on one long response. */
object EmdbDownloadJobs {

	class Job(val id: String, val userId: String) {
		@Volatile var loaded: Double = 0.0
		@Volatile var total: Double? = null
		@Volatile var done: Boolean = false
		@Volatile var path: String? = null
		@Volatile var written: Boolean? = null
		@Volatile var error: String? = null
		@Volatile var cancelled: Boolean = false
		@Volatile var cancelRequested: Boolean = false

		fun event(): MapTransferEvent =
			MapTransferEvent(
				loaded = loaded,
				total = total,
				done = done,
				path = path,
				written = written,
				error = error,
				cancelled = cancelled
			)
	}

	private val jobs = ConcurrentHashMap<String, Job>()

	fun create(userId: String): Job {
		val job = Job(UUID.randomUUID().toString(), userId)
		jobs[job.id] = job
		return job
	}

	fun status(userId: String, id: String): MapTransferEvent? {
		val job = jobs[id] ?: return null
		if (job.userId != userId) {
			return null
		}
		val event = job.event()
		if (job.done) {
			jobs.remove(id)
		}
		return event
	}

	fun cancel(userId: String, id: String) {
		val job = jobs[id] ?: return
		if (job.userId == userId) {
			job.cancelRequested = true
		}
	}
}
