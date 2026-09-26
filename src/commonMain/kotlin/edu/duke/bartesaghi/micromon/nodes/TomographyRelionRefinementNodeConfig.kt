package edu.duke.bartesaghi.micromon.nodes


object TomographyRelionRefinementNodeConfig : NodeConfig {

	const val ID = "tomo-relion-refinement"

	override val id = ID
	override val configId = "tomo_relion_refine"
	override val name = "Relion refinement"
	override val hasFiles = true

	/** Native nextPYP 3D refinement, Calculate reconstruction, or Particle Stack Extraction (not Sub-tomogram averaging). */
	val movieRefinement = NodeConfig.Data("movie-refinement", NodeConfig.Data.Type.MovieRefinements)
	val movieRefinementsIn = NodeConfig.Data("movie-refinements-in", NodeConfig.Data.Type.RelionMovieRefinements)
	val movieRefinements = NodeConfig.Data("movie-refinements", NodeConfig.Data.Type.RelionMovieRefinements)

	override val inputs = listOf(movieRefinement, movieRefinementsIn)
	override val outputs = listOf(movieRefinements)

}
