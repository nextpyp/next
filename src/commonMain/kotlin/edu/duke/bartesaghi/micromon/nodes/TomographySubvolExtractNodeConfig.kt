package edu.duke.bartesaghi.micromon.nodes


object TomographySubvolExtractNodeConfig : NodeConfig {

	const val ID = "tomo-subvol-extract"

	override val id = ID
	override val configId = "tomo_subvol_extract"
	override val name = "Sub-volume Extraction"
	override val hasFiles = true

	val movieRefinement = NodeConfig.Data("movie-refinement", NodeConfig.Data.Type.MovieRefinement)
	val movieRefinementOut = NodeConfig.Data("movie-refinement-out", NodeConfig.Data.Type.MovieRefinement)

	override val inputs = listOf(movieRefinement)
	override val outputs = listOf(movieRefinementOut)
}
