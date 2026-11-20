package edu.duke.bartesaghi.micromon.nodes

import edu.duke.bartesaghi.micromon.nodes.NodeConfig.NodeType


object TomographyMergeParticlesNodeConfig : NodeConfig {

	const val ID = "tomo-merge-particles"

	override val id = ID
	override val configId = "tomo_merge_particles"
	override val name = "Tomography (particles from nextPYP)"
	override val hasFiles = true

	val movieRefinement = NodeConfig.Data("movie-refinement", NodeConfig.Data.Type.MovieRefinement)

	override val inputs = emptyList<NodeConfig.Data>()
	override val outputs = listOf(movieRefinement)
	override val type = NodeType.TomographyRawData

	/**
	 * Blocks that produce particles, so are eligible as import sources.
	 *
	 * Shared by the job and the service, which both need to reject anything else.
	 */
	val validSourceNodeIds = setOf(
		TomographyPickingNodeConfig.ID,
		TomographyParticlesEvalNodeConfig.ID,
		TomographyPickingOpenNodeConfig.ID,
		TomographyPickingClosedNodeConfig.ID,
		TomographyMiloEvalNodeConfig.ID,
		TomographyEasymodeEvalNodeConfig.ID,
		TomographyPreprocessingNodeConfig.ID,
		ID
	)
}
