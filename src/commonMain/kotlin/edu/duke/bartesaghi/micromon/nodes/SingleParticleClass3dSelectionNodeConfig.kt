package edu.duke.bartesaghi.micromon.nodes


object SingleParticleClass3dSelectionNodeConfig : NodeConfig {

	const val ID = "sp-class3d-selection"

	override val id = ID
	override val configId = "spr_class3d_select"
	override val name = "3D Class Selection"
	override val hasFiles = true

	val refinementsIn = NodeConfig.Data("refinements-in", NodeConfig.Data.Type.RelionRefinements)
	val refinements = NodeConfig.Data("refinements", NodeConfig.Data.Type.RelionRefinements)

	override val inputs = listOf(refinementsIn)
	override val outputs = listOf(refinements)
}
