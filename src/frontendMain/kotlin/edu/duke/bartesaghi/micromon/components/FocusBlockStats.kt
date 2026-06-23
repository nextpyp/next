package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.services.JobData


/** Live updates for micrograph stats shown in the focused block view bar. */
object FocusBlockStats {

	private var jobId: String? = null
	private var handler: ((JobData) -> Unit)? = null

	fun register(jobId: String, handler: (JobData) -> Unit) {
		this.jobId = jobId
		this.handler = handler
	}

	fun unregister(jobId: String) {
		if (this.jobId == jobId) {
			this.jobId = null
			this.handler = null
		}
	}

	fun notify(job: JobData) {
		if (job.jobId == jobId) {
			handler?.invoke(job)
		}
	}
}
