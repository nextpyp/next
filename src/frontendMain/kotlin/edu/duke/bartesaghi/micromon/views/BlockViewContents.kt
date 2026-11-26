package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.components.BlockContentContext
import edu.duke.bartesaghi.micromon.components.clearBlockMetaBar
import edu.duke.bartesaghi.micromon.components.setJobMetaInfo
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.nodes.*
import edu.duke.bartesaghi.micromon.services.*


/** Loads type-specific block data views into the unified block page View tab. */
object BlockViewContents {

	private val loaders = HashMap<String, suspend BlockContentContext.(JobData) -> Unit>()

	init {
		register(SingleParticleRawDataNodeConfig) { job ->
			SingleParticleRawDataView.mountBlockContent(this, project, job as SingleParticleRawDataData)
		}
		register(SingleParticleRelionDataNodeConfig) { job ->
			SingleParticleRelionDataView.mountBlockContent(this, project, job as SingleParticleRelionDataData)
		}
		register(SingleParticleImportDataNodeConfig) { job ->
			SingleParticleImportDataView.mountBlockContent(this, project, job as SingleParticleImportDataData)
		}
		register(SingleParticleSessionDataNodeConfig) { job ->
			SingleParticleSessionDataView.mountBlockContent(this, project, job as SingleParticleSessionDataData)
		}
		register(SingleParticlePreprocessingNodeConfig) { job ->
			SingleParticlePreprocessingView.mountBlockContent(this, project, job as SingleParticlePreprocessingData)
		}
		register(SingleParticlePurePreprocessingNodeConfig) { job ->
			SingleParticlePurePreprocessingView.mountBlockContent(this, project, job as SingleParticlePurePreprocessingData)
		}
		register(SingleParticleDenoisingNodeConfig) { job ->
			SingleParticleDenoisingView.mountBlockContent(this, project, job as SingleParticleDenoisingData)
		}
		register(SingleParticleDenoisingTrainingNodeConfig) { job ->
			SingleParticleDenoisingTrainingView.mountBlockContent(this, project, job as SingleParticleDenoisingTrainingData)
		}
		register(SingleParticleDenoisingEvalNodeConfig) { job ->
			SingleParticleDenoisingEvalView.mountBlockContent(this, project, job as SingleParticleDenoisingEvalData)
		}
		register(SingleParticleSegmentationNodeConfig) { job ->
			SingleParticleSegmentationView.mountBlockContent(this, project, job as SingleParticleSegmentationData)
		}
		register(SingleParticleMergeDataNodeConfig) { job ->
			SingleParticleMergeDataView.mountBlockContent(this, project, job as SingleParticleMergeDataData)
		}
		register(SingleParticleMergeParticlesNodeConfig) { job ->
			SingleParticleMergeParticlesView.mountBlockContent(this, project, job as SingleParticleMergeParticlesData)
		}
		register(SingleParticlePrismPypNodeConfig) { job ->
			SingleParticlePrismPypView.mountBlockContent(this, project, job as SingleParticlePrismPypData)
		}
		register(SingleParticlePickingNodeConfig) { job ->
			SingleParticlePickingView.mountBlockContent(this, project, job as SingleParticlePickingData)
		}
		register(SingleParticleParticlesTrainNodeConfig) { job ->
			SingleParticleParticlesTrainView.mountBlockContent(this, project, job as SingleParticleParticlesTrainData)
		}
		register(SingleParticleParticlesEvalNodeConfig) { job ->
			SingleParticleParticlesEvalView.mountBlockContent(this, project, job as SingleParticleParticlesEvalData)
		}
		register(SingleParticleDrgnNodeConfig) { job ->
			SingleParticleDrgnView.mountBlockContent(this, project, job as SingleParticleDrgnData)
		}
		register(SingleParticleClass2dRefinementNodeConfig) { job ->
			SingleParticleClass2dView.mountBlockContent(this, project, job)
		}
		register(SingleParticleRelionExtractNodeConfig) { job ->
			SingleParticleRelionExtractView.mountBlockContent(this, project, job)
		}
		register(SingleParticleClassSelectionNodeConfig) { job ->
			SingleParticleClassSelectionView.mountBlockContent(this, project, job)
		}
		register(SingleParticleClass3dSelectionNodeConfig) { job ->
			SingleParticleClass3dSelectionView.mountBlockContent(this, project, job)
		}
		register(SingleParticleRelionCtfRefineNodeConfig) { job ->
			SingleParticleRelionCtfRefineView.mountBlockContent(this, job as SingleParticleRelionCtfRefineData)
		}
		register(SingleParticleRelionPolishNodeConfig) { job ->
			SingleParticleRelionPolishView.mountBlockContent(this, job as SingleParticleRelionPolishData)
		}

		register(TomographyRawDataNodeConfig) { job ->
			TomographyRawDataView.mountBlockContent(this, project, job as TomographyRawDataData)
		}
		register(TomographyRelionDataNodeConfig) { job ->
			TomographyRelionDataView.mountBlockContent(this, project, job as TomographyRelionDataData)
		}
		register(TomographyImportDataNodeConfig) { job ->
			TomographyImportDataView.mountBlockContent(this, project, job as TomographyImportDataData)
		}
		register(TomographyImportDataPureNodeConfig) { job ->
			TomographyImportDataPureView.mountBlockContent(this, project, job as TomographyImportDataPureData)
		}
		register(TomographySessionDataNodeConfig) { job ->
			TomographySessionDataView.mountBlockContent(this, project, job as TomographySessionDataData)
		}
		register(TomographyPreprocessingNodeConfig) { job ->
			TomographyPreprocessingView.mountBlockContent(this, project, job as TomographyPreprocessingData)
		}
		register(TomographyPurePreprocessingNodeConfig) { job ->
			TomographyPurePreprocessingView.mountBlockContent(this, project, job as TomographyPurePreprocessingData)
		}
		register(TomographyWarpPreprocessingNodeConfig) { job ->
			TomographyWarpPreprocessingView.mountBlockContent(this, project, job as TomographyWarpPreprocessingData)
		}
		register(TomographyMergeDataNodeConfig) { job ->
			TomographyMergeDataView.mountBlockContent(this, project, job as TomographyMergeDataData)
		}
		register(TomographyMergeParticlesNodeConfig) { job ->
			TomographyMergeParticlesView.mountBlockContent(this, project, job as TomographyMergeParticlesData)
		}
		register(TomographyDenoisingTrainingNodeConfig) { job ->
			TomographyDenoisingTrainingView.mountBlockContent(this, project, job as TomographyDenoisingTrainingData)
		}
		register(TomographyDenoisingEvalNodeConfig) { job ->
			TomographyDenoisingEvalView.mountBlockContent(this, project, job as TomographyDenoisingEvalData)
		}
		register(TomographyMissAlignTrainNodeConfig) { job ->
			TomographyMissAlignTrainView.mountBlockContent(this, project, job as TomographyMissAlignTrainData)
		}
		register(TomographyMissAlignInferNodeConfig) { job ->
			TomographyMissAlignInferView.mountBlockContent(this, project, job as TomographyMissAlignInferData)
		}
		register(TomographyPickingNodeConfig) { job ->
			TomographyPickingView.mountBlockContent(this, project, job as TomographyPickingData)
		}
		register(TomographySegmentationOpenNodeConfig) { job ->
			TomographySegmentationOpenView.mountBlockContent(this, project, job as TomographySegmentationOpenData)
		}
		register(TomographySegmentationClosedNodeConfig) { job ->
			TomographySegmentationClosedView.mountBlockContent(this, project, job as TomographySegmentationClosedData)
		}
		register(TomographyPickingOpenNodeConfig) { job ->
			TomographyPickingOpenView.mountBlockContent(this, project, job as TomographyPickingOpenData)
		}
		register(TomographyPickingClosedNodeConfig) { job ->
			TomographyPickingClosedView.mountBlockContent(this, project, job as TomographyPickingClosedData)
		}
		register(TomographyStackExtractNodeConfig) { job ->
			TomographyStackExtractView.mountBlockContent(this, project, job)
		}
		register(TomographySubvolExtractNodeConfig) { job ->
			TomographySubvolExtractView.mountBlockContent(this, project, job)
		}
		register(TomographyMiloTrainNodeConfig) { job ->
			TomographyMiloTrainView.mountBlockContent(this, project, job as TomographyMiloTrainData)
		}
		register(TomographyMiloEvalNodeConfig) { job ->
			TomographyMiloEvalView.mountBlockContent(this, project, job as TomographyMiloEvalData)
		}
		register(TomographyParticlesTrainNodeConfig) { job ->
			TomographyParticlesTrainView.mountBlockContent(this, project, job as TomographyParticlesTrainData)
		}
		register(TomographyParticlesEvalNodeConfig) { job ->
			TomographyParticlesEvalView.mountBlockContent(this, project, job as TomographyParticlesEvalData)
		}
		register(TomographyFulltiltEvalNodeConfig) { job ->
			TomographyFulltiltEvalView.mountBlockContent(this, project, job as TomographyFulltiltEvalData)
		}
		register(TomographyEasymodeEvalNodeConfig) { job ->
			TomographyEasymodeEvalView.mountBlockContent(this, project, job as TomographyEasymodeEvalData)
		}
		register(TomographyDrgnTrainNodeConfig) { job ->
			TomographyDrgnTrainView.mountBlockContent(this, project, job as TomographyDrgnTrainData)
		}
		register(TomographyDrgnEvalNodeConfig) { job ->
			TomographyDrgnEvalView.mountBlockContent(this, project, job as TomographyDrgnEvalData)
		}
		register(TomographyDrgnEvalVolsNodeConfig) { job ->
			TomographyDrgnEvalVolsView.mountBlockContent(this, project, job as TomographyDrgnEvalVolsData)
		}
		register(Tomography3DAVGNodeConfig) { job ->
			Tomography3DAVGView.mountBlockContent(this, project, job as Tomography3DAVGData)
		}
		register(TomographySvaCenterNodeConfig) { job ->
			TomographySvaCenterView.mountBlockContent(this, project, job as TomographySvaCenterData)
		}
		register(TomographySvaClassifyNodeConfig) { job ->
			TomographySvaClassifyView.mountBlockContent(this, project, job)
		}
		register(TomographySvaRefineNodeConfig) { job ->
			TomographySvaRefineView.mountBlockContent(this, project, job as TomographySvaRefineData)
		}
		register(TomographySvaMraNodeConfig) { job ->
			TomographySvaMraView.mountBlockContent(this, project, job as TomographySvaMraData)
		}
		register(TomographyClass3dSelectionNodeConfig) { job ->
			TomographyClass3dSelectionView.mountBlockContent(this, project, job)
		}
		register(TomographyClassSelectionNodeConfig) { job ->
			TomographyClassSelectionView.mountBlockContent(this, project, job)
		}

		val integratedRefinement: suspend BlockContentContext.(JobData) -> Unit = { job ->
			IntegratedRefinementView.mountBlockContent(this, project, job)
		}
		register(SingleParticleCoarseRefinementNodeConfig, integratedRefinement)
		register(SingleParticleHelixInimodel2dNodeConfig, integratedRefinement)
		register(SingleParticleInitialRefineRelionNodeConfig, integratedRefinement)
		register(SingleParticleRelionClass3dNodeConfig, integratedRefinement)
		register(SingleParticleRelionRefinementNodeConfig, integratedRefinement)
		register(SingleParticleFlexibleRefinementNodeConfig, integratedRefinement)
		register(SingleParticleFineRefinementNodeConfig, integratedRefinement)
		register(SingleParticlePostprocessingNodeConfig, integratedRefinement)
		register(SingleParticleMaskingNodeConfig, integratedRefinement)
		register(SingleParticleImageHandlerNodeConfig, integratedRefinement)
		register(SingleParticleHelixToolboxNodeConfig, integratedRefinement)
		register(SingleParticleStackHandlerNodeConfig, integratedRefinement)
		register(TomographyInitialRefinementNodeConfig, integratedRefinement)
		register(TomographyRelionRefinementNodeConfig, integratedRefinement)
		register(TomographyRelionClass3dNodeConfig, integratedRefinement)
		register(TomographyInitialRefineRelionNodeConfig, integratedRefinement)
		register(TomographyMcoreRefineNodeConfig, integratedRefinement)
		register(SingleParticleMcoreRefineNodeConfig, integratedRefinement)
		register(TomographyReferenceFreeRefinementNodeConfig, integratedRefinement)
		register(TomographyReferenceBasedRefinementNodeConfig, integratedRefinement)
		register(TomographyNewCoarseRefinementNodeConfig, integratedRefinement)
		register(TomographyNewCoarseClassificationNodeConfig, integratedRefinement)
		register(TomographyCoarseRefinementNodeConfig, integratedRefinement)
		register(TomographyFlexibleRefinementNodeConfig, integratedRefinement)
		register(TomographyAfterFlexibleRefinementNodeConfig, integratedRefinement)
		register(TomographyFineRefinementNodeConfig, integratedRefinement)
		register(TomographyMovieCleaningNodeConfig, integratedRefinement)
		register(TomographyDrgnFilteringNodeConfig, integratedRefinement)
	}

	private fun register(
		config: NodeConfig,
		loader: suspend BlockContentContext.(JobData) -> Unit,
	) {
		loaders[config.id] = loader
	}

	suspend fun mount(ctx: BlockContentContext): Boolean {
		SingleParticleClassSelectionView.flushActive()
		SingleParticleClass3dSelectionView.flushActive()
		TomographyClassSelectionView.flushActive()
		TomographyClass3dSelectionView.flushActive()
		TomographySvaClassifyView.flushActive()
		TomographySvaRefineView.flushActive()
		val loader = loaders[ctx.job.clientInfo.config.id] ?: return false
		ctx.bar.clearBlockMetaBar()
		try {
			loader(ctx, ctx.job)
		} catch (t: Throwable) {
			ctx.content.errorMessage(t)
			return true
		}
		if (ctx.bar.getChildren().isEmpty()) {
			ctx.bar.setJobMetaInfo(ctx.job)
		}
		return true
	}
}
