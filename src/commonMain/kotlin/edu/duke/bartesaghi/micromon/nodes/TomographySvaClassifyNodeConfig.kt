package edu.duke.bartesaghi.micromon.nodes


object TomographySvaClassifyNodeConfig : NodeConfig {

	const val ID = SvaFamily.CLASSIFY_ID

	override val id = ID
	override val configId = "tomo_sva_classify"
	override val name = "STA classification"
	override val hasFiles = true

	val movieRefinement = NodeConfig.Data("movie-refinement", NodeConfig.Data.Type.MovieRefinement)
	val movieRefinementOut = NodeConfig.Data("movie-refinements-out", NodeConfig.Data.Type.MovieRefinement)

	override val inputs = listOf(movieRefinement)
	override val outputs = listOf(movieRefinementOut)
}
