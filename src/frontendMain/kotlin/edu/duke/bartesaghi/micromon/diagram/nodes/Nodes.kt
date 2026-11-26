package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.nodes.*
import edu.duke.bartesaghi.micromon.pyp.ArgGroup
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.pyp.toArgValues
import edu.duke.bartesaghi.micromon.services.JobData


object Nodes {

	private val infos = mapOf(
		SingleParticleRawDataNodeConfig to SingleParticleRawDataNode.Companion,
		SingleParticleRelionDataNodeConfig to SingleParticleRelionDataNode.Companion,
		SingleParticleImportDataNodeConfig to SingleParticleImportDataNode.Companion,
		SingleParticleSessionDataNodeConfig to SingleParticleSessionDataNode.Companion,
		SingleParticlePreprocessingNodeConfig to SingleParticlePreprocessingNode.Companion,
		SingleParticleMergeDataNodeConfig to SingleParticleMergeDataNode.Companion,
		SingleParticleMergeParticlesNodeConfig to SingleParticleMergeParticlesNode.Companion,
		SingleParticlePurePreprocessingNodeConfig to SingleParticlePurePreprocessingNode.Companion,
		SingleParticleDenoisingNodeConfig to SingleParticleDenoisingNode.Companion,
		SingleParticleDenoisingTrainingNodeConfig to SingleParticleDenoisingTrainingNode.Companion,
		SingleParticleDenoisingEvalNodeConfig to SingleParticleDenoisingEvalNode.Companion,
		SingleParticleSegmentationNodeConfig to SingleParticleSegmentationNode.Companion,
		SingleParticlePrismPypNodeConfig to SingleParticlePrismPypNode.Companion,
		SingleParticlePickingNodeConfig to SingleParticlePickingNode.Companion,
		SingleParticleParticlesTrainNodeConfig to SingleParticleParticlesTrainNode.Companion,
		SingleParticleParticlesEvalNodeConfig to SingleParticleParticlesEvalNode.Companion,
		SingleParticleDrgnNodeConfig to SingleParticleDrgnNode.Companion,
		SingleParticleCoarseRefinementNodeConfig to SingleParticleCoarseRefinementNode.Companion,
		SingleParticleClass2dRefinementNodeConfig to SingleParticleClass2dRefinementNode.Companion,
		SingleParticleRelionExtractNodeConfig to SingleParticleRelionExtractNode.Companion,
		SingleParticleClassSelectionNodeConfig to SingleParticleClassSelectionNode.Companion,
		SingleParticleClass3dSelectionNodeConfig to SingleParticleClass3dSelectionNode.Companion,
		SingleParticleHelixInimodel2dNodeConfig to SingleParticleHelixInimodel2dNode.Companion,
		SingleParticleInitialRefineRelionNodeConfig to SingleParticleInitialRefineRelionNode.Companion,
		SingleParticleRelionClass3dNodeConfig to SingleParticleRelionClass3dNode.Companion,
		SingleParticleRelionRefinementNodeConfig to SingleParticleRelionRefinementNode.Companion,
		SingleParticleRelionCtfRefineNodeConfig to SingleParticleRelionCtfRefineNode.Companion,
		SingleParticleRelionPolishNodeConfig to SingleParticleRelionPolishNode.Companion,
		SingleParticleFineRefinementNodeConfig to SingleParticleFineRefinementNode.Companion,
		SingleParticleFlexibleRefinementNodeConfig to SingleParticleFlexibleRefinementNode.Companion,
		SingleParticlePostprocessingNodeConfig to SingleParticlePostprocessingNode.Companion,
		SingleParticleMaskingNodeConfig to SingleParticleMaskingNode.Companion,
		SingleParticleImageHandlerNodeConfig to SingleParticleImageHandlerNode.Companion,
		SingleParticleHelixToolboxNodeConfig to SingleParticleHelixToolboxNode.Companion,
		SingleParticleStackHandlerNodeConfig to SingleParticleStackHandlerNode.Companion,
		Tomography3DAVGNodeConfig to Tomography3DAVGNode.Companion,
		TomographySvaCenterNodeConfig to TomographySvaCenterNode.Companion,
		TomographySvaClassifyNodeConfig to TomographySvaClassifyNode.Companion,
		TomographySvaRefineNodeConfig to TomographySvaRefineNode.Companion,
		TomographySvaMraNodeConfig to TomographySvaMraNode.Companion,
		TomographyClassSelectionNodeConfig to TomographyClassSelectionNode.Companion,
		TomographyClass3dSelectionNodeConfig to TomographyClass3dSelectionNode.Companion,
		TomographyRawDataNodeConfig to TomographyRawDataNode.Companion,
		TomographyRelionDataNodeConfig to TomographyRelionDataNode.Companion,
		TomographyImportDataNodeConfig to TomographyImportDataNode.Companion,
		TomographyImportDataPureNodeConfig to TomographyImportDataPureNode.Companion,
		TomographySessionDataNodeConfig to TomographySessionDataNode.Companion,
		TomographyPreprocessingNodeConfig to TomographyPreprocessingNode.Companion,
		TomographyPurePreprocessingNodeConfig to TomographyPurePreprocessingNode.Companion,
		TomographyWarpPreprocessingNodeConfig to TomographyWarpPreprocessingNode.Companion,
		TomographyMergeDataNodeConfig to TomographyMergeDataNode.Companion,
		TomographyMergeParticlesNodeConfig to TomographyMergeParticlesNode.Companion,
		TomographyRelionRefinementNodeConfig to TomographyRelionRefinementNode.Companion,
		TomographyRelionClass3dNodeConfig to TomographyRelionClass3dNode.Companion,
		TomographyInitialRefineRelionNodeConfig to TomographyInitialRefineRelionNode.Companion,
		TomographyMcoreRefineNodeConfig to TomographyMcoreRefineNode.Companion,
		SingleParticleMcoreRefineNodeConfig to SingleParticleMcoreRefineNode.Companion,
		TomographyDenoisingTrainingNodeConfig to TomographyDenoisingTrainingNode.Companion,
		TomographyDenoisingEvalNodeConfig to TomographyDenoisingEvalNode.Companion,
		TomographyMissAlignTrainNodeConfig to TomographyMissAlignTrainNode.Companion,
		TomographyMissAlignInferNodeConfig to TomographyMissAlignInferNode.Companion,
		TomographyPickingNodeConfig to TomographyPickingNode.Companion,
		TomographySegmentationOpenNodeConfig to TomographySegmentationOpenNode.Companion,
		TomographySegmentationClosedNodeConfig to TomographySegmentationClosedNode.Companion,
		TomographyPickingOpenNodeConfig to TomographyPickingOpenNode.Companion,
		TomographyPickingClosedNodeConfig to TomographyPickingClosedNode.Companion,
		TomographyStackExtractNodeConfig to TomographyStackExtractNode.Companion,
		TomographySubvolExtractNodeConfig to TomographySubvolExtractNode.Companion,
		TomographyMiloTrainNodeConfig to TomographyMiloTrainNode.Companion,
		TomographyMiloEvalNodeConfig to TomographyMiloEvalNode.Companion,
		TomographyParticlesTrainNodeConfig to TomographyParticlesTrainNode.Companion,
		TomographyParticlesEvalNodeConfig to TomographyParticlesEvalNode.Companion,
		TomographyFulltiltEvalNodeConfig to TomographyFulltiltEvalNode.Companion,
		TomographyEasymodeEvalNodeConfig to TomographyEasymodeEvalNode.Companion,
		TomographyDrgnTrainNodeConfig to TomographyDrgnTrainNode.Companion,
		TomographyDrgnEvalNodeConfig to TomographyDrgnEvalNode.Companion,
		TomographyDrgnEvalVolsNodeConfig to TomographyDrgnEvalVolsNode.Companion,
		TomographyDrgnFilteringNodeConfig to TomographyDrgnFilteringNode.Companion,
		TomographyInitialRefinementNodeConfig to TomographyInitialRefinementNode.Companion,
		TomographyReferenceFreeRefinementNodeConfig to TomographyReferenceFreeRefinementNode.Companion,
		TomographyReferenceBasedRefinementNodeConfig to TomographyReferenceBasedRefinementNode.Companion,
		TomographyNewCoarseRefinementNodeConfig to TomographyNewCoarseRefinementNode.Companion,
		TomographyNewCoarseClassificationNodeConfig to TomographyNewCoarseClassificationNode.Companion,
		TomographyCoarseRefinementNodeConfig to TomographyCoarseRefinementNode.Companion,
		TomographyFineRefinementNodeConfig to TomographyFineRefinementNode.Companion,
		TomographyMovieCleaningNodeConfig to TomographyMovieCleaningNode.Companion,
		TomographyFlexibleRefinementNodeConfig to TomographyFlexibleRefinementNode.Companion,
		TomographyAfterFlexibleRefinementNodeConfig to TomographyAfterFlexibleRefinementNode.Companion
	)

