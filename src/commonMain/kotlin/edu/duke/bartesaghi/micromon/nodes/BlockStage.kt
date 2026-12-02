package edu.duke.bartesaghi.micromon.nodes


/**
 * Coarse pipeline stage for grouping blocks in add-downstream menus.
 *
 * Keep this taxonomy small: one stage per block id.
 */
enum class BlockStage(val displayName: String) {
	Import("Import"),
	Preprocess("Preprocess"),
	Particles("Particles"),
	Classify("Classify"),
	Refine("Refine"),
	Analyze("Analyze");

	companion object {

		/** Pipeline order for menu grouping and legends. */
		val inOrder: List<BlockStage> = listOf(
			Import, Preprocess, Particles, Classify, Refine, Analyze
		)

		/** Group [items] by stage, omitting empty stages, preserving [inOrder]. */
		fun <T> group(
			items: List<T>,
			stageOf: (T) -> BlockStage,
			sortKey: (T) -> String,
		): List<Pair<BlockStage, List<T>>> =
			inOrder.mapNotNull { stage ->
				val group = items
					.filter { stageOf(it) == stage }
					.sortedBy(sortKey)
				group.takeIf { it.isNotEmpty() }?.let { stage to it }
			}

		/** Explicit id → stage map; must cover every [NodeConfigs.nodes] id. */
		val byId: Map<String, BlockStage> = mapOf(
			// Import
			SingleParticleRawDataNodeConfig.ID to Import,
			SingleParticleMergeDataNodeConfig.ID to Import,
			SingleParticleMergeParticlesNodeConfig.ID to Import,
			SingleParticleRelionDataNodeConfig.ID to Import,
			SingleParticleImportDataNodeConfig.ID to Import,
			SingleParticleSessionDataNodeConfig.ID to Import,
			TomographyRawDataNodeConfig.ID to Import,
			TomographyMergeDataNodeConfig.ID to Import,
			TomographyMergeParticlesNodeConfig.ID to Import,
			TomographyRelionDataNodeConfig.ID to Import,
			TomographyImportDataNodeConfig.ID to Import,
			TomographyImportDataPureNodeConfig.ID to Import,
			TomographySessionDataNodeConfig.ID to Import,

			// Preprocess
			SingleParticlePreprocessingNodeConfig.ID to Preprocess,
			SingleParticlePurePreprocessingNodeConfig.ID to Preprocess,
			SingleParticleDenoisingNodeConfig.ID to Preprocess,
			SingleParticleDenoisingTrainingNodeConfig.ID to Preprocess,
			SingleParticleDenoisingEvalNodeConfig.ID to Preprocess,
			SingleParticleSegmentationNodeConfig.ID to Preprocess,
			SingleParticlePrismPypNodeConfig.ID to Preprocess,
			TomographyPreprocessingNodeConfig.ID to Preprocess,
			TomographyPurePreprocessingNodeConfig.ID to Preprocess,
			TomographyWarpPreprocessingNodeConfig.ID to Preprocess,
			TomographyDenoisingTrainingNodeConfig.ID to Preprocess,
			TomographyDenoisingEvalNodeConfig.ID to Preprocess,
			TomographyMissAlignTrainNodeConfig.ID to Preprocess,
			TomographyMissAlignInferNodeConfig.ID to Preprocess,
			TomographySegmentationOpenNodeConfig.ID to Preprocess,
			TomographySegmentationClosedNodeConfig.ID to Preprocess,

			// Particles
			SingleParticlePickingNodeConfig.ID to Particles,
			SingleParticleParticlesTrainNodeConfig.ID to Particles,
			SingleParticleParticlesEvalNodeConfig.ID to Particles,
			SingleParticleRelionExtractNodeConfig.ID to Particles,
			TomographyPickingNodeConfig.ID to Particles,
			TomographyPickingOpenNodeConfig.ID to Particles,
			TomographyPickingClosedNodeConfig.ID to Particles,
			TomographyStackExtractNodeConfig.ID to Particles,
			TomographySubvolExtractNodeConfig.ID to Particles,
			TomographyMiloTrainNodeConfig.ID to Particles,
			TomographyMiloEvalNodeConfig.ID to Particles,
			TomographyParticlesTrainNodeConfig.ID to Particles,
			TomographyParticlesEvalNodeConfig.ID to Particles,
			TomographyEasymodeEvalNodeConfig.ID to Particles,
			TomographyFulltiltEvalNodeConfig.ID to Particles,

			// Classify
			SingleParticleClass2dRefinementNodeConfig.ID to Classify,
			SingleParticleClassSelectionNodeConfig.ID to Classify,
			SingleParticleClass3dSelectionNodeConfig.ID to Classify,
			SingleParticleRelionClass3dNodeConfig.ID to Classify,
			TomographyClassSelectionNodeConfig.ID to Classify,
			TomographyClass3dSelectionNodeConfig.ID to Classify,
			TomographyRelionClass3dNodeConfig.ID to Classify,
			TomographyNewCoarseClassificationNodeConfig.ID to Classify,
			TomographySvaCenterNodeConfig.ID to Classify,
			TomographySvaClassifyNodeConfig.ID to Classify,

			// Refine
			SingleParticleCoarseRefinementNodeConfig.ID to Refine,
			SingleParticleHelixInimodel2dNodeConfig.ID to Refine,
			SingleParticleInitialRefineRelionNodeConfig.ID to Refine,
			SingleParticleRelionRefinementNodeConfig.ID to Refine,
			SingleParticleRelionCtfRefineNodeConfig.ID to Refine,
			SingleParticleRelionPolishNodeConfig.ID to Refine,
			SingleParticleFlexibleRefinementNodeConfig.ID to Refine,
			Tomography3DAVGNodeConfig.ID to Refine,
			TomographySvaRefineNodeConfig.ID to Refine,
			TomographySvaMraNodeConfig.ID to Refine,
			TomographyRelionRefinementNodeConfig.ID to Refine,
			TomographyInitialRefineRelionNodeConfig.ID to Refine,
			TomographyMcoreRefineNodeConfig.ID to Refine,
			SingleParticleMcoreRefineNodeConfig.ID to Refine,
			TomographyInitialRefinementNodeConfig.ID to Refine,
			TomographyReferenceFreeRefinementNodeConfig.ID to Refine,
			TomographyReferenceBasedRefinementNodeConfig.ID to Refine,
			TomographyNewCoarseRefinementNodeConfig.ID to Refine,
			TomographyCoarseRefinementNodeConfig.ID to Refine,
			TomographyFlexibleRefinementNodeConfig.ID to Refine,
			TomographyAfterFlexibleRefinementNodeConfig.ID to Refine,

			// Analyze
			SingleParticleFineRefinementNodeConfig.ID to Analyze,
			SingleParticleDrgnNodeConfig.ID to Analyze,
			SingleParticlePostprocessingNodeConfig.ID to Analyze,
			SingleParticleMaskingNodeConfig.ID to Analyze,
			SingleParticleImageHandlerNodeConfig.ID to Analyze,
			SingleParticleHelixToolboxNodeConfig.ID to Analyze,
			SingleParticleStackHandlerNodeConfig.ID to Analyze,
			TomographyFineRefinementNodeConfig.ID to Analyze,
			TomographyDrgnTrainNodeConfig.ID to Analyze,
			TomographyDrgnEvalNodeConfig.ID to Analyze,
			TomographyDrgnEvalVolsNodeConfig.ID to Analyze,
			TomographyDrgnFilteringNodeConfig.ID to Analyze,
			TomographyMovieCleaningNodeConfig.ID to Analyze,
		)

		fun forId(id: String): BlockStage =
			byId[id] ?: Analyze

		/** Fail fast when a new [NodeConfig] is registered without a stage. */
		fun assertCovers(nodes: List<NodeConfig>) {
			val missing = nodes.map { it.id }.filter { it !in byId }
			if (missing.isNotEmpty()) {
				throw Error("BlockStage.byId missing ids: $missing")
			}
			val unknown = byId.keys - nodes.map { it.id }.toSet()
			if (unknown.isNotEmpty()) {
				throw Error("BlockStage.byId has unknown ids: $unknown")
			}
		}
	}
}

fun NodeConfig.blockStage(): BlockStage =
	BlockStage.forId(id)
