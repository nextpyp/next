package edu.duke.bartesaghi.micromon.views.admin

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.services.AdminInfo
import edu.duke.bartesaghi.micromon.services.ServerVal
import edu.duke.bartesaghi.micromon.services.Services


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
