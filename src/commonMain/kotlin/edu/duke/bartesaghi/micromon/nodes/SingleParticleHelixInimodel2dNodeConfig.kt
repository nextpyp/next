package edu.duke.bartesaghi.micromon.nodes


object SingleParticleHelixInimodel2dNodeConfig : NodeConfig {

	const val ID = "sp-helix-inimodel2d"

	override val id = ID
	override val configId = "spr_helix_inimodel2d"
	override val name = "Relion helical reconstruction"
	override val hasFiles = true
	override val status = NodeConfig.NodeStatus.Preview

	val refinementsIn = NodeConfig.Data("refinements-in", NodeConfig.Data.Type.Refinements)
	val refinements = NodeConfig.Data("refinements", NodeConfig.Data.Type.RelionRefinements)

	override val inputs = listOf(refinementsIn)
	override val outputs = listOf(refinements)
}
