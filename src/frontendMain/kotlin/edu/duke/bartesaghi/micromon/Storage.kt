package edu.duke.bartesaghi.micromon

import edu.duke.bartesaghi.micromon.components.BlocksTable
import edu.duke.bartesaghi.micromon.components.GainCheckLayer
import edu.duke.bartesaghi.micromon.components.GainCheckLayout
import edu.duke.bartesaghi.micromon.components.LogLevelFilter
import edu.duke.bartesaghi.micromon.services.ImageSize
import edu.duke.bartesaghi.micromon.services.MicrographProp
import edu.duke.bartesaghi.micromon.services.TiltSeriesProp
import edu.duke.bartesaghi.micromon.views.DashboardView
import edu.duke.bartesaghi.micromon.views.SessionsView
import kotlinx.browser.localStorage
import kotlin.reflect.KProperty


object Storage {

	private fun get(key: String): String? =
		localStorage.getItem(key)

	private fun set(key: String, value: String?) =
		if (value != null) {
			localStorage.setItem(key, value)
		} else {
			localStorage.removeItem(key)
		}

	private val ids = HashSet<String>()

	open class StorageItem<T>(
		val id: String,
		val serialize: (T) -> String?,
		val deserialize: (String?) -> T
	) {

		init {
			// make sure there's not an id collision
			if (id in ids) {
				throw IllegalStateException("duplicate storage id: $id")
			}
			ids.add(id)
		}

		operator fun getValue(thisRef: Any?, property: KProperty<*>): T =
			deserialize(get(id))

		operator fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
			set(id, serialize(value))
		}
	}

	class StringStorageItem(
		id: String
	) : StorageItem<String?>(
		id,
		serialize = { it },
		deserialize = { it }
	)

	class IntStorageItem(
		id: String
	) : StorageItem<Int?>(
		id,
		serialize = { it?.toString() },
		deserialize = { it?.toIntOrNull() }
	)

	class BoolStorageItem(
		id: String
	) : StorageItem<Boolean?>(
		id,
		serialize = { it?.toString() },
		deserialize = { it?.toBoolean() }
	)

	class StringSetStorageItem(
		id: String
	) : StorageItem<Set<String>>(
		id,
		serialize = { if (it.isEmpty()) null else it.joinToString("\n") },
		deserialize = {
			it?.lineSequence()
				?.map { line -> line.trim() }
				?.filter { line -> line.isNotEmpty() }
				?.toSet()
				?: emptySet()
		}
	)

	open class EnumStorageItem<T>(
		id: String,
		val values: Array<T>
	) : StorageItem<T?>(
		id,
		serialize = { it?.id },
		deserialize = { enumId -> values.find { it.id == enumId } }
	)
	where T: Enum<T>, T: Identified

	class ImageSizeStorageItem(id: String) : EnumStorageItem<ImageSize>(id, ImageSize.values())
	class MicrographPropStorageItem(id: String) : EnumStorageItem<MicrographProp>(id, MicrographProp.values())
	class TiltSeriesPropStorageItem(id: String) : EnumStorageItem<TiltSeriesProp>(id, TiltSeriesProp.values())
	class GainCheckLayoutStorageItem(id: String) : EnumStorageItem<GainCheckLayout>(id, GainCheckLayout.values())
	class GainCheckLayerStorageItem(id: String) : EnumStorageItem<GainCheckLayer>(id, GainCheckLayer.values())

	var micrographSize by ImageSizeStorageItem("micrographSize")
	/** Helical summed-class and reprojection cards. Null uses the large default. */
	var helixMrcPanelSize by ImageSizeStorageItem("helixMrcPanelSize")
	/** Amyloid / fiber-analysis style panel in single-particle preprocessing (separate from main micrograph). */
	var preprocessingFiberAnalysisSize by ImageSizeStorageItem("preprocessingFiberAnalysisSize")
	var tiltSeriesSize by ImageSizeStorageItem("tiltSeriesSize")
	var refinementsTabPanelSizeIndex by IntStorageItem("refinementsTabPanelSizeIndex")
	var refinementsGallerySubTabIndex by IntStorageItem("refinementsGallerySubTabIndex")
	var spriteAlignedTiltSeriesSize  by ImageSizeStorageItem("spriteAlignedTiltSeriesSize")
	var spriteReconstructionTiltSeriesSize by ImageSizeStorageItem("spriteReconstructionTiltSeriesSize")
	var spriteCtf2dPlotSize by ImageSizeStorageItem("spriteCtf2dPlotSize")
	var spriteTiltSeriesMicrographSize by ImageSizeStorageItem("spriteTiltSeriesMicrographSize")
	var tomographyPreprocessingSideViewSize by ImageSizeStorageItem("tomographyPreprocessingSideViewSize")
	var importDataImageSize by ImageSizeStorageItem("importDataImageSize")
	/** Shared by the frame-average and gain-reference panels, which resize together. */
	var gainCheckImageSize by ImageSizeStorageItem("gainCheckImageSize")
	var gainCheckLayout by GainCheckLayoutStorageItem("gainCheckLayout")
	var gainCheckLayer by GainCheckLayerStorageItem("gainCheckLayer")
	/** The correction panel pairs two images of its own, so it keeps its own arrangement. */
	var gainCheckCorrectionSize by ImageSizeStorageItem("gainCheckCorrectionSize")
	var gainCheckCorrectionLayout by GainCheckLayoutStorageItem("gainCheckCorrectionLayout")
	var gainCheckCorrectionLayer by GainCheckLayerStorageItem("gainCheckCorrectionLayer")
	var frameMotionDriftSize by ImageSizeStorageItem("frameMotionDriftSize")
	var ctfMultiTiltSize by ImageSizeStorageItem("ctfMultiTiltSize")
	var avgRotSize by ImageSizeStorageItem("avgRotSize")
	var FSCPlotSize by ImageSizeStorageItem("FSCPlotSize")
	var PRPlotsSize by ImageSizeStorageItem("PRPlotsSize")
	var PRHistogramSize by ImageSizeStorageItem("PRHistogramSize")
	var OrientationDistributionSize by ImageSizeStorageItem("OrientationDistributionSize")
	var ThreeDViewSize by ImageSizeStorageItem("ThreeDViewSize")
	var classViewImageSize by ImageSizeStorageItem("classViewImageSize")
	var ClassFSCPlotSize by ImageSizeStorageItem("ClassFSCPlotSize")
	var ClassOccPlotSize by ImageSizeStorageItem("ClassOccPlotSize")
	var Class3dPmaxPlotSize by ImageSizeStorageItem("Class3dPmaxPlotSize")
	var Class3dAccuracyPlotSize by ImageSizeStorageItem("Class3dAccuracyPlotSize")
	var motionSize by ImageSizeStorageItem("motionSize")
	var ctffindSize by ImageSizeStorageItem("ctffindSize")
	var filterTableRows by IntStorageItem("filterTableRows")
	var filterTableExcludeColumnVisible by BoolStorageItem("filterTableExcludeColumnVisible")
	/** Field ids of FilterTable columns the user has hidden (prop ids and/or "exclude"). */
	var filterTableHiddenColumns by StringSetStorageItem("filterTableHiddenColumns")
	/** When false, the preprocessing Table tab detail drawer is collapsed. Null/true means open. */
	var filterTableDetailOpen by BoolStorageItem("filterTableDetailOpen")
	/** Comma-separated 0/1 flags for which FilterTable detail panels are visible (index order). */
	var filterTableDetailVisible by StringStorageItem("filterTableDetailVisible")
	/** Width in px of the FilterTable detail panel. Null uses the default (~400). */
	var filterTableDetailWidth by IntStorageItem("filterTableDetailWidth")
	/** When false, Gallery/Live hide included items. Null/true means show. */
	var inclusionShowIncluded by BoolStorageItem("inclusionShowIncluded")
	/** When false, Gallery/Live hide excluded items. Null/true means show. */
	var inclusionShowExcluded by BoolStorageItem("inclusionShowExcluded")

	/** Persist Table display order (newline-separated IDs) per job/session owner. */
	fun filterTableDisplayOrder(ownerId: String): List<String> =
		get("filterTableDisplayOrder:$ownerId")
			?.lineSequence()
			?.map { it.trim() }
			?.filter { it.isNotEmpty() }
			?.toList()
			?: emptyList()

	fun setFilterTableDisplayOrder(ownerId: String, ids: List<String>) {
		set(
			"filterTableDisplayOrder:$ownerId",
			if (ids.isEmpty()) null else ids.joinToString("\n")
		)
	}

	/** Persist Live panel order (newline-separated ids) per layout. */
	fun panelOrder(layoutId: String): List<String> =
		get("panelOrder:$layoutId")
			?.lineSequence()
			?.map { it.trim() }
			?.filter { it.isNotEmpty() }
			?.toList()
			?: emptyList()

	fun setPanelOrder(layoutId: String, ids: List<String>) {
		set(
			"panelOrder:$layoutId",
			if (ids.isEmpty()) null else ids.joinToString("\n")
		)
	}

	var blockPageTabIndex by IntStorageItem("blockPageTabIndex")
	var sessionPageTabIndex by IntStorageItem("sessionPageTabIndex")
	var clusterJobLogTabIndex by IntStorageItem("clusterJobLogTabIndex")
	var singleParticleMergeDataTabIndex by IntStorageItem("singleParticleMergeDataTabIndex")
	var singleParticleMergeDataMicrographsSubTabIndex by IntStorageItem("singleParticleMergeDataMicrographsSubTabIndex")
	var singleParticleMergeParticlesTabIndex by IntStorageItem("singleParticleMergeParticlesTabIndex")
	var singleParticleMergeParticlesMicrographsSubTabIndex by IntStorageItem("singleParticleMergeParticlesMicrographsSubTabIndex")
	var singleParticlePreprocessingTabIndex by IntStorageItem("singleParticlePreprocessingTabIndex")
	var singleParticlePreprocessingMicrographsSubTabIndex by IntStorageItem("singleParticlePreprocessingMicrographsSubTabIndex")
	var singleParticlePurePreprocessingTabIndex by IntStorageItem("singleParticlePurePreprocessingTabIndex")
	var singleParticlePurePreprocessingMicrographsSubTabIndex by IntStorageItem("singleParticlePurePreprocessingMicrographsSubTabIndex")
	var singleParticlePickingTabIndex by IntStorageItem("singleParticlePickingTabIndex")
	var singleParticlePickingMicrographsSubTabIndex by IntStorageItem("singleParticlePickingMicrographsSubTabIndex")
	var singleParticleDenoisingTabIndex by IntStorageItem("singleParticleDenoisingTabIndex")
	var singleParticleDenoisingMicrographsSubTabIndex by IntStorageItem("singleParticleDenoisingMicrographsSubTabIndex")
	var singleParticleDenoisingTrainingTabIndex by IntStorageItem("singleParticleDenoisingTrainingTabIndex")
	var singleParticleDenoisingTrainingResultsSize by ImageSizeStorageItem("singleParticleDenoisingTrainingResultsSize")
	var singleParticleDenoisingEvalTabIndex by IntStorageItem("singleParticleDenoisingEvalTabIndex")
	var singleParticleDenoisingEvalMicrographsSubTabIndex by IntStorageItem("singleParticleDenoisingEvalMicrographsSubTabIndex")
	var singleParticleSegmentationTabIndex by IntStorageItem("singleParticleSegmentationTabIndex")
	var singleParticleSegmentationMicrographsSubTabIndex by IntStorageItem("singleParticleSegmentationMicrographsSubTabIndex")
	var singleParticleParticlesTrainTabIndex by IntStorageItem("singleParticleParticlesTrainTabIndex")
	var singleParticleParticlesEvalTabIndex by IntStorageItem("singleParticleParticlesEvalTabIndex")
	var singleParticleParticlesEvalMicrographsSubTabIndex by IntStorageItem("singleParticleParticlesEvalMicrographsSubTabIndex")
	var singleParticleSessionMicrographsSubTabIndex by IntStorageItem("singleParticleSessionMicrographsSubTabIndex")
	var mapsTabReconstructionSubTabIndex by IntStorageItem("mapsTabReconstructionSubTabIndex")
	var prismpypTotalLossSize by ImageSizeStorageItem("prismpypTotalLossSize")
	var prismpypCollapseLevelSize by ImageSizeStorageItem("prismpypCollapseLevelSize")
	var prismpypUmapSize by ImageSizeStorageItem("prismpypUmapSize")
	var prismpypNearestNeighborsSize by ImageSizeStorageItem("prismpypNearestNeighborsSize")
	var prismpypClusteringSize by ImageSizeStorageItem("prismpypClusteringSize")
	var singleParticleSessionDataTabIndex by IntStorageItem("singleParticleSessionDataIndex")
	var singleParticleImportDataTabIndex by IntStorageItem("singleParticleImportDataIndex")
	var singleParticleDrgnTabIndex by IntStorageItem("singleParticleDrgnTabIndex")
	var singleParticleDrgnKmeansSubTabIndex by IntStorageItem("singleParticleDrgnKmeansSubTabIndex")
	var singleParticleDrgnPcaSubTabIndex by IntStorageItem("singleParticleDrgnPcaSubTabIndex")
	var tomography3DAVGTabIndex by IntStorageItem("tomography3DAVGTabIndex")
	var tomography3DAVGGlobalSubTabIndex by IntStorageItem("tomography3DAVGGlobalSubTabIndex")
	var tomography3DAVGClassesSubTabIndex by IntStorageItem("tomography3DAVGClassesSubTabIndex")
	var tomography3DAVGAlignedSubTabIndex by IntStorageItem("tomography3DAVGAlignedSubTabIndex")
	var tomographySessionDataTabIndex by IntStorageItem("tomographySessionDataIndex")
	var tomographyMergeDataTabIndex by IntStorageItem("tomographyMergeDataTabIndex")
	var tomographyMergeParticlesTabIndex by IntStorageItem("tomographyMergeParticlesTabIndex")
	var tomographyImportDataTabIndex by IntStorageItem("tomographyImportDataIndex")
	var tomographyImportDataPureTabIndex by IntStorageItem("tomographyImportDataPureIndex")
	var integratedRefinementTabIndex by IntStorageItem("integratedRefinementTabIndex")
	var tomographyPreprocessingTabIndex by IntStorageItem("tomographyPreprocessingTabIndex")
	var tomographyPurePreprocessingTabIndex by IntStorageItem("tomographyPurePreprocessingTabIndex")
	var tomographyWarpPreprocessingTabIndex by IntStorageItem("tomographyWarpPreprocessingTabIndex")
	var tomographyRelionRefinementTabIndex by IntStorageItem("tomographyRelionRefinementTabIndex")
	var tomographyPreprocessingMultiPanelTabIndex by IntStorageItem("tomographyPreprocessingMultiPanelTabIndex")
	var tomographySegmentationOpenTabIndex by IntStorageItem("tomographySegmentationOpenTabIndex")
	var tomographySegmentationClosedTabIndex by IntStorageItem("tomographySegmentationClosedTabIndex")
	var tomographyPickingTabIndex by IntStorageItem("tomographyPickingTabIndex")
	var tomographyPickingOpenTabIndex by IntStorageItem("tomographyPickingOpenTabIndex")
	var tomographyPickingClosedTabIndex by IntStorageItem("tomographyPickingClosedTabIndex")
	var tomographyParticlesEvalTabIndex by IntStorageItem("tomographyParticlesEvalTabIndex")
	var tomographyFulltiltEvalTabIndex by IntStorageItem("tomographyFulltiltEvalTabIndex")
	var tomographyEasymodeEvalTabIndex by IntStorageItem("tomographyEasymodeEvalTabIndex")
	var tomographyDenoisingTrainingTabIndex by IntStorageItem("tomographyDenoisingTrainingTabIndex")
	var tomographyDenoisingEvalTabIndex by IntStorageItem("tomographyDenoisingEvalTabIndex")
	var tomographyMissAlignTrainTabIndex by IntStorageItem("tomographyMissAlignTrainTabIndex")
	var tomographyMissAlignInferTabIndex by IntStorageItem("tomographyMissAlignInferTabIndex")
	var tomographyMiloEvalTabIndex by IntStorageItem("tomographyMiloEvalTabIndex")
	var tomographyParticlesTrainTabIndex by IntStorageItem("tomographyParticlesTrainTabIndex")
	var tomographyDrgnTrainTabIndex by IntStorageItem("tomographyDrgnTrainTabIndex")
	var tomographyDrgnEvalTabIndex by IntStorageItem("tomographyDrgnEvalTabIndex")
	var tomographyDrgnEvalKmeansSubTabIndex by IntStorageItem("tomographyDrgnEvalKmeansSubTabIndex")
	var tomographyDrgnEvalPcaSubTabIndex by IntStorageItem("tomographyDrgnEvalPcaSubTabIndex")
	var tomographyDrgnEvalVolsTabIndex by IntStorageItem("tomographyDrgnEvalVolsTabIndex")
	var tomographyDrgnEvalVolsKmeansSubTabIndex by IntStorageItem("tomographyDrgnEvalVolsKmeansSubTabIndex")
	var tomographyDrgnEvalVolsPcaSubTabIndex by IntStorageItem("tomographyDrgnEvalVolsPcaSubTabIndex")
	var threeJsDoubleViews by BoolStorageItem("threeJsDoubleViews")
	var showParticles by BoolStorageItem("showParticles")
	var showVirions by BoolStorageItem("showVirions")
	var showSpikes by BoolStorageItem("showSpikes")
	var micrographSort by MicrographPropStorageItem("micrographSort")
	var tiltSeriesSort by TiltSeriesPropStorageItem("tiltSeriesSort")
	var logWrapLines by BoolStorageItem("logWrapLines")
	/** Source path column (`file.py:17 |`). Kept the storage id so an existing "debug info" preference still applies. */
	var logShowPathToSource by BoolStorageItem("logShowDebugInfo")
	/** How chatty the log view is: Info, Debug or Trace. Replaces the separate DEBUG/TRACE switches. */
	var logLevelFilter by EnumStorageItem("logLevelFilter", LogLevelFilter.values())
	var logShowTimestampInfo by BoolStorageItem("logShowTimestampInfo")
	var logFontSizePx by IntStorageItem("logFontSizePx")
	var projectSharingFilter by StringStorageItem("projectSharingFilter")
	var projectSortOrder by EnumStorageItem("projectSortOrder", DashboardView.SortOrder.values())
	var projectViewMode by EnumStorageItem("projectViewMode", DashboardView.ViewMode.values())
	var projectSharingFilterUserId by StringStorageItem("projectSharingFilterUserId")
	/** Composite keys as `ownerId/projectId` for dashboard-starred projects. */
	var starredProjectKeys by StringSetStorageItem("starredProjectKeys")
	var showStarredProjectsOnly by BoolStorageItem("showStarredProjectsOnly")
	var sessionViewMode by EnumStorageItem("sessionViewMode", SessionsView.ViewMode.values())
	var sessionSortOrder by EnumStorageItem("sessionSortOrder", SessionsView.SortOrder.values())
	/** Session IDs for starred sessions. */
	var starredSessionKeys by StringSetStorageItem("starredSessionKeys")
	var showStarredSessionsOnly by BoolStorageItem("showStarredSessionsOnly")
	/** Job IDs for starred project blocks (list / gallery). */
	var starredBlockKeys by StringSetStorageItem("starredBlockKeys")
	var showStarredBlocksOnly by BoolStorageItem("showStarredBlocksOnly")
	/**
	 * Bumped whenever [starredBlockKeys] or [showStarredBlocksOnly] change.
	 * List/Gallery use this to skip sync work when switching views with no star changes.
	 */
	var starredBlocksRevision: Int = 0
		private set
	fun noteStarredBlocksChanged() {
		starredBlocksRevision++
	}
	var singleParticleClass2dRefinementTabIndex by IntStorageItem("singleParticleClass2dRefinementTabIndex")
	var singleParticleClassSelectionTabIndex by IntStorageItem("singleParticleClassSelectionTabIndex")
	var twodClassesImageSize by ImageSizeStorageItem("twodClassesImageSize")
	/** Extra-small / small / medium / large tiles in the 2D class gallery. */
	var twodClassTileSize by StringStorageItem("twodClassTileSize")
	/** Extra-small / small / medium / large tiles in extract preview galleries. */
	var extractGalleryTileSize by StringStorageItem("extractGalleryTileSize")
	var twodClassSort by StringStorageItem("twodClassSort")
	/** Ascending/descending for the 2D class gallery. Null means use the sort's default. */
	var twodClassSortAscending by BoolStorageItem("twodClassSortAscending")
	var twodClassMetadataLabel by StringStorageItem("twodClassMetadataLabel")
	/** When false, older clients hid every class-tile overlay. Used only to migrate. */
	var twodClassShowOverlays by BoolStorageItem("twodClassShowOverlays")
	/** Newline-separated overlay ids to show on class tiles. Null means defaults. */
	var twodClassVisibleOverlays by StringStorageItem("twodClassVisibleOverlays")
	/** When true, the class selection gallery hides excluded tiles. */
	var twodClassShowIncludedOnly by BoolStorageItem("twodClassShowIncludedOnly")
	var classesMovieSize by ImageSizeStorageItem("classesMovieSize")
	var perParticleScoresSize by ImageSizeStorageItem("perParticleScoresSize")
	var particlesResults2dSize by ImageSizeStorageItem("particlesResults2dSize")
	var miloResults2dSize by ImageSizeStorageItem("miloResults2dSize")
	var miloResults2dLabelsSize by ImageSizeStorageItem("miloResults2dLabelsSize")
	var miloResults2dLabelsMatrixSize by ImageSizeStorageItem("miloResults2dLabelsMatrixSize")
	var miloClusterRowSize by StringStorageItem("miloClusterRowSize")
	var miloClusterSort by StringStorageItem("miloClusterSort")
	var miloClusterSortAscending by BoolStorageItem("miloClusterSortAscending")
	var miloClusterShowSelectedOnly by BoolStorageItem("miloClusterShowSelectedOnly")
	var miloClusterVisibleOverlays by StringStorageItem("miloClusterVisibleOverlays")
	var miloResults3dSize by ImageSizeStorageItem("miloResults3dSize")
	var miloResults3dTiltSeriesSize by ImageSizeStorageItem("miloResults3dTiltSeriesSize")
	var miloTrainResultsSize by ImageSizeStorageItem("miloTrainResultsSize")
	var tomographyDenoisingTrainingResultsSize by ImageSizeStorageItem("tomographyDenoisingTrainingResultsSize")
	var tomographyMissAlignTrainResultsSize by ImageSizeStorageItem("tomographyMissAlignTrainResultsSize")
	var showAdvancedArgs by BoolStorageItem("showAvancedArgs")
	var showOnlySpecifiedArgs by BoolStorageItem("showOnlySpecifiedArgs")
	var tomographyDrgnTrainPlot0Size by ImageSizeStorageItem("tomographyDrgnTrainPlot0Size")
	var tomographyDrgnTrainPlot1Size by ImageSizeStorageItem("tomographyDrgnTrainPlot1Size")
	var tomographyDrgnTrainPlot2Size by ImageSizeStorageItem("tomographyDrgnTrainPlot2Size")
	var tomographyDrgnTrainPlot3Size by ImageSizeStorageItem("tomographyDrgnTrainPlot3Size")
	var tomographyDrgnTrainPlot4Size by IntStorageItem("tomographyDrgnTrainPlot4Size")
	var tomographyDrgnTrainPlot5Size by ImageSizeStorageItem("tomographyDrgnTrainPlot5Size")
	var tomographyDrgnTrainPlot6Size by ImageSizeStorageItem("tomographyDrgnTrainPlot6Size")
	var tomographyDrgnTrainPlot7Size by ImageSizeStorageItem("tomographyDrgnTrainPlot7Size")
	var tomographyDrgnTrainPlot8Size by ImageSizeStorageItem("tomographyDrgnTrainPlot8Size")
	var tomographyDrgnTrainPlot9Size by ImageSizeStorageItem("tomographyDrgnTrainPlot9Size")
	var tomographyDrgnTrainClassSize by ImageSizeStorageItem("tomographyDrgnTrainClassSize")
	var tomographyDrgnEvalPlotUmapScatterSubplotkmeanslabelSize by ImageSizeStorageItem("tomographyDrgnEvalPlotUmapScatterSubplotkmeanslabelSize")
	var tomographyDrgnEvalPlotUmapScatterColorkmeanslabelSize by ImageSizeStorageItem("tomographyDrgnEvalPlotUmapScatterColorkmeanslabelSize")
	var tomographyDrgnEvalPlotUmapScatterAnnotatekmeansSize by ImageSizeStorageItem("tomographyDrgnEvalPlotUmapScatterAnnotatekmeansSize")
	var tomographyDrgnEvalPlotUmapHexbinAnnotatekmeansSize by ImageSizeStorageItem("tomographyDrgnEvalPlotUmapHexbinAnnotatekmeansSize")
	var tomographyDrgnEvalPlotPcaScatterSubplotkmeanslabelSize by ImageSizeStorageItem("tomographyDrgnEvalPlotPcaScatterSubplotkmeanslabelSize")
	var tomographyDrgnEvalPlotPcaScatterClorkmeanslabelSize by ImageSizeStorageItem("tomographyDrgnEvalPlotPcaScatterClorkmeanslabelSize")
	var tomographyDrgnEvalPlotPcaScatterColorkmeanslabelSize by ImageSizeStorageItem("tomographyDrgnEvalPlotPcaScatterColorkmeanslabelSize")
	var tomographyDrgnEvalPlotPcaScatterAnnotatekmeansSize by ImageSizeStorageItem("tomographyDrgnEvalPlotPcaScatterAnnotatekmeansSize")
	var tomographyDrgnEvalPlotPcaHexbinAnnotatekmeansSize by ImageSizeStorageItem("tomographyDrgnEvalPlotPcaHexbinAnnotatekmeansSize")
	var tomographyDrgnEvalPlotTomogramLabelDistributionSize by ImageSizeStorageItem("tomographyDrgnEvalPlotTomogramLabelDistributionSize")
	var tomographyDrgnEvalPlotUmapHexbinAnnotatepcaSize by ImageSizeStorageItem("tomographyDrgnEvalPlotUmapHexbinAnnotatepcaSize")
	var tomographyDrgnEvalPlotUmapScatterAnnotatepcaSize by ImageSizeStorageItem("tomographyDrgnEvalPlotUmapScatterAnnotatepcaSize")
	var tomographyDrgnEvalPlotPcaHexbinAnnotatepcaSize by ImageSizeStorageItem("tomographyDrgnEvalPlotPcaHexbinAnnotatepcaSize")
	var tomographyDrgnEvalPlotPcaScatterAnnotatepcaSize by ImageSizeStorageItem("tomographyDrgnEvalPlotPcaScatterAnnotatepcaSize")
	var tomographyDrgnEvalPlotUmapColorlatentpcaSize by ImageSizeStorageItem("tomographyDrgnEvalPlotUmapColorlatentpcaSize")
	var tomographyDrgnEvalClassSize by ImageSizeStorageItem("tomographyDrgnEvalClassSize")
	var tomographyDrgnEvalVolsPlotUmapScatterSubplotkmeanslabelSize by ImageSizeStorageItem("tomographyDrgnEvalPlotVolsUmapScatterSubplotkmeanslabelSize")
	var tomographyDrgnEvalVolsPlotUmapScatterColorkmeanslabelSize by ImageSizeStorageItem("tomographyDrgnEvalVolsPlotUmapScatterColorkmeanslabelSize")
	var tomographyDrgnEvalVolsPlotUmapScatterAnnotatekmeansSize by ImageSizeStorageItem("tomographyDrgnEvalVolsPlotUmapScatterAnnotatekmeansSize")
	var tomographyDrgnEvalVolsPlotUmapHexbinAnnotatekmeansSize by ImageSizeStorageItem("tomographyDrgnEvalVolsPlotUmapHexbinAnnotatekmeansSize")
	var tomographyDrgnEvalVolsPlotPcaScatterSubplotkmeanslabelSize by ImageSizeStorageItem("tomographyDrgnEvalVolsPlotPcaScatterSubplotkmeanslabelSize")
	var tomographyDrgnEvalVolsPlotPcaScatterClorkmeanslabelSize by ImageSizeStorageItem("tomographyDrgnEvalVolsPlotPcaScatterClorkmeanslabelSize")
	var tomographyDrgnEvalVolsPlotPcaScatterColorkmeanslabelSize by ImageSizeStorageItem("tomographyDrgnEvalVolsPlotPcaScatterColorkmeanslabelSize")
	var tomographyDrgnEvalVolsPlotPcaScatterAnnotatekmeansSize by ImageSizeStorageItem("tomographyDrgnEvalVolsPlotPcaScatterAnnotatekmeansSize")
	var tomographyDrgnEvalVolsPlotPcaHexbinAnnotatekmeansSize by ImageSizeStorageItem("tomographyDrgnEvalVolsPlotPcaHexbinAnnotatekmeansSize")
	var tomographyDrgnEvalVolsPlotTomogramLabelDistributionSize by ImageSizeStorageItem("tomographyDrgnEvalVolsPlotTomogramLabelDistributionSize")
	var tomographyDrgnEvalVolsPlotUmapHexbinAnnotatepcaSize by ImageSizeStorageItem("tomographyDrgnEvalVolsPlotUmapHexbinAnnotatepcaSize")
	var tomographyDrgnEvalVolsPlotUmapScatterAnnotatepcaSize by ImageSizeStorageItem("tomographyDrgnEvalVolsPlotUmapScatterAnnotatepcaSize")
	var tomographyDrgnEvalVolsPlotPcaHexbinAnnotatepcaSize by ImageSizeStorageItem("tomographyDrgnEvalVolsPlotPcaHexbinAnnotatepcaSize")
	var tomographyDrgnEvalVolsPlotPcaScatterAnnotatepcaSize by ImageSizeStorageItem("tomographyDrgnEvalVolsPlotPcaScatterAnnotatepcaSize")
	var tomographyDrgnEvalVolsPlotUmapColorlatentpcaSize by ImageSizeStorageItem("tomographyDrgnEvalVolsPlotUmapColorlatentpcaSize")
	var tomographyDrgnEvalVolsClassSize by ImageSizeStorageItem("tomographyDrgnEvalVolsClassSize")
	var singleParticleDrgnPlotUmapScatterSubplotkmeanslabelSize by ImageSizeStorageItem("singleParticleDrgnPlotUmapScatterSubplotkmeanslabelSize")
	var singleParticleDrgnPlotUmapHexbinSize by ImageSizeStorageItem("singleParticleDrgnPlotUmapHexbinSize")
	var singleParticleDrgnPlotUmapMarginalsSize by ImageSizeStorageItem("singleParticleDrgnPlotUmapMarginalsSize")
	var singleParticleDrgnPlotUmapSize by ImageSizeStorageItem("singleParticleDrgnPlotUmapSize")
	var singleParticleDrgnPlotPcaHexbinSize by ImageSizeStorageItem("singleParticleDrgnPlotPcaHexbinSize")
	var singleParticleDrgnPlotPcaMarginalsSize by ImageSizeStorageItem("singleParticleDrgnPlotPcaMarginalsSize")
	var singleParticleDrgnPlotPcaSize by ImageSizeStorageItem("singleParticleDrgnPlotPcaSize")
	var singleParticleDrgnPlotUmapTraversalSize by ImageSizeStorageItem("singleParticleDrgnPlotUmapTraversalSize")
	var singleParticleDrgnPlotUmapTraversalConnectedSize by ImageSizeStorageItem("singleParticleDrgnPlotUmapTraversalConnectedSize")
	var singleParticleDrgnPlotPcaTraversalSize by ImageSizeStorageItem("singleParticleDrgnPlotPcaTraversalSize")
	var singleParticleDrgnPlotPcaHexbinTraversalSize by ImageSizeStorageItem("singleParticleDrgnPlotPcaHexbinTraversalSize")
	var singleParticleDrgnPlotUmapColorlatentpcaSize by ImageSizeStorageItem("singleParticleDrgnPlotUmapColorlatentpcaSize")
	var singleParticleDrgnClassSize by ImageSizeStorageItem("singleParticleDrgnClassSize")
	var Tomography3DAVGClassSize by ImageSizeStorageItem("Tomography3DAVGClassSize")
	var projectViewTabIndex by IntStorageItem("projectViewTabIndex")
	var projectJobsPanelWidth by IntStorageItem("projectJobsPanelWidth")
	/** When false, the dashboard's running-jobs sidebar is collapsed. Null/true means expanded. */
	var dashboardRunningJobsPanelOpen by BoolStorageItem("dashboardRunningJobsPanelOpen")
	/** Copy/import/export rows the user has not closed. */
	var openProjectTransfers by StringStorageItem("openProjectTransfers")
	/** Copy/import/export rows the user closed, so a later update cannot put them back. */
	var closedTransferIds by StringSetStorageItem("closedTransferIds")
	/** When false, the sessions page's running-sessions sidebar is collapsed. Null/true means expanded. */
	var sessionsRunningPanelOpen by BoolStorageItem("sessionsRunningPanelOpen")
	var dockedLogsPanelHeight by IntStorageItem("dockedLogsPanelHeight")
	/** When true, job logs open expanded over the main area; when false/null, tucked into the bottom dock. */
	var clusterJobLogsExpanded by BoolStorageItem("clusterJobLogsExpanded")
	/** When true, the logs dock shows two side-by-side panes; when false/null, a single pane. */
	var clusterJobLogsSplit by BoolStorageItem("clusterJobLogsSplit")
	/** Percent of the split logs dock's width given to the first pane. */
	var dockedLogsSplitPercent by IntStorageItem("dockedLogsSplitPercent")

	// NOTE: key suffix bumped to v2 after the Number/Name column split so stale saved
	// widths (from the old column layout) are discarded and the new defaults apply.
	/** Comma-separated pixel widths for dashboard projects list columns. */
	var dashboardListColumnWidths by StringStorageItem("dashboardListColumnWidthsV2")
	/** Comma-separated pixel widths for sessions list columns. */
	var sessionsListColumnWidths by StringStorageItem("sessionsListColumnWidthsV2")
	/** Comma-separated pixel widths for project blocks list columns. */
	var blocksListColumnWidths by StringStorageItem("blocksListColumnWidthsV2")
	/** Column sort for the project blocks list and gallery views. */
	var blocksSortOrder by EnumStorageItem("blocksSortOrder", BlocksTable.SortOrder.values())
	/** Ascending/descending for the project blocks sort. Null means use the column default. */
	var blocksSortAscending by BoolStorageItem("blocksSortAscending")
	/** Block type name the blocks list and gallery are filtered to. Null means all types. */
	var blocksTypeFilter by StringStorageItem("blocksTypeFilter")
	/** Block state id the blocks list and gallery are filtered to. Null means all states. */
	var blocksStateFilter by StringStorageItem("blocksStateFilter")

	/**
	 * Bumped whenever [blocksSortOrder], [blocksSortAscending], [blocksTypeFilter] or
	 * [blocksStateFilter] change. List/Gallery use this to skip sync work when switching
	 * views with no filter changes.
	 */
	var blocksFilterRevision: Int = 0
		private set
	fun noteBlocksFilterChanged() {
		blocksFilterRevision++
	}

	/** [stored] if it's still one of [options], otherwise "" — the "all" choice. */
	fun blocksFilterValue(stored: String?, options: List<Pair<String, String>>): String =
		stored?.takeIf { value -> options.any { it.first == value } } ?: ""
}
