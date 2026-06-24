package edu.duke.bartesaghi.micromon.nodes


object SingleParticleParticlesTrainNodeConfig : NodeConfig {

	const val ID = "sp-particles-train"

	override val id = ID
	override val configId = "spr_picking_train"
	override val name = "Particle picking (train)"
	override val hasFiles = true

	val particles = NodeConfig.Data("particles", NodeConfig.Data.Type.Refinement)
	val model = NodeConfig.Data("model", NodeConfig.Data.Type.SingleParticleParticlesModel)

	override val inputs = listOf(particles)
	override val outputs = listOf(model)
}
