package edu.duke.bartesaghi.micromon.nodes


object TomographyRelionClass3dNodeConfig : NodeConfig {

	const val ID = "tomo-relion-class3d"

	override val id = ID
	override val configId = "tomo_relion_class3d"
	override val name = "Relion 3D classification"
	override val hasFiles = true
	override val status = NodeConfig.NodeStatus.Preview

	/** Native nextPYP 3D refinement, Calculate reconstruction, or Particle Stack Extraction (not Sub-tomogram averaging). */
	val movieRefinement = NodeConfig.Data("movie-refinement", NodeConfig.Data.Type.MovieRefinements)
	val movieRefinementsIn = NodeConfig.Data("movie-refinements-in", NodeConfig.Data.Type.RelionMovieRefinements)
	val movieRefinements = NodeConfig.Data("movie-refinements", NodeConfig.Data.Type.RelionMovieRefinements)

	override val inputs = listOf(movieRefinement, movieRefinementsIn)
	override val outputs = listOf(movieRefinements)
}
