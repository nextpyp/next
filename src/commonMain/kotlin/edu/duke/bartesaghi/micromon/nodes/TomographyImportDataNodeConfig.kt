package edu.duke.bartesaghi.micromon.nodes

import edu.duke.bartesaghi.micromon.nodes.NodeConfig.NodeType


object TomographyImportDataNodeConfig : NodeConfig {

	const val ID = "tomo-import"

	override val id = ID
	override val configId = "tomo_import"
	override val name = "Tomography (from legacy Project)"
	override val hasFiles = true
	override val status = NodeConfig.NodeStatus.Legacy
	override val type = NodeType.TomographyRawData

	val movieRefinement = NodeConfig.Data("movie-refinement", NodeConfig.Data.Type.MovieRefinement)
	val tomograms = NodeConfig.Data("tomograms", NodeConfig.Data.Type.Tomograms)

	override val inputs = emptyList<NodeConfig.Data>()
	override val outputs = listOf(movieRefinement, tomograms)
}
