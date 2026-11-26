package edu.duke.bartesaghi.micromon.nodes


object SingleParticleMcoreRefineNodeConfig : NodeConfig {

	const val ID = "sp-mcore-refine"

	override val id = ID
	override val configId = "spr_mcore_refine"
	override val name = "M-core refinement"
	override val hasFiles = true

	/** From Relion refinement or another M-core block (not Relion initial reference / Class3D / CTF refine / Polish). */
	val refinementsIn = NodeConfig.Data("refinements-in", NodeConfig.Data.Type.RelionRefinements)
	/** Same type as the input so M-core can chain to another M-core (not to Relion refinement). */
	val refinements = NodeConfig.Data("refinements", NodeConfig.Data.Type.RelionRefinements)

	override val inputs = listOf(refinementsIn)
	override val outputs = listOf(refinements)

}
