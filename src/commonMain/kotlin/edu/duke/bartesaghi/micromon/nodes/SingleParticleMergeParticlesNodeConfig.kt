package edu.duke.bartesaghi.micromon.nodes

import edu.duke.bartesaghi.micromon.nodes.NodeConfig.NodeType


object SingleParticleMergeParticlesNodeConfig : NodeConfig {

	const val ID = "sp-merge-particles"

	override val id = ID
	override val configId = "spr_merge_particles"
	override val name = "Single Particle (particles from nextPYP)"
	override val hasFiles = true

	val refinement = NodeConfig.Data("refinement", NodeConfig.Data.Type.Refinement)

	override val inputs = emptyList<NodeConfig.Data>()
	override val outputs = listOf(refinement)
	override val type = NodeType.SingleParticleRawData

	/**
	 * Blocks that produce particles, so are eligible as import sources.
	 *
	 * Shared by the job and the service, which both need to reject anything else.
	 */
	val validSourceNodeIds = setOf(
		SingleParticlePickingNodeConfig.ID,
		SingleParticleParticlesEvalNodeConfig.ID,
		SingleParticlePreprocessingNodeConfig.ID,
		ID
	)
}
