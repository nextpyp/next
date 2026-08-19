package edu.duke.bartesaghi.micromon.nodes


object TomographyInitialRefineRelionNodeConfig : NodeConfig {

	const val ID = "tomo-initial-refine-relion"

	override val id = ID
	override val configId = "tomo_initial_refine_relion"
	override val name = "Relion 3D initial reference"
	override val hasFiles = true
	override val status = NodeConfig.NodeStatus.Preview

	val movieRefinementsIn = NodeConfig.Data("movie-refinements-in", NodeConfig.Data.Type.MovieRefinements)
	val movieRefinements = NodeConfig.Data("movie-refinements", NodeConfig.Data.Type.RelionMovieRefinements)

	override val inputs = listOf(movieRefinementsIn)
	override val outputs = listOf(movieRefinements)

}
