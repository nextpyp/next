package edu.duke.bartesaghi.micromon.views.admin

import edu.duke.bartesaghi.micromon.components.SlurmQueuePanel
import io.kvision.core.Container


class AdminSlurmTab(val elem: Container) {

	init {
		elem.addCssClass("admin-slurm")
		elem.addCssClass("slurm-queue-host")
		elem.add(SlurmQueuePanel(admin = true))
	}
}
