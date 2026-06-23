package edu.duke.bartesaghi.micromon.nodes


object SingleParticlePrismPypNodeConfig : NodeConfig {

	const val ID = "sp-prismpyp"

	override val id = ID
	override val configId = "spr_prismpyp"
	override val name = "prismPYP"
	override val hasFiles = true
	override val status = NodeConfig.NodeStatus.Preview

	val inMicrographs = NodeConfig.Data("inMicrographs", NodeConfig.Data.Type.Micrographs)
	val outMicrographs = NodeConfig.Data("outMicrographs", NodeConfig.Data.Type.Micrographs)

	override val inputs = listOf(inMicrographs)
	override val outputs = listOf(outMicrographs)
}
