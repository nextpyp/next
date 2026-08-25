package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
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
	private val mountedNode: Node? = null,
) {
	/**
	 * This block's node in the project diagram, once there is one.
	 *
	 * Looked up on each read rather than kept from when the content was mounted: the block page
	 * builds its content while the diagram behind it is still loading, so a node captured then is
	 * usually missing. A view that saves without one still reaches the server, but leaves the node
	 * holding the args it was built with, and everything reading the node afterwards - the
	 * parameters form, the block's state - goes on showing values the server has moved past.
	 */
	val node: Node? get() =
		mountedNode
			?: BlockArgsForm.currentNode?.takeIf { it.jobId == job.jobId }

	val bar: Div get() = layout.bar
	val barRight: Div get() = layout.barRight
	val content: Div get() = layout.content
}
