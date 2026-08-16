package edu.duke.bartesaghi.micromon.nodes


object SingleParticleClassSelectionNodeConfig : NodeConfig {

	const val ID = "sp-class-selection"

	override val id = ID
	override val configId = "spr_class_select"
	override val name = "Class Selection"
	override val hasFiles = true

	val refinementsIn = NodeConfig.Data("refinements-in", NodeConfig.Data.Type.Refinements)
	val refinements = NodeConfig.Data("refinements", NodeConfig.Data.Type.Refinements)

	override val inputs = listOf(refinementsIn)
	override val outputs = listOf(refinements)
}
