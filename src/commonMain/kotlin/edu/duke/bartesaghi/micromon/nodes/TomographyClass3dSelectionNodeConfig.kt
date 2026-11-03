package edu.duke.bartesaghi.micromon.nodes


object TomographyClass3dSelectionNodeConfig : NodeConfig {

	const val ID = "tomo-class3d-selection"

	override val id = ID
	override val configId = "tomo_class3d_select"
	override val name = "3D Class Selection"
	override val hasFiles = true

	val movieRefinementsIn = NodeConfig.Data("movie-refinements-in", NodeConfig.Data.Type.RelionMovieRefinements)
	val movieRefinements = NodeConfig.Data("movie-refinements", NodeConfig.Data.Type.RelionMovieRefinements)

	override val inputs = listOf(movieRefinementsIn)
	override val outputs = listOf(movieRefinements)
}
