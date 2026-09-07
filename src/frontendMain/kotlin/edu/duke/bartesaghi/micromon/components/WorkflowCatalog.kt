package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.nodes.WorkflowData
import edu.duke.bartesaghi.micromon.services.Services
import kotlinx.coroutines.CompletableDeferred


/** Shared list of system / owned / shared workflow templates for import and attach menus. */
object WorkflowCatalog {

	private var cached: List<WorkflowData>? = null
	private var inflight: CompletableDeferred<List<WorkflowData>>? = null

	fun peek(): List<WorkflowData>? =
		cached

	fun invalidate() {
		cached = null
		inflight = null
	}

	fun prefetch() {
		AppScope.launch {
			runCatching { get() }
		}
	}

	suspend fun get(): List<WorkflowData> {
		cached?.let { return it }
		inflight?.let { return it.await() }
		val deferred = CompletableDeferred<List<WorkflowData>>()
		inflight = deferred
		try {
			val list = Services.projects.workflows()
			cached = list
			deferred.complete(list)
			return list
		} catch (t: Throwable) {
			deferred.completeExceptionally(t)
			throw t
		} finally {
			if (inflight === deferred) {
				inflight = null
			}
		}
	}
}
