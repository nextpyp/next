package edu.duke.bartesaghi.micromon.nodes


object SingleParticleRelionPolishNodeConfig : NodeConfig {

	const val ID = "sp-relion-polish"

	override val id = ID
	override val configId = "spr_relion_polish"
	override val name = "Relion Bayesian polishing"
	override val hasFiles = true
	override val status = NodeConfig.NodeStatus.Preview

	val refinementsIn = NodeConfig.Data("refinements-in", NodeConfig.Data.Type.RelionRefinements)
	val refinements = NodeConfig.Data("refinements", NodeConfig.Data.Type.RelionRefinements)

	override val inputs = listOf(refinementsIn)
	override val outputs = listOf(refinements)
}
