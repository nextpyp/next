package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.services.ProjectData


/** Block views within a project that should show the shared Jobs panel. */
interface HasProjectJobsPanel {
	val project: ProjectData
	val focusJobId: String
}
