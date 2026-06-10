package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.ProjectData
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.html.Div


/** Regions and services available while mounting a block's data view. */
class BlockContentContext(
	val viewport: Viewport,
	val layout: ProjectJobsLayout,
	val project: ProjectData,
	val job: JobData,
	val node: Node? = null,
) {
	val bar: Div get() = layout.bar
	val barRight: Div get() = layout.barRight
	val content: Div get() = layout.content
}
