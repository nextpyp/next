package edu.duke.bartesaghi.micromon.nodes


object NodeConfigs {

	val nodes = listOf(
		SingleParticleRawDataNodeConfig,
		SingleParticleMergeDataNodeConfig,
		SingleParticleMergeParticlesNodeConfig,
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
		SingleParticleClassSelectionNodeConfig,
		SingleParticleHelixInimodel2dNodeConfig,
		SingleParticleInitialRefineRelionNodeConfig,
		SingleParticleRelionRefinementNodeConfig,
		SingleParticleFineRefinementNodeConfig,
		SingleParticleFlexibleRefinementNodeConfig,
		SingleParticlePostprocessingNodeConfig,
		SingleParticleMaskingNodeConfig,
		Tomography3DAVGNodeConfig,
		TomographySvaCenterNodeConfig,
		TomographySvaClassifyNodeConfig,
		TomographySvaRefineNodeConfig,
		TomographySvaMraNodeConfig,
		TomographyClassSelectionNodeConfig,
		TomographyRawDataNodeConfig,
		TomographyMergeDataNodeConfig,
		TomographyMergeParticlesNodeConfig,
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

	/**
	 * Type-only lookup of nodes whose inputs match [data]'s type.
	 * Does **not** apply cross-type bridges or forbidden pairs — prefer
	 * [findCompatibleConsumers] / [isCompatibleConnection] for wiring UI and workflows.
	 */
	fun findNodesUsing(data: NodeConfig.Data): List<Pair<NodeConfig,List<NodeConfig.Data>>> =
		nodes.mapNotNull { nodeConfig ->
			val matchingInputs = nodeConfig.findInputs(data)
			if (matchingInputs.isNotEmpty()) {
				nodeConfig to matchingInputs
			} else {
				null
			}
		}

	/**
	 * Whether [outData] from [outNodeConfig] can feed [inData] on [inNodeConfig].
	 *
	 * Exact type match, plus intentional cross-type bridges, minus forbidden pairs:
	 * - Allowed: Relion refinement → M-core, M-core → M-core
	 * - Forbidden: Relion initial refinement → M-core, M-core → Relion refinement
	 * - Relion refinement (tomo) only after native 3D refinement or Calculate reconstruction
	 *   (or Relion 3D initial reference / another Relion refinement). Not after Sub-tomogram averaging.
	 * - Forbidden: Relion 3D initial reference → Relion 3D initial reference (SPA and tomo)
	 * - Allowed: Relion helical reconstruction only after 2D Classification or Class Selection
	 * - Tomography Class Selection only after legacy Sub-tomogram averaging
	 * - Calculate reconstruction after SVA centering, SVA classification, Class Selection,
	 *   or legacy Sub-tomogram averaging
	 * - Ab-initio / Reference-based only after SVA centering, Class Selection,
	 *   or legacy Sub-tomogram averaging
	 * - New SVA modes follow 0 → 1 → 2 → 3 → 1; no centering → centering
	 * - Classify leaves the SVA cycle via SVA refine or Calculate reconstruction
	 * - Refine / MRA only connect to other new SVA modes
	 * (Mirrored by the M-core and Relion refinement addNode services.)
	 */
	fun isCompatibleConnection(
		outNodeConfig: NodeConfig,
		outData: NodeConfig.Data,
		inNodeConfig: NodeConfig,
		inData: NodeConfig.Data
	): Boolean {
		// Relion refinement only after native 3D refinement / Calculate reconstruction,
		// Relion 3D initial reference, or another Relion refinement.
		// Forbidden: Sub-tomogram averaging → Relion, M-core → Relion, picking → Relion, etc.
		if (inNodeConfig.id == TomographyRelionRefinementNodeConfig.ID) {
			if (outNodeConfig.id != TomographyNewCoarseRefinementNodeConfig.ID
				&& outNodeConfig.id != TomographyReferenceFreeRefinementNodeConfig.ID
				&& outNodeConfig.id != TomographyInitialRefineRelionNodeConfig.ID
				&& outNodeConfig.id != TomographyRelionRefinementNodeConfig.ID
			) {
				return false
			}
		}
		// Forbidden: Relion initial refinement → M-core
		if (outNodeConfig.id == TomographyInitialRefineRelionNodeConfig.ID
			&& inNodeConfig.id == TomographyMcoreRefineNodeConfig.ID
		) {
			return false
		}
		// Forbidden: Relion 3D initial reference → another Relion 3D initial reference
		if (outNodeConfig.id == SingleParticleInitialRefineRelionNodeConfig.ID
			&& inNodeConfig.id == SingleParticleInitialRefineRelionNodeConfig.ID
		) {
			return false
		}
		if (outNodeConfig.id == TomographyInitialRefineRelionNodeConfig.ID
			&& inNodeConfig.id == TomographyInitialRefineRelionNodeConfig.ID
		) {
			return false
		}
		// Relion helical reconstruction only after 2D Classification or Class Selection
		if (inNodeConfig.id == SingleParticleHelixInimodel2dNodeConfig.ID) {
			if (outNodeConfig.id != SingleParticleClass2dRefinementNodeConfig.ID
				&& outNodeConfig.id != SingleParticleClassSelectionNodeConfig.ID
			) {
				return false
			}
		}
		// New SVA cycle: 0 → 1 → 2 → 3 → 1. Legacy keeps current outgoing links.
		// Centering does not chain to another centering.
		if (outNodeConfig.id == TomographySvaCenterNodeConfig.ID
			&& inNodeConfig.id == TomographySvaCenterNodeConfig.ID
		) {
			return false
		}
		if (inNodeConfig.id == TomographySvaCenterNodeConfig.ID) {
			if (outNodeConfig.id == TomographySvaClassifyNodeConfig.ID
				|| outNodeConfig.id == TomographySvaRefineNodeConfig.ID
				|| outNodeConfig.id == TomographySvaMraNodeConfig.ID
			) {
				return false
			}
		}
		if (inNodeConfig.id == TomographySvaClassifyNodeConfig.ID) {
			if (outNodeConfig.id != TomographySvaCenterNodeConfig.ID
				&& outNodeConfig.id != TomographySvaMraNodeConfig.ID
				&& outNodeConfig.id != Tomography3DAVGNodeConfig.ID
			) {
				return false
			}
		}
		if (inNodeConfig.id == TomographySvaRefineNodeConfig.ID) {
			if (outNodeConfig.id != TomographySvaClassifyNodeConfig.ID
				&& outNodeConfig.id != Tomography3DAVGNodeConfig.ID
			) {
				return false
			}
		}
		if (inNodeConfig.id == TomographySvaMraNodeConfig.ID) {
			if (outNodeConfig.id != TomographySvaRefineNodeConfig.ID
				&& outNodeConfig.id != Tomography3DAVGNodeConfig.ID
			) {
				return false
			}
		}
		// Class Selection only after legacy combined SVA (kept for existing projects)
		if (inNodeConfig.id == TomographyClassSelectionNodeConfig.ID) {
			if (outNodeConfig.id != Tomography3DAVGNodeConfig.ID) {
				return false
			}
		}
		// Calculate reconstruction: mode 0, classification, class selection, or legacy
		if (inNodeConfig.id == TomographyReferenceFreeRefinementNodeConfig.ID) {
			if (SvaFamily.isNewMode(outNodeConfig.id)
				&& outNodeConfig.id != TomographySvaCenterNodeConfig.ID
				&& outNodeConfig.id != TomographySvaClassifyNodeConfig.ID
			) {
				return false
			}
		}
		// Ab-initio / Reference-based: mode 0, class selection, or legacy
		if (inNodeConfig.id == TomographyInitialRefinementNodeConfig.ID
			|| inNodeConfig.id == TomographyReferenceBasedRefinementNodeConfig.ID
		) {
			if (SvaFamily.isNewMode(outNodeConfig.id)
				&& outNodeConfig.id != TomographySvaCenterNodeConfig.ID
			) {
				return false
			}
		}
		// Refine / MRA stay in the SVA cycle. Classify can also feed Calculate reconstruction.
		if (SvaFamily.isCycleInternal(outNodeConfig.id)
			&& !SvaFamily.isNewMode(inNodeConfig.id)
		) {
			val classifyToReconstruct = outNodeConfig.id == TomographySvaClassifyNodeConfig.ID
				&& inNodeConfig.id == TomographyReferenceFreeRefinementNodeConfig.ID
			if (!classifyToReconstruct) {
				return false
			}
		}
		if (inData.type == outData.type) {
			return true
		}
		// MiLoPYP (eval) has a single port typed as MiloCoordinates but also feeds MovieRefinement consumers.
		if (outNodeConfig.id == TomographyMiloEvalNodeConfig.ID
			&& outData.id == TomographyMiloEvalNodeConfig.coordinates.id
			&& inData.type == NodeConfig.Data.Type.MovieRefinement
		) {
			return true
		}
		return false
	}

	/** Downstream (config, input) pairs that can consume [outData] from [outNodeConfig]. */
	fun findCompatibleConsumers(
		outNodeConfig: NodeConfig,
		outData: NodeConfig.Data
	): List<Pair<NodeConfig, NodeConfig.Data>> =
		nodes.flatMap { inNodeConfig ->
			inNodeConfig.inputs
				.filter { inData -> isCompatibleConnection(outNodeConfig, outData, inNodeConfig, inData) }
				.map { inData -> inNodeConfig to inData }
		}

	fun findByConfigId(configId: String): NodeConfig? =
		nodes.find { it.configId == configId }
}
