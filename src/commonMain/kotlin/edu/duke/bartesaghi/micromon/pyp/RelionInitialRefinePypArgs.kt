package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.nodes.SingleParticleInitialRefineRelionNodeConfig


object RelionInitialRefinePypArgs {

	const val BLOCK_ID = "spr_initial_refine_relion"

	init {
		check(BLOCK_ID == SingleParticleInitialRefineRelionNodeConfig.configId)
	}

	val block = Block(
		blockId = BLOCK_ID,
		name = "Relion initial refinement",
		description = "De novo 3D model generation from selected 2D classes",
		groupIds = listOf(
			"relion_refine_general",
			"relion_refine_init",
			"relion_refine_orientations",
			"relion_refine_corrections",
			"relion_refine_stochastic_grad_desc",
			"relion_refine_computation",
			"relion_refine_expert",
			"slurm"
		)
	)

	fun mergeInto(base: Args): Args {
		if (base.block(BLOCK_ID) != null) {
			return base
		}
		return Args(
			blocks = base.blocks + block,
			groups = base.groups,
			args = base.args
		)
	}
}