	fun clientInfo(config: NodeConfig): NodeClientInfo =
		infos[config] ?: throw NoSuchElementException("client info not set for node configuration: ${config.id}")

	private val infosByJob = infos.values
		.filter { it.jobClass != null }
		.associateBy { it.jobClass }

	fun clientInfo(job: JobData): NodeClientInfo =
		infosByJob[job::class] ?: throw NoSuchElementException("client info not set for job display: ${job::class}")
}


val NodeConfig.clientInfo get() = Nodes.clientInfo(this)
val JobData.clientInfo get() = Nodes.clientInfo(this)

private val lazyDisplayCountConfigs = setOf(
	SingleParticleRawDataNodeConfig,
	SingleParticleRelionDataNodeConfig,
	TomographyRawDataNodeConfig,
	TomographyRelionDataNodeConfig,
	TomographyStackExtractNodeConfig,
	TomographySubvolExtractNodeConfig,
	SingleParticleRelionExtractNodeConfig,
	SingleParticleClass2dRefinementNodeConfig,
	SingleParticleClassSelectionNodeConfig,
	SingleParticleClass3dSelectionNodeConfig,
	SingleParticleHelixInimodel2dNodeConfig,
	SingleParticleInitialRefineRelionNodeConfig,
	SingleParticleRelionRefinementNodeConfig,
	SingleParticleRelionClass3dNodeConfig,
	SingleParticleRelionCtfRefineNodeConfig,
	SingleParticleRelionPolishNodeConfig,
)

fun NodeConfig.lazyLoadsDisplayCounts() =
	this in lazyDisplayCountConfigs
