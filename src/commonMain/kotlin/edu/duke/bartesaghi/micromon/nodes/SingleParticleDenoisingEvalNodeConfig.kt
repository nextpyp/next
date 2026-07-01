package edu.duke.bartesaghi.micromon.nodes


object SingleParticleDenoisingEvalNodeConfig : NodeConfig {

	const val ID = "sp-denoising-eval"

	override val id = ID
	override val configId = "spr_denoise_eval"
	override val name = "Denoising (eval)"
	override val hasFiles = true

	val inModel = NodeConfig.Data("model", NodeConfig.Data.Type.SingleParticleDenoisingModel)
	val inMicrographs = NodeConfig.Data("inMicrographs", NodeConfig.Data.Type.Micrographs)
	val outMicrographs = NodeConfig.Data("outMicrographs", NodeConfig.Data.Type.Micrographs)

	override val inputs = listOf(inModel, inMicrographs)
	override val outputs = listOf(outMicrographs)
}
