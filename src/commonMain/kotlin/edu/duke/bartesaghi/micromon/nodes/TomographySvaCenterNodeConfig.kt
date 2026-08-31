package edu.duke.bartesaghi.micromon.nodes


object TomographySvaCenterNodeConfig : NodeConfig {

	const val ID = SvaFamily.CENTER_ID

	override val id = ID
	override val configId = "tomo_sva_center"
	override val name = "STA centering"
	override val hasFiles = true

	val movieRefinement = NodeConfig.Data("movie-refinement", NodeConfig.Data.Type.MovieRefinement)
	val movieRefinementOut = NodeConfig.Data("movie-refinements-out", NodeConfig.Data.Type.MovieRefinement)

	override val inputs = listOf(movieRefinement)
	override val outputs = listOf(movieRefinementOut)
}
