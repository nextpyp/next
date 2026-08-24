package edu.duke.bartesaghi.micromon.nodes

import edu.duke.bartesaghi.micromon.nodes.NodeConfig.NodeType


object SingleParticleSessionDataNodeConfig : NodeConfig {

	const val ID = "sp-session"

	override val id = ID
	override val configId = "spr_session"
	override val name = "Single Particle (from Session)"
	override val hasFiles = true
	override val status = NodeConfig.NodeStatus.Legacy
	override val type = NodeType.SingleParticleRawData

	val refinement = NodeConfig.Data("refinement", NodeConfig.Data.Type.Refinement)
	val micrographs = NodeConfig.Data("micrographs", NodeConfig.Data.Type.Micrographs)

	override val inputs = emptyList<NodeConfig.Data>()
	override val outputs = listOf(refinement, micrographs)
}
