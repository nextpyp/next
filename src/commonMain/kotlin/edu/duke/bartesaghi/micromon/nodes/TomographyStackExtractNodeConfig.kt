package edu.duke.bartesaghi.micromon.nodes


object TomographyStackExtractNodeConfig : NodeConfig {

	const val ID = "tomo-stack-extract"

	override val id = ID
	override val configId = "tomo_stack_extract"
	override val name = "Particle Stack Extraction"
	override val hasFiles = true

	val movieRefinement = NodeConfig.Data("movie-refinement", NodeConfig.Data.Type.MovieRefinement)
	val movieRefinementsIn = NodeConfig.Data("movie-refinements-in", NodeConfig.Data.Type.MovieRefinements)
	val movieRefinementsClassesIn = NodeConfig.Data("movie-refinements-classes-in", NodeConfig.Data.Type.MovieRefinementsClasses)
	val movieRefinementOut = NodeConfig.Data("movie-refinement-out", NodeConfig.Data.Type.MovieRefinement)

	override val inputs = listOf(movieRefinement, movieRefinementsIn, movieRefinementsClassesIn)
	override val outputs = listOf(movieRefinementOut)
}
