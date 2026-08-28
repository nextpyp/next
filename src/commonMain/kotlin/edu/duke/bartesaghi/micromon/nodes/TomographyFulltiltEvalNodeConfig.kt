package edu.duke.bartesaghi.micromon.nodes


object TomographyFulltiltEvalNodeConfig : NodeConfig {

	const val ID = "tomo-fulltilt-eval"

	override val id = ID
	override val configId = "tomo_fulltilt_eval"
	override val name = "Fulltilt (eval)"
	override val status = NodeConfig.NodeStatus.Preview
	override val hasFiles = true

	val particles = NodeConfig.Data("particles", NodeConfig.Data.Type.MovieRefinement)
	val coordinates = NodeConfig.Data("coordinates", NodeConfig.Data.Type.MiloCoordinates)
	val particlesOut = NodeConfig.Data("particles-out", NodeConfig.Data.Type.MovieRefinement)

	override val inputs = listOf(particles, coordinates)
	override val outputs = listOf(particlesOut)
}
