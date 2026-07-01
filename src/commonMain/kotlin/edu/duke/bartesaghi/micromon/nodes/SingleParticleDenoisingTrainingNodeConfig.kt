package edu.duke.bartesaghi.micromon.nodes


object SingleParticleDenoisingTrainingNodeConfig : NodeConfig {

	const val ID = "sp-denoising-train"

	override val id = ID
	override val configId = "spr_denoise_train"
	override val name = "Denoising (train)"
	override val hasFiles = true

	val inMicrographs = NodeConfig.Data("inMicrographs", NodeConfig.Data.Type.Micrographs)
	val model = NodeConfig.Data("model", NodeConfig.Data.Type.SingleParticleDenoisingModel)

	override val inputs = listOf(inMicrographs)
	override val outputs = listOf(model)
}
