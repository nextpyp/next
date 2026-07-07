package edu.duke.bartesaghi.micromon.nodes


object NodeConfigs {

	val nodes = listOf(
		SingleParticleRawDataNodeConfig,
		SingleParticleMergeDataNodeConfig,
		SingleParticleRelionDataNodeConfig,
		SingleParticleImportDataNodeConfig,
		SingleParticleSessionDataNodeConfig,
		SingleParticlePreprocessingNodeConfig,
		SingleParticlePurePreprocessingNodeConfig,
		SingleParticleDenoisingNodeConfig,
		SingleParticleDenoisingTrainingNodeConfig,
		SingleParticleDenoisingEvalNodeConfig,
		SingleParticleSegmentationNodeConfig,
		SingleParticlePrismPypNodeConfig,
		SingleParticlePickingNodeConfig,
		SingleParticleParticlesTrainNodeConfig,
		SingleParticleParticlesEvalNodeConfig,
		SingleParticleDrgnNodeConfig,
		SingleParticleCoarseRefinementNodeConfig,
		SingleParticleClass2dRefinementNodeConfig,
		SingleParticleFineRefinementNodeConfig,
		SingleParticleFlexibleRefinementNodeConfig,
		SingleParticlePostprocessingNodeConfig,
		SingleParticleMaskingNodeConfig,
		Tomography3DAVGNodeConfig,
		TomographyRawDataNodeConfig,
		TomographyMergeDataNodeConfig,
		TomographyRelionDataNodeConfig,
		TomographyImportDataNodeConfig,
		TomographyImportDataPureNodeConfig,
		TomographySessionDataNodeConfig,
		TomographyPreprocessingNodeConfig,
		TomographyPurePreprocessingNodeConfig,
		TomographyWarpPreprocessingNodeConfig,
		TomographyRelionRefinementNodeConfig,
		TomographyInitialRefineRelionNodeConfig,
		TomographyMcoreRefineNodeConfig,
		TomographyDenoisingTrainingNodeConfig,
		TomographyDenoisingEvalNodeConfig,
		TomographyPickingNodeConfig,
		TomographySegmentationOpenNodeConfig,
		TomographySegmentationClosedNodeConfig,
		TomographyPickingOpenNodeConfig,
		TomographyPickingClosedNodeConfig,
		TomographyMiloTrainNodeConfig,
		TomographyMiloEvalNodeConfig,
		TomographyParticlesTrainNodeConfig,
		TomographyParticlesEvalNodeConfig,
		TomographyFulltiltEvalNodeConfig,
		TomographyDrgnTrainNodeConfig,
		TomographyDrgnEvalNodeConfig,
		TomographyDrgnEvalVolsNodeConfig,
		TomographyDrgnFilteringNodeConfig,
		TomographyInitialRefinementNodeConfig,
		TomographyReferenceFreeRefinementNodeConfig,
		TomographyReferenceBasedRefinementNodeConfig,
		TomographyNewCoarseRefinementNodeConfig,
		TomographyNewCoarseClassificationNodeConfig,
		TomographyCoarseRefinementNodeConfig,
		TomographyFineRefinementNodeConfig,
		TomographyMovieCleaningNodeConfig,
		TomographyFlexibleRefinementNodeConfig,
		TomographyAfterFlexibleRefinementNodeConfig
	).apply {

		// make sure all the node IDs are unique
		val ids = HashSet<String>()
		val duplicatedIds = this.map { it.id }
			.filter { !ids.add(it) }
			.toSet()
		if (duplicatedIds.isNotEmpty()) {
			throw Error("Node IDs should be unique! Duplicated ids: $duplicatedIds")
		}
	}

	private val nodesLookup = nodes.associateBy { it.id }

	operator fun get(id: String): NodeConfig? =
		nodesLookup[id]

	fun findNodesUsing(data: NodeConfig.Data): List<Pair<NodeConfig,List<NodeConfig.Data>>> =
		nodes.mapNotNull { nodeConfig ->
			val matchingInputs = nodeConfig.findInputs(data)
			if (matchingInputs.isNotEmpty()) {
				nodeConfig to matchingInputs
			} else {
				null
			}
		}

	fun findByConfigId(configId: String): NodeConfig? =
		nodes.find { it.configId == configId }
}
