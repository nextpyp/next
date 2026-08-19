package edu.duke.bartesaghi.micromon.nodes


object SingleParticleInitialRefineRelionNodeConfig : NodeConfig {

	const val ID = "sp-initial-refine-relion"

	override val id = ID
	override val configId = "spr_initial_refine_relion"
	override val name = "Relion 3D initial reference"
	override val hasFiles = true
	override val status = NodeConfig.NodeStatus.Preview

	val refinement = NodeConfig.Data("refinement", NodeConfig.Data.Type.Refinement)
	val refinementsIn = NodeConfig.Data("refinements-in", NodeConfig.Data.Type.Refinements)
	val refinements = NodeConfig.Data("refinements", NodeConfig.Data.Type.RelionRefinements)

	override val inputs = listOf(refinement, refinementsIn)
	override val outputs = listOf(refinements)
}
