package edu.duke.bartesaghi.micromon.nodes


object TomographyClassSelectionNodeConfig : NodeConfig {

	const val ID = "tomo-class-selection"

	override val id = ID
	override val configId = "tomo_class_select"
	override val name = "Class Selection"
	override val hasFiles = true
	override val status = NodeConfig.NodeStatus.Legacy

	val movieRefinementIn = NodeConfig.Data("movie-refinement-in", NodeConfig.Data.Type.MovieRefinement)
	val movieRefinement = NodeConfig.Data("movie-refinement", NodeConfig.Data.Type.MovieRefinement)

	override val inputs = listOf(movieRefinementIn)
	override val outputs = listOf(movieRefinement)
}
