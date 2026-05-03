package edu.duke.bartesaghi.micromon.components.refinement

import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.views.IntegratedRefinementView
import edu.duke.bartesaghi.micromon.views.RegisterableTab
import edu.duke.bartesaghi.micromon.views.TabRegistrar


/**
 * Reconstruction projections / downloads for masking jobs, backed by filenames with a `_mask` target
 * (e.g. `{fragment}_mask_map.webp`, `{fragment}_mask_crop.mrc`).
 */
class MaskMapTab(
	job: JobData,
	state: IntegratedRefinementView.State,
	show_fsc: Boolean = false
) : MapTab(job, state, show_fsc, maskTargets = true) {

	companion object : RegisterableTab {

		const val pathFragment = "map_mask"

		override fun registerRoutes(register: TabRegistrar) {
			register(pathFragment) {
				null
			}
		}
	}

	override fun path() =
		pathFragment
}
