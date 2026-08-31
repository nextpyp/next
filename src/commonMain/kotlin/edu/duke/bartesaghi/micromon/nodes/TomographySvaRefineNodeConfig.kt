package edu.duke.bartesaghi.micromon.nodes


object TomographySvaRefineNodeConfig : NodeConfig {

	const val ID = SvaFamily.REFINE_ID

	override val id = ID
	override val configId = "tomo_sva_align"
	override val name = "STA refinement"
	override val hasFiles = true

	val movieRefinement = NodeConfig.Data("movie-refinement", NodeConfig.Data.Type.MovieRefinement)
	val movieRefinementOut = NodeConfig.Data("movie-refinements-out", NodeConfig.Data.Type.MovieRefinement)

	override val inputs = listOf(movieRefinement)
	override val outputs = listOf(movieRefinementOut)
}
