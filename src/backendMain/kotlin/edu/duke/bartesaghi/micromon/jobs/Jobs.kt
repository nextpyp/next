package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.nodes.*
import edu.duke.bartesaghi.micromon.services.JobData


object Jobs {

	// map nodes to jobs on the backend
	private val infos = mapOf(
		SingleParticleRawDataNodeConfig to SingleParticleRawDataJob.Companion,
		SingleParticleMergeDataNodeConfig to SingleParticleMergeDataJob.Companion,
		SingleParticleMergeParticlesNodeConfig to SingleParticleMergeParticlesJob.Companion,
		SingleParticleRelionDataNodeConfig to SingleParticleRelionDataJob.Companion,
		SingleParticleImportDataNodeConfig to SingleParticleImportDataJob.Companion,
		SingleParticleSessionDataNodeConfig to SingleParticleSessionDataJob.Companion,
		SingleParticlePreprocessingNodeConfig to SingleParticlePreprocessingJob.Companion,
		SingleParticlePurePreprocessingNodeConfig to SingleParticlePurePreprocessingJob.Companion,
		SingleParticleDenoisingNodeConfig to SingleParticleDenoisingJob.Companion,
		SingleParticleDenoisingTrainingNodeConfig to SingleParticleDenoisingTrainingJob.Companion,
		SingleParticleDenoisingEvalNodeConfig to SingleParticleDenoisingEvalJob.Companion,
		SingleParticleSegmentationNodeConfig to SingleParticleSegmentationJob.Companion,
		SingleParticlePrismPypNodeConfig to SingleParticlePrismPypJob.Companion,
		SingleParticlePickingNodeConfig to SingleParticlePickingJob.Companion,
		SingleParticleParticlesTrainNodeConfig to SingleParticleParticlesTrainJob.Companion,
		SingleParticleParticlesEvalNodeConfig to SingleParticleParticlesEvalJob.Companion,
		SingleParticleDrgnNodeConfig to SingleParticleDrgnJob.Companion,
		SingleParticleCoarseRefinementNodeConfig to SingleParticleCoarseRefinementJob.Companion,
		SingleParticleClass2dRefinementNodeConfig to SingleParticleClass2dRefinementJob.Companion,
		SingleParticleRelionExtractNodeConfig to SingleParticleRelionExtractJob.Companion,
		SingleParticleClassSelectionNodeConfig to SingleParticleClassSelectionJob.Companion,
		SingleParticleClass3dSelectionNodeConfig to SingleParticleClass3dSelectionJob.Companion,
		SingleParticleHelixInimodel2dNodeConfig to SingleParticleHelixInimodel2dJob.Companion,
		SingleParticleInitialRefineRelionNodeConfig to SingleParticleInitialRefineRelionJob.Companion,
		SingleParticleRelionClass3dNodeConfig to SingleParticleRelionClass3dJob.Companion,
		SingleParticleRelionRefinementNodeConfig to SingleParticleRelionRefinementJob.Companion,
		SingleParticleRelionCtfRefineNodeConfig to SingleParticleRelionCtfRefineJob.Companion,
		SingleParticleRelionPolishNodeConfig to SingleParticleRelionPolishJob.Companion,
		SingleParticleFineRefinementNodeConfig to SingleParticleFineRefinementJob.Companion,
		SingleParticleFlexibleRefinementNodeConfig to SingleParticleFlexibleRefinementJob.Companion,
		SingleParticlePostprocessingNodeConfig to SingleParticlePostprocessingJob.Companion,
		SingleParticleMaskingNodeConfig to SingleParticleMaskingJob.Companion,
		SingleParticleImageHandlerNodeConfig to SingleParticleImageHandlerJob.Companion,
		SingleParticleHelixToolboxNodeConfig to SingleParticleHelixToolboxJob.Companion,
		SingleParticleStackHandlerNodeConfig to SingleParticleStackHandlerJob.Companion,
		Tomography3DAVGNodeConfig to Tomography3DAVGJob.Companion,
		TomographySvaCenterNodeConfig to TomographySvaCenterJob.Companion,
		TomographySvaClassifyNodeConfig to TomographySvaClassifyJob.Companion,
		TomographySvaRefineNodeConfig to TomographySvaRefineJob.Companion,
		TomographySvaMraNodeConfig to TomographySvaMraJob.Companion,
		TomographyClassSelectionNodeConfig to TomographyClassSelectionJob.Companion,
		TomographyClass3dSelectionNodeConfig to TomographyClass3dSelectionJob.Companion,
		TomographyRawDataNodeConfig to TomographyRawDataJob.Companion,
		TomographyMergeDataNodeConfig to TomographyMergeDataJob.Companion,
		TomographyMergeParticlesNodeConfig to TomographyMergeParticlesJob.Companion,
		TomographyRelionDataNodeConfig to TomographyRelionDataJob.Companion,
		TomographyImportDataNodeConfig to TomographyImportDataJob.Companion,
		TomographyImportDataPureNodeConfig to TomographyImportDataPureJob.Companion,
		TomographySessionDataNodeConfig to TomographySessionDataJob.Companion,
		TomographyPreprocessingNodeConfig to TomographyPreprocessingJob.Companion,
		TomographyPurePreprocessingNodeConfig to TomographyPurePreprocessingJob.Companion,
		TomographyWarpPreprocessingNodeConfig to TomographyWarpPreprocessingJob.Companion,
		TomographyRelionRefinementNodeConfig to TomographyRelionRefinementJob.Companion,
		TomographyRelionClass3dNodeConfig to TomographyRelionClass3dJob.Companion,
		TomographyInitialRefineRelionNodeConfig to TomographyInitialRefineRelionJob.Companion,
		TomographyMcoreRefineNodeConfig to TomographyMcoreRefineJob.Companion,
		SingleParticleMcoreRefineNodeConfig to SingleParticleMcoreRefineJob.Companion,
		TomographyDenoisingTrainingNodeConfig to TomographyDenoisingTrainingJob.Companion,
		TomographyDenoisingEvalNodeConfig to TomographyDenoisingEvalJob.Companion,
		TomographyMissAlignTrainNodeConfig to TomographyMissAlignTrainJob.Companion,
		TomographyMissAlignInferNodeConfig to TomographyMissAlignInferJob.Companion,
		TomographyPickingNodeConfig to TomographyPickingJob.Companion,
		TomographySegmentationOpenNodeConfig to TomographySegmentationOpenJob.Companion,
		TomographySegmentationClosedNodeConfig to TomographySegmentationClosedJob.Companion,
		TomographyPickingOpenNodeConfig to TomographyPickingOpenJob.Companion,
		TomographyPickingClosedNodeConfig to TomographyPickingClosedJob.Companion,
		TomographyStackExtractNodeConfig to TomographyStackExtractJob.Companion,
		TomographySubvolExtractNodeConfig to TomographySubvolExtractJob.Companion,
		TomographyMiloTrainNodeConfig to TomographyMiloTrainJob.Companion,
		TomographyMiloEvalNodeConfig to TomographyMiloEvalJob.Companion,
		TomographyParticlesTrainNodeConfig to TomographyParticlesTrainJob.Companion,
		TomographyParticlesEvalNodeConfig to TomographyParticlesEvalJob.Companion,
		TomographyFulltiltEvalNodeConfig to TomographyFulltiltEvalJob.Companion,
		TomographyEasymodeEvalNodeConfig to TomographyEasymodeEvalJob.Companion,
		TomographyDrgnTrainNodeConfig to TomographyDrgnTrainJob.Companion,
		TomographyDrgnEvalNodeConfig to TomographyDrgnEvalJob.Companion,
		TomographyDrgnEvalVolsNodeConfig to TomographyDrgnEvalVolsJob.Companion,
		TomographyDrgnFilteringNodeConfig to TomographyDrgnFilteringJob.Companion,
		TomographyInitialRefinementNodeConfig to TomographyInitialRefinementJob.Companion,
		TomographyReferenceFreeRefinementNodeConfig to TomographyReferenceFreeRefinementJob.Companion,
		TomographyReferenceBasedRefinementNodeConfig to TomographyReferenceBasedRefinementJob.Companion,
		TomographyCoarseRefinementNodeConfig to TomographyCoarseRefinementJob.Companion,
		TomographyNewCoarseRefinementNodeConfig to TomographyNewCoarseRefinementJob.Companion,
		TomographyNewCoarseClassificationNodeConfig to TomographyNewCoarseClassificationJob.Companion,
		TomographyFineRefinementNodeConfig to TomographyFineRefinementJob.Companion,
		TomographyMovieCleaningNodeConfig to TomographyMovieCleaningJob.Companion,
		TomographyFlexibleRefinementNodeConfig to TomographyFlexibleRefinementJob.Companion,
		TomographyAfterFlexibleRefinementNodeConfig to TomographyAfterFlexibleRefinementJob.Companion
	)

	fun info(config: NodeConfig): JobInfo =
		infos[config] ?: throw NoSuchElementException("job info not set for node configuration: ${config.id}")

	private val infosByData = infos.values
		.filter { it.dataClass != null }
		.associateBy { it.dataClass }

	fun info(data: JobData): JobInfo =
		infosByData[data::class] ?: throw NoSuchElementException("job info not set for job data class: ${data::class}")
}

val NodeConfig.jobInfo get(): JobInfo = Jobs.info(this)

val JobData.jobInfo get(): JobInfo = Jobs.info(this)
