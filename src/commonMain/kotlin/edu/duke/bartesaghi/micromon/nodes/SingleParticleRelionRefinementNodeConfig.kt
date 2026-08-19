package edu.duke.bartesaghi.micromon.nodes


object SingleParticleRelionRefinementNodeConfig : NodeConfig {

	const val ID = "sp-relion-refinement"

	override val id = ID
	override val configId = "spr_relion_refine"
	override val name = "Relion refinement"
	override val hasFiles = true
	override val status = NodeConfig.NodeStatus.Preview

	val refinement = NodeConfig.Data("refinement", NodeConfig.Data.Type.Refinement)
	val refinementsIn = NodeConfig.Data("refinements-in", NodeConfig.Data.Type.RelionRefinements)
	val refinements = NodeConfig.Data("refinements", NodeConfig.Data.Type.RelionRefinements)

	override val inputs = listOf(refinement, refinementsIn)
	override val outputs = listOf(refinements)
}
