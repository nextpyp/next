package edu.duke.bartesaghi.micromon.nodes

import edu.duke.bartesaghi.micromon.nodes.NodeConfig.NodeType


object SingleParticleMergeDataNodeConfig : NodeConfig {

	const val ID = "sp-merge"

	override val id = ID
	override val configId = "spr_merge"
	override val name = "Single Particle (from nextPYP)"
	override val hasFiles = true

	val refinement = NodeConfig.Data("refinement", NodeConfig.Data.Type.Refinement)

	override val inputs = emptyList<NodeConfig.Data>()
	override val outputs = listOf(refinement)
	override val type = NodeType.SingleParticleRawData
}
