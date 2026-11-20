package edu.duke.bartesaghi.micromon.nodes


object TomographyEasymodeEvalNodeConfig : NodeConfig {

	const val ID = "tomo-easymode-eval"

	override val id = ID
	override val configId = "tomo_easymode_eval"
	override val name = "Particle picking (easymode)"
	override val hasFiles = true

	val tomograms = NodeConfig.Data("tomograms", NodeConfig.Data.Type.Tomograms)
	val particlesOut = NodeConfig.Data("particles-out", NodeConfig.Data.Type.MovieRefinement)

	override val inputs = listOf(tomograms)
	override val outputs = listOf(particlesOut)
}
