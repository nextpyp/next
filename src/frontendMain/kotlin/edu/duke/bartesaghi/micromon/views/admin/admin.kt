package edu.duke.bartesaghi.micromon.views.admin

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.services.AdminInfo
import edu.duke.bartesaghi.micromon.services.RunStatus
import edu.duke.bartesaghi.micromon.services.ServerVal
import edu.duke.bartesaghi.micromon.services.Services
import io.kvision.core.Container
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.html.span


object Admin {

	/**
	 * A client-side cache of the admin info.
	 * Make sure to clear this when logging out or it will become stale
	 */
	val info = ServerVal {
		Services.admin.getInfo()
	}

	/**
	 * The first page load records that no administrator exists yet.
	 * Creating that account does not reload the page, so a cached
	 * "setup required" answer is checked with the server once more.
	 */
	suspend fun infoAfterBootstrap(): AdminInfo {
		val cached = info.get()
		if (!cached.needsBootstrap) {
			return cached
		}
		info.clear()
		return info.get()
	}

	// eagerly populate the admin info
	init {
		AppScope.launch {
			info.get()
		}
	}
}

internal fun Container.adminKv(label: String, value: String) {
	div(classes = setOf("admin-kv-row")) {
		span(label, classes = setOf("label"))
		span(value, classes = setOf("value"))
	}
}

internal fun Container.adminKv(label: String, block: Div.() -> Unit) {
	div(classes = setOf("admin-kv-row")) {
		span(label, classes = setOf("label"))
		div(classes = setOf("value")).apply(block)
	}
}

internal fun Container.adminStatus(status: RunStatus) {
	span(
		status.id.replaceFirstChar { it.uppercase() },
		classes = setOf("admin-status", status.id)
	)
}
