package edu.duke.bartesaghi.micromon.nodes


object TomographyMcoreRefineNodeConfig : NodeConfig {

	const val ID = "tomo-mcore-refine"

	override val id = ID
	override val configId = "tomo_mcore_refine"
	override val name = "M-core refinement"
	override val hasFiles = true
	override val status = NodeConfig.NodeStatus.Preview

	/** From Relion refinement or another M-core block (not Relion initial refinement). */
	val movieRefinementsIn = NodeConfig.Data("movie-refinements-in", NodeConfig.Data.Type.RelionMovieRefinements)
	/** Same type as the input so M-core can chain to another M-core (not to Relion refinement). */
	val movieRefinements = NodeConfig.Data("movie-refinements", NodeConfig.Data.Type.RelionMovieRefinements)

	override val inputs = listOf(movieRefinementsIn)
	override val outputs = listOf(movieRefinements)

}
