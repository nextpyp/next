package edu.duke.bartesaghi.micromon.nodes


object SingleParticleParticlesEvalNodeConfig : NodeConfig {

	const val ID = "sp-particles-eval"

	override val id = ID
	override val configId = "spr_picking_eval"
	override val name = "Particle picking (eval)"
	override val hasFiles = true

	val model = NodeConfig.Data("model", NodeConfig.Data.Type.SingleParticleParticlesModel)
	val micrographs = NodeConfig.Data("micrographs", NodeConfig.Data.Type.Micrographs)
	val particles = NodeConfig.Data("particles", NodeConfig.Data.Type.Refinement)

	override val inputs = listOf(model, micrographs)
	override val outputs = listOf(particles)
}
