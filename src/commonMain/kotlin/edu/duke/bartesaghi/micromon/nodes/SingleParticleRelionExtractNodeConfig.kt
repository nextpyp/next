package edu.duke.bartesaghi.micromon.nodes


object SingleParticleRelionExtractNodeConfig : NodeConfig {

	const val ID = "sp-relion-extract"

	override val id = ID
	override val configId = "spr_relion_extract"
	override val name = "Particle Extraction"
	override val hasFiles = true

	val refinement = NodeConfig.Data("refinement", NodeConfig.Data.Type.Refinement)
	val refinementsIn = NodeConfig.Data("refinements-in", NodeConfig.Data.Type.Refinements)
	val refinements = NodeConfig.Data("refinements", NodeConfig.Data.Type.Refinements)

	override val inputs = listOf(refinement, refinementsIn)
	override val outputs = listOf(refinements)
}
