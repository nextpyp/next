package edu.duke.bartesaghi.micromon.nodes


object SingleParticleRelionClass3dNodeConfig : NodeConfig {

	const val ID = "sp-relion-class3d"

	override val id = ID
	override val configId = "spr_relion_class3d"
	override val name = "Relion 3D classification"
	override val hasFiles = true
	override val status = NodeConfig.NodeStatus.Preview

	val refinement = NodeConfig.Data("refinement", NodeConfig.Data.Type.Refinement)
	val refinementsIn = NodeConfig.Data("refinements-in", NodeConfig.Data.Type.RelionRefinements)
	val refinements = NodeConfig.Data("refinements", NodeConfig.Data.Type.RelionRefinements)

	override val inputs = listOf(refinement, refinementsIn)
	override val outputs = listOf(refinements)
}
