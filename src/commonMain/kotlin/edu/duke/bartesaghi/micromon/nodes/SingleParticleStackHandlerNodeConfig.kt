package edu.duke.bartesaghi.micromon.nodes


object SingleParticleStackHandlerNodeConfig : NodeConfig {

	const val ID = "sp-stack-handler"

	override val id = ID
	override val configId = "spr_tomo_stack_handler"
	override val name = "Stack operations"
	override val hasFiles = true

	val refinements = NodeConfig.Data("refinements", NodeConfig.Data.Type.Refinements)
	val movieRefinements = NodeConfig.Data("movie-refinementsIn", NodeConfig.Data.Type.MovieRefinements)
	val movieRefinementsClasses = NodeConfig.Data("movie-refinementsClassesIn", NodeConfig.Data.Type.MovieRefinementsClasses)
	val movieRefinementsOut = NodeConfig.Data("movie-refinementsOut", NodeConfig.Data.Type.MovieFrameAfterRefinements)
	val frameRefinements = NodeConfig.Data("movie-refinements", NodeConfig.Data.Type.MovieFrameRefinements)
	val refinementsOut = NodeConfig.Data("refinements-out", NodeConfig.Data.Type.Refinements)

	override val inputs = listOf(refinements, movieRefinements, movieRefinementsClasses, frameRefinements, movieRefinementsOut)
	override val outputs = listOf(refinementsOut)
}
