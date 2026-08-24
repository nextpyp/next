package edu.duke.bartesaghi.micromon.nodes

import edu.duke.bartesaghi.micromon.nodes.NodeConfig.NodeType


object TomographyMergeDataNodeConfig : NodeConfig {

	const val ID = "tomo-merge"

	override val id = ID
	override val configId = "tomo_merge"
	override val name = "Tomography (from nextPYP)"
	override val hasFiles = true

	val movieRefinement = NodeConfig.Data("movie-refinement", NodeConfig.Data.Type.MovieRefinement)
	val tomograms = NodeConfig.Data("tomograms", NodeConfig.Data.Type.Tomograms)

	override val inputs = emptyList<NodeConfig.Data>()
	override val outputs = listOf(movieRefinement, tomograms)
	override val type = NodeType.TomographyRawData
}
