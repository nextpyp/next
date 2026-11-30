package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.nodes.TomographyFlexibleRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyFineRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyDrgnFilteringNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyDrgnTrainNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleClass2dRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleClass3dSelectionNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleClassSelectionNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleCoarseRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleDrgnNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleFineRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleFlexibleRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleHelixInimodel2dNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleHelixToolboxNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleInitialRefineRelionNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleImageHandlerNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleMaskingNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleMcoreRefineNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticlePickingNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticlePostprocessingNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionClass3dNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionExtractNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionCtfRefineNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionPolishNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SingleParticleStackHandlerNodeConfig
import edu.duke.bartesaghi.micromon.nodes.SvaFamily
import edu.duke.bartesaghi.micromon.nodes.Tomography3DAVGNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyClass3dSelectionNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyClassSelectionNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyCoarseRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyInitialRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyNewCoarseRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyInitialRefineRelionNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyMcoreRefineNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyPickingNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyPreprocessingNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyReferenceBasedRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyRelionClass3dNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyRelionRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyStackExtractNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographySubvolExtractNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyReferenceFreeRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographySvaCenterNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographySvaClassifyNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographySvaMraNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographySvaRefineNodeConfig
import edu.duke.bartesaghi.micromon.jobs.forceUnrun
import edu.duke.bartesaghi.micromon.services.JobArgs
import edu.duke.bartesaghi.micromon.services.TomographyClassSelectionClasses
import edu.duke.bartesaghi.micromon.services.TomographySvaArgs
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestSvaFamily : FunSpec({

	test("formatClassSelection puts the reference first") {
		SvaFamily.formatClassSelection(listOf(3, 1, 5, 2), referenceClassNum = 5) shouldBe "5,1,2,3"
	}

	test("formatClassSelection keeps a lone reference") {
		SvaFamily.formatClassSelection(listOf(4), referenceClassNum = 4) shouldBe "4"
	}

	test("formatClassSelection falls back to the lowest included class") {
		SvaFamily.formatClassSelection(listOf(2, 1), referenceClassNum = 9) shouldBe "1,2"
	}

	test("parseClassSelection returns sorted ids and the reference") {
		SvaFamily.parseClassSelection("5,1,3") shouldBe (listOf(1, 3, 5) to 5)
		SvaFamily.parseClassSelection("4") shouldBe (listOf(4) to 4)
		SvaFamily.parseClassSelection("") shouldBe (emptyList<Int>() to null)
	}

	test("parseClassSelectionOrder keeps the reference-first file order") {
		SvaFamily.parseClassSelectionOrder("8,4,5,6,9,10") shouldBe listOf(8, 4, 5, 6, 9, 10)
	}

	test("refinedFileIndex maps original class ids onto compacted refine averages") {
		val order = listOf(8, 4, 5, 6, 9, 10)
		SvaFamily.refinedFileIndex(8, order) shouldBe 0
		SvaFamily.refinedFileIndex(4, order) shouldBe 1
		SvaFamily.refinedFileIndex(10, order) shouldBe 5
		SvaFamily.refinedFileIndex(3, emptyList()) shouldBe 2
	}

	test("galleryIterations uses only the classify block iteration") {
		TomographyClassSelectionClasses("job", 4, 2, displayIteration = 2)
			.galleryIterations() shouldBe listOf(2)
		TomographyClassSelectionClasses("job", 10, 3)
			.galleryIterations() shouldBe listOf(1, 2, 3)
	}

	test("compactedClassNums maps a refine include set onto refined file indices") {
		val order = listOf(8, 4, 5, 6, 9, 10)
		SvaFamily.compactedClassNums(listOf(4, 5, 8, 9), order) shouldBe listOf(1, 2, 3, 5)
		SvaFamily.compactedClassNums(listOf(1, 3, 5), emptyList()) shouldBe listOf(1, 3, 5)
	}

	test("STA centering only follows Sub-volume Extraction") {
		feeds(TomographySubvolExtractNodeConfig, TomographySvaCenterNodeConfig) shouldBe true
		feeds(TomographyPickingNodeConfig, TomographySvaCenterNodeConfig) shouldBe false
		feeds(TomographyStackExtractNodeConfig, TomographySvaCenterNodeConfig) shouldBe false
		feeds(TomographyReferenceFreeRefinementNodeConfig, TomographySvaCenterNodeConfig) shouldBe false
		feeds(TomographyReferenceBasedRefinementNodeConfig, TomographySvaCenterNodeConfig) shouldBe false
		feeds(TomographySvaMraNodeConfig, TomographySvaCenterNodeConfig) shouldBe false
		feeds(TomographyPreprocessingNodeConfig, TomographySvaCenterNodeConfig) shouldBe false
	}

	test("Sub-volume Extraction only feeds STA centering") {
		feeds(TomographySubvolExtractNodeConfig, TomographySvaCenterNodeConfig) shouldBe true
		feeds(TomographySubvolExtractNodeConfig, TomographySvaClassifyNodeConfig) shouldBe false
		feeds(TomographySubvolExtractNodeConfig, TomographySvaRefineNodeConfig) shouldBe false
		feeds(TomographySubvolExtractNodeConfig, TomographyReferenceFreeRefinementNodeConfig) shouldBe false
		feeds(TomographySubvolExtractNodeConfig, TomographyInitialRefinementNodeConfig) shouldBe false
		feeds(TomographySubvolExtractNodeConfig, TomographyReferenceBasedRefinementNodeConfig) shouldBe false
		feeds(TomographySubvolExtractNodeConfig, Tomography3DAVGNodeConfig) shouldBe false
		feeds(TomographySubvolExtractNodeConfig, TomographyStackExtractNodeConfig) shouldBe false
		feeds(TomographySubvolExtractNodeConfig, TomographySubvolExtractNodeConfig) shouldBe false
		feeds(TomographySubvolExtractNodeConfig, TomographyInitialRefineRelionNodeConfig) shouldBe false
		feeds(TomographySubvolExtractNodeConfig, TomographyRelionRefinementNodeConfig) shouldBe false
		feeds(TomographySubvolExtractNodeConfig, TomographyRelionClass3dNodeConfig) shouldBe false
		feeds(TomographySubvolExtractNodeConfig, TomographyCoarseRefinementNodeConfig) shouldBe false
		feeds(TomographySubvolExtractNodeConfig, TomographyClassSelectionNodeConfig) shouldBe false
	}

	test("centering only feeds classification and the reconstruction family") {
		compatible(TomographySvaCenterNodeConfig, TomographySvaClassifyNodeConfig) shouldBe true
		compatible(TomographySvaCenterNodeConfig, TomographyReferenceFreeRefinementNodeConfig) shouldBe true
		compatible(TomographySvaCenterNodeConfig, TomographyInitialRefinementNodeConfig) shouldBe true
		compatible(TomographySvaCenterNodeConfig, TomographyReferenceBasedRefinementNodeConfig) shouldBe true
		compatible(TomographySvaCenterNodeConfig, TomographySvaCenterNodeConfig) shouldBe false
		compatible(TomographySvaCenterNodeConfig, TomographySvaRefineNodeConfig) shouldBe false
		compatible(TomographySvaCenterNodeConfig, TomographySvaMraNodeConfig) shouldBe false
		compatible(TomographySvaCenterNodeConfig, TomographyClassSelectionNodeConfig) shouldBe false
		compatible(TomographySvaCenterNodeConfig, TomographyCoarseRefinementNodeConfig) shouldBe false
		compatible(TomographySvaCenterNodeConfig, TomographyNewCoarseRefinementNodeConfig) shouldBe false
	}

	test("classification feeds refine, Class Selection, and the reconstruction family") {
		compatible(TomographySvaClassifyNodeConfig, TomographySvaRefineNodeConfig) shouldBe true
		compatible(TomographySvaClassifyNodeConfig, TomographyReferenceFreeRefinementNodeConfig) shouldBe true
		compatible(TomographySvaClassifyNodeConfig, TomographyInitialRefinementNodeConfig) shouldBe true
		compatible(TomographySvaClassifyNodeConfig, TomographyReferenceBasedRefinementNodeConfig) shouldBe true
		compatible(TomographySvaClassifyNodeConfig, TomographyClassSelectionNodeConfig) shouldBe true
		SvaFamily.isClassifyDownstream(TomographyClassSelectionNodeConfig.ID) shouldBe true
		compatible(TomographySvaClassifyNodeConfig, TomographyCoarseRefinementNodeConfig) shouldBe false
		// only classification feeds Class Selection; refinement and MRA do not
		compatible(TomographySvaRefineNodeConfig, TomographyClassSelectionNodeConfig) shouldBe false
		compatible(TomographySvaMraNodeConfig, TomographyClassSelectionNodeConfig) shouldBe false
	}

	test("legacy SVA only feeds class selection, reconstruction, itself, and native refinements") {
		compatible(Tomography3DAVGNodeConfig, TomographyClassSelectionNodeConfig) shouldBe true
		compatible(Tomography3DAVGNodeConfig, TomographyReferenceFreeRefinementNodeConfig) shouldBe true
		compatible(Tomography3DAVGNodeConfig, Tomography3DAVGNodeConfig) shouldBe true
		compatible(Tomography3DAVGNodeConfig, TomographyReferenceBasedRefinementNodeConfig) shouldBe true
		compatible(Tomography3DAVGNodeConfig, TomographyInitialRefinementNodeConfig) shouldBe true
		compatible(Tomography3DAVGNodeConfig, TomographySvaCenterNodeConfig) shouldBe false
		compatible(Tomography3DAVGNodeConfig, TomographySvaClassifyNodeConfig) shouldBe false
		compatible(Tomography3DAVGNodeConfig, TomographySvaRefineNodeConfig) shouldBe false
		compatible(Tomography3DAVGNodeConfig, TomographySvaMraNodeConfig) shouldBe false
		compatible(Tomography3DAVGNodeConfig, TomographyCoarseRefinementNodeConfig) shouldBe false
		compatible(Tomography3DAVGNodeConfig, TomographyNewCoarseRefinementNodeConfig) shouldBe false
		compatible(Tomography3DAVGNodeConfig, TomographyPickingNodeConfig) shouldBe false
	}

	test("Continue with no longer offers the legacy SVA block, but its connections stay valid") {
		val offered = TomographyPickingNodeConfig.outputs.flatMap { outData ->
			NodeConfigs.findOfferedConsumers(TomographyPickingNodeConfig, outData).map { it.first.id }
		}
		val compatible = TomographyPickingNodeConfig.outputs.flatMap { outData ->
			NodeConfigs.findCompatibleConsumers(TomographyPickingNodeConfig, outData).map { it.first.id }
		}
		(Tomography3DAVGNodeConfig.ID in compatible) shouldBe true
		(Tomography3DAVGNodeConfig.ID in offered) shouldBe false
		compatible(Tomography3DAVGNodeConfig, TomographyClassSelectionNodeConfig) shouldBe true
		NodeConfigs.findOfferedConsumers(TomographySvaClassifyNodeConfig, TomographySvaClassifyNodeConfig.outputs.first())
			.any { it.first.id == TomographyClassSelectionNodeConfig.ID } shouldBe true
	}

	test("Class Selection only feeds the reconstruction family") {
		compatible(TomographyClassSelectionNodeConfig, TomographyReferenceFreeRefinementNodeConfig) shouldBe true
		compatible(TomographyClassSelectionNodeConfig, TomographyInitialRefinementNodeConfig) shouldBe true
		compatible(TomographyClassSelectionNodeConfig, TomographyReferenceBasedRefinementNodeConfig) shouldBe true
		compatible(TomographyClassSelectionNodeConfig, TomographySvaCenterNodeConfig) shouldBe false
		compatible(TomographyClassSelectionNodeConfig, TomographySvaClassifyNodeConfig) shouldBe false
		compatible(TomographyClassSelectionNodeConfig, TomographySvaRefineNodeConfig) shouldBe false
		compatible(TomographyClassSelectionNodeConfig, TomographySvaMraNodeConfig) shouldBe false
		compatible(TomographyClassSelectionNodeConfig, TomographyClassSelectionNodeConfig) shouldBe false
		compatible(TomographyClassSelectionNodeConfig, Tomography3DAVGNodeConfig) shouldBe false
		compatible(TomographyClassSelectionNodeConfig, TomographyCoarseRefinementNodeConfig) shouldBe false
		compatible(TomographyClassSelectionNodeConfig, TomographyNewCoarseRefinementNodeConfig) shouldBe false
		compatible(TomographyClassSelectionNodeConfig, TomographyPickingNodeConfig) shouldBe false
		feeds(TomographyClassSelectionNodeConfig, TomographyStackExtractNodeConfig) shouldBe false
		feeds(TomographyClassSelectionNodeConfig, TomographySubvolExtractNodeConfig) shouldBe false
	}

	test("Relion 3D and M-core feed masking and post-processing") {
		for (parent in listOf(
			SingleParticleRelionRefinementNodeConfig,
			TomographyRelionRefinementNodeConfig,
			TomographyMcoreRefineNodeConfig,
			SingleParticleMcoreRefineNodeConfig,
		)) {
			feeds(parent, SingleParticleMaskingNodeConfig) shouldBe true
			feeds(parent, SingleParticlePostprocessingNodeConfig) shouldBe true
		}
		feeds(SingleParticleRelionClass3dNodeConfig, SingleParticleMaskingNodeConfig) shouldBe true
		feeds(TomographyRelionClass3dNodeConfig, SingleParticleMaskingNodeConfig) shouldBe true
		feeds(SingleParticleInitialRefineRelionNodeConfig, SingleParticleMaskingNodeConfig) shouldBe true
		feeds(TomographyInitialRefineRelionNodeConfig, SingleParticleMaskingNodeConfig) shouldBe true
		feeds(SingleParticleRelionClass3dNodeConfig, SingleParticlePostprocessingNodeConfig) shouldBe false
		feeds(TomographyRelionClass3dNodeConfig, SingleParticlePostprocessingNodeConfig) shouldBe false
		feeds(SingleParticleInitialRefineRelionNodeConfig, SingleParticlePostprocessingNodeConfig) shouldBe false
		feeds(TomographyInitialRefineRelionNodeConfig, SingleParticlePostprocessingNodeConfig) shouldBe false
		feeds(SingleParticleRelionPolishNodeConfig, SingleParticleMaskingNodeConfig) shouldBe false
		feeds(TomographyPickingNodeConfig, SingleParticlePostprocessingNodeConfig) shouldBe false
	}

	test("stack operations accepts the same parents as map operations") {
		for (parent in NodeConfigs.nodes) {
			feeds(parent, SingleParticleStackHandlerNodeConfig) shouldBe
				feeds(parent, SingleParticleImageHandlerNodeConfig)
		}
	}

	test("stack operations feeds the same downstream blocks as class selection") {
		for (consumer in NodeConfigs.nodes) {
			if (consumer == SingleParticleStackHandlerNodeConfig) {
				feeds(SingleParticleStackHandlerNodeConfig, consumer) shouldBe false
			} else {
				feeds(SingleParticleStackHandlerNodeConfig, consumer) shouldBe
					feeds(SingleParticleClassSelectionNodeConfig, consumer)
			}
		}
	}

	test("map operations has no downstream connections") {
		for (consumer in NodeConfigs.nodes) {
			feeds(SingleParticleImageHandlerNodeConfig, consumer) shouldBe false
		}
	}

	test("helix toolbox accepts the same parents as map operations") {
		for (parent in NodeConfigs.nodes) {
			feeds(parent, SingleParticleHelixToolboxNodeConfig) shouldBe
				feeds(parent, SingleParticleImageHandlerNodeConfig)
		}
	}

	test("helix toolbox has no downstream connections") {
		for (consumer in NodeConfigs.nodes) {
			feeds(SingleParticleHelixToolboxNodeConfig, consumer) shouldBe false
		}
	}

	test("map operations accepts the same parents as masking") {
		for (parent in listOf(
			SingleParticleRelionRefinementNodeConfig,
			TomographyRelionRefinementNodeConfig,
			TomographyMcoreRefineNodeConfig,
			SingleParticleMcoreRefineNodeConfig,
			SingleParticleRelionClass3dNodeConfig,
			TomographyRelionClass3dNodeConfig,
			SingleParticleInitialRefineRelionNodeConfig,
			TomographyInitialRefineRelionNodeConfig,
		)) {
			feeds(parent, SingleParticleImageHandlerNodeConfig) shouldBe true
		}
		feeds(SingleParticleRelionPolishNodeConfig, SingleParticleImageHandlerNodeConfig) shouldBe false
		feeds(TomographyPickingNodeConfig, SingleParticleImageHandlerNodeConfig) shouldBe false
		feeds(SingleParticleHelixInimodel2dNodeConfig, SingleParticleImageHandlerNodeConfig) shouldBe true
		feeds(SingleParticleHelixInimodel2dNodeConfig, SingleParticleMaskingNodeConfig) shouldBe false
		feeds(SingleParticleHelixInimodel2dNodeConfig, SingleParticlePostprocessingNodeConfig) shouldBe false
	}

	test("M-core follows Relion refinement or another M-core (SPA and tomo)") {
		feeds(TomographyRelionRefinementNodeConfig, TomographyMcoreRefineNodeConfig) shouldBe true
		feeds(TomographyMcoreRefineNodeConfig, TomographyMcoreRefineNodeConfig) shouldBe true
		feeds(TomographyInitialRefineRelionNodeConfig, TomographyMcoreRefineNodeConfig) shouldBe false
		feeds(TomographyRelionClass3dNodeConfig, TomographyMcoreRefineNodeConfig) shouldBe false
		feeds(TomographyMcoreRefineNodeConfig, TomographyRelionRefinementNodeConfig) shouldBe false

		feeds(SingleParticleRelionRefinementNodeConfig, SingleParticleMcoreRefineNodeConfig) shouldBe true
		feeds(SingleParticleMcoreRefineNodeConfig, SingleParticleMcoreRefineNodeConfig) shouldBe true
		for (parent in listOf(
			SingleParticleInitialRefineRelionNodeConfig,
			SingleParticleRelionClass3dNodeConfig,
			SingleParticleClass3dSelectionNodeConfig,
			SingleParticleRelionCtfRefineNodeConfig,
			SingleParticleRelionPolishNodeConfig,
			SingleParticleHelixInimodel2dNodeConfig,
			SingleParticleRelionExtractNodeConfig,
			SingleParticleClassSelectionNodeConfig,
			SingleParticleStackHandlerNodeConfig,
			SingleParticlePickingNodeConfig,
			TomographyRelionRefinementNodeConfig,
			TomographyMcoreRefineNodeConfig,
		)) {
			feeds(parent, SingleParticleMcoreRefineNodeConfig) shouldBe false
		}
		feeds(SingleParticleRelionRefinementNodeConfig, TomographyMcoreRefineNodeConfig) shouldBe false

		// SPA M-core feeds another M-core and the map tools only
		val spaMcoreConsumers = NodeConfigs.nodes
			.filter { feeds(SingleParticleMcoreRefineNodeConfig, it) }
			.map { it.id }
			.toSet()
		spaMcoreConsumers shouldBe setOf(
			SingleParticleMcoreRefineNodeConfig.ID,
			SingleParticleMaskingNodeConfig.ID,
			SingleParticlePostprocessingNodeConfig.ID,
			SingleParticleImageHandlerNodeConfig.ID,
			SingleParticleHelixToolboxNodeConfig.ID,
			SingleParticleStackHandlerNodeConfig.ID,
		)
	}

	test("tomoDRGN (train-vae) only follows Particle Stack Extraction") {
		feeds(TomographyStackExtractNodeConfig, TomographyDrgnTrainNodeConfig) shouldBe true
		feeds(TomographyReferenceFreeRefinementNodeConfig, TomographyDrgnTrainNodeConfig) shouldBe false
		feeds(TomographyNewCoarseRefinementNodeConfig, TomographyDrgnTrainNodeConfig) shouldBe false
		feeds(TomographyInitialRefinementNodeConfig, TomographyDrgnTrainNodeConfig) shouldBe false
		feeds(TomographyReferenceBasedRefinementNodeConfig, TomographyDrgnTrainNodeConfig) shouldBe false
		feeds(TomographyFineRefinementNodeConfig, TomographyDrgnTrainNodeConfig) shouldBe false
		feeds(TomographyFlexibleRefinementNodeConfig, TomographyDrgnTrainNodeConfig) shouldBe false
		feeds(TomographyCoarseRefinementNodeConfig, TomographyDrgnTrainNodeConfig) shouldBe false
		feeds(TomographyRelionRefinementNodeConfig, TomographyDrgnTrainNodeConfig) shouldBe false
		feeds(TomographyDrgnFilteringNodeConfig, TomographyDrgnTrainNodeConfig) shouldBe false
	}

	test("Particle Stack Extraction only feeds tomography Relion blocks and tomoDRGN") {
		feeds(TomographyStackExtractNodeConfig, TomographyInitialRefineRelionNodeConfig) shouldBe true
		feeds(TomographyStackExtractNodeConfig, TomographyRelionClass3dNodeConfig) shouldBe true
		feeds(TomographyStackExtractNodeConfig, TomographyRelionRefinementNodeConfig) shouldBe true
		feeds(TomographyStackExtractNodeConfig, TomographyMcoreRefineNodeConfig) shouldBe false
		feeds(TomographyStackExtractNodeConfig, TomographySvaCenterNodeConfig) shouldBe false
		feeds(TomographyStackExtractNodeConfig, TomographyReferenceFreeRefinementNodeConfig) shouldBe false
		feeds(TomographyStackExtractNodeConfig, TomographyInitialRefinementNodeConfig) shouldBe false
		feeds(TomographyStackExtractNodeConfig, TomographyReferenceBasedRefinementNodeConfig) shouldBe false
		feeds(TomographyStackExtractNodeConfig, TomographyNewCoarseRefinementNodeConfig) shouldBe false
		feeds(TomographyStackExtractNodeConfig, Tomography3DAVGNodeConfig) shouldBe false
		feeds(TomographyStackExtractNodeConfig, TomographySubvolExtractNodeConfig) shouldBe false
		feeds(TomographyStackExtractNodeConfig, TomographyStackExtractNodeConfig) shouldBe false
		feeds(TomographyStackExtractNodeConfig, TomographyCoarseRefinementNodeConfig) shouldBe false
		feeds(TomographyPickingNodeConfig, TomographyRelionRefinementNodeConfig) shouldBe false
		feeds(TomographyPickingNodeConfig, TomographyInitialRefineRelionNodeConfig) shouldBe false
		feeds(TomographyPickingNodeConfig, TomographyRelionClass3dNodeConfig) shouldBe false
		feeds(Tomography3DAVGNodeConfig, TomographyRelionRefinementNodeConfig) shouldBe false
	}

	test("refine and mra stay in the SVA cycle") {
		compatible(TomographySvaRefineNodeConfig, TomographySvaMraNodeConfig) shouldBe true
		compatible(TomographySvaMraNodeConfig, TomographySvaClassifyNodeConfig) shouldBe true
		compatible(TomographySvaRefineNodeConfig, TomographyClassSelectionNodeConfig) shouldBe false
		compatible(TomographySvaMraNodeConfig, TomographyReferenceFreeRefinementNodeConfig) shouldBe false
		compatible(TomographySvaRefineNodeConfig, TomographyCoarseRefinementNodeConfig) shouldBe false
	}

	test("SPA native refinements do not feed 2D Classification, Class Selection, or Relion 3D initial reference") {
		feeds(SingleParticleCoarseRefinementNodeConfig, SingleParticleClass2dRefinementNodeConfig) shouldBe false
		feeds(SingleParticleCoarseRefinementNodeConfig, SingleParticleClassSelectionNodeConfig) shouldBe false
		feeds(SingleParticleCoarseRefinementNodeConfig, SingleParticleInitialRefineRelionNodeConfig) shouldBe false
		feeds(SingleParticleFineRefinementNodeConfig, SingleParticleClass2dRefinementNodeConfig) shouldBe false
		feeds(SingleParticleFineRefinementNodeConfig, SingleParticleClassSelectionNodeConfig) shouldBe false
		feeds(SingleParticleFineRefinementNodeConfig, SingleParticleInitialRefineRelionNodeConfig) shouldBe false
		feeds(SingleParticleFlexibleRefinementNodeConfig, SingleParticleClass2dRefinementNodeConfig) shouldBe false
		feeds(SingleParticleFlexibleRefinementNodeConfig, SingleParticleClassSelectionNodeConfig) shouldBe false
		feeds(SingleParticleFlexibleRefinementNodeConfig, SingleParticleInitialRefineRelionNodeConfig) shouldBe false
		feeds(SingleParticlePickingNodeConfig, SingleParticleClass2dRefinementNodeConfig) shouldBe false
		feeds(SingleParticlePickingNodeConfig, SingleParticleRelionExtractNodeConfig) shouldBe true
		feeds(SingleParticlePickingNodeConfig, SingleParticleInitialRefineRelionNodeConfig) shouldBe false
		feeds(SingleParticlePickingNodeConfig, SingleParticleRelionClass3dNodeConfig) shouldBe false
		feeds(SingleParticlePickingNodeConfig, SingleParticleRelionRefinementNodeConfig) shouldBe false
		feeds(SingleParticlePickingNodeConfig, SingleParticleClassSelectionNodeConfig) shouldBe false
	}

	test("SPA Particle Extraction sits between picking or Class Selection and 2D Classification") {
		feeds(SingleParticlePickingNodeConfig, SingleParticleRelionExtractNodeConfig) shouldBe true
		feeds(SingleParticleClassSelectionNodeConfig, SingleParticleRelionExtractNodeConfig) shouldBe true
		feeds(SingleParticleRelionExtractNodeConfig, SingleParticleClass2dRefinementNodeConfig) shouldBe true
		feeds(SingleParticleRelionExtractNodeConfig, SingleParticleInitialRefineRelionNodeConfig) shouldBe true
		feeds(SingleParticleRelionExtractNodeConfig, SingleParticleRelionClass3dNodeConfig) shouldBe true
		feeds(SingleParticleRelionExtractNodeConfig, SingleParticleRelionRefinementNodeConfig) shouldBe true
		feeds(SingleParticleRelionExtractNodeConfig, SingleParticleRelionCtfRefineNodeConfig) shouldBe false
		feeds(SingleParticleClass2dRefinementNodeConfig, SingleParticleRelionExtractNodeConfig) shouldBe false
		feeds(SingleParticleRelionRefinementNodeConfig, SingleParticleRelionExtractNodeConfig) shouldBe true
		feeds(SingleParticleRelionClass3dNodeConfig, SingleParticleRelionExtractNodeConfig) shouldBe true
		feeds(SingleParticleClass3dSelectionNodeConfig, SingleParticleRelionExtractNodeConfig) shouldBe true
		feeds(SingleParticleRelionCtfRefineNodeConfig, SingleParticleRelionExtractNodeConfig) shouldBe true
		feeds(SingleParticleRelionPolishNodeConfig, SingleParticleRelionExtractNodeConfig) shouldBe false
	}

	test("SPA Particle Extraction follows native refinements") {
		feeds(SingleParticleCoarseRefinementNodeConfig, SingleParticleRelionExtractNodeConfig) shouldBe true
		feeds(SingleParticleFineRefinementNodeConfig, SingleParticleRelionExtractNodeConfig) shouldBe true
		feeds(SingleParticleFlexibleRefinementNodeConfig, SingleParticleRelionExtractNodeConfig) shouldBe true
		// native refinements still feed each other
		feeds(SingleParticleCoarseRefinementNodeConfig, SingleParticleCoarseRefinementNodeConfig) shouldBe true
		feeds(SingleParticleCoarseRefinementNodeConfig, SingleParticleFineRefinementNodeConfig) shouldBe true
	}

	test("cryoDRGN only follows SPA Particle Extraction") {
		feeds(SingleParticleRelionExtractNodeConfig, SingleParticleDrgnNodeConfig) shouldBe true
		feeds(SingleParticleCoarseRefinementNodeConfig, SingleParticleDrgnNodeConfig) shouldBe false
		feeds(SingleParticleFineRefinementNodeConfig, SingleParticleDrgnNodeConfig) shouldBe false
		feeds(SingleParticleFlexibleRefinementNodeConfig, SingleParticleDrgnNodeConfig) shouldBe false
		feeds(SingleParticleRelionRefinementNodeConfig, SingleParticleDrgnNodeConfig) shouldBe false
		feeds(SingleParticleRelionClass3dNodeConfig, SingleParticleDrgnNodeConfig) shouldBe false
		feeds(SingleParticleClassSelectionNodeConfig, SingleParticleDrgnNodeConfig) shouldBe false
		feeds(SingleParticlePickingNodeConfig, SingleParticleDrgnNodeConfig) shouldBe false
	}

	test("3D Class Selection follows Relion 3D classification and feeds refinement, classification, or extraction") {
		feeds(SingleParticleRelionClass3dNodeConfig, SingleParticleClass3dSelectionNodeConfig) shouldBe true
		feeds(SingleParticleRelionRefinementNodeConfig, SingleParticleClass3dSelectionNodeConfig) shouldBe false
		feeds(SingleParticleInitialRefineRelionNodeConfig, SingleParticleClass3dSelectionNodeConfig) shouldBe false
		feeds(SingleParticleClass3dSelectionNodeConfig, SingleParticleRelionRefinementNodeConfig) shouldBe true
		feeds(SingleParticleClass3dSelectionNodeConfig, SingleParticleRelionClass3dNodeConfig) shouldBe true
		feeds(SingleParticleClass3dSelectionNodeConfig, SingleParticleRelionExtractNodeConfig) shouldBe true
		feeds(SingleParticleClass3dSelectionNodeConfig, SingleParticleRelionCtfRefineNodeConfig) shouldBe false
		feeds(SingleParticleClass3dSelectionNodeConfig, SingleParticleRelionPolishNodeConfig) shouldBe false
		feeds(SingleParticleClass3dSelectionNodeConfig, SingleParticleClass2dRefinementNodeConfig) shouldBe false
		feeds(SingleParticleClass3dSelectionNodeConfig, SingleParticleInitialRefineRelionNodeConfig) shouldBe false
		feeds(SingleParticleClass3dSelectionNodeConfig, SingleParticleClass3dSelectionNodeConfig) shouldBe false
		feeds(TomographyRelionClass3dNodeConfig, TomographyClass3dSelectionNodeConfig) shouldBe true
		feeds(TomographyRelionRefinementNodeConfig, TomographyClass3dSelectionNodeConfig) shouldBe false
		feeds(TomographyClass3dSelectionNodeConfig, TomographyRelionRefinementNodeConfig) shouldBe true
		feeds(TomographyClass3dSelectionNodeConfig, TomographyRelionClass3dNodeConfig) shouldBe true
		feeds(TomographyClass3dSelectionNodeConfig, TomographyStackExtractNodeConfig) shouldBe true
		feeds(TomographyClass3dSelectionNodeConfig, TomographyMcoreRefineNodeConfig) shouldBe false
		feeds(TomographyRelionRefinementNodeConfig, TomographyStackExtractNodeConfig) shouldBe true
		feeds(TomographyRelionClass3dNodeConfig, TomographyStackExtractNodeConfig) shouldBe true
		feeds(TomographyInitialRefineRelionNodeConfig, TomographyStackExtractNodeConfig) shouldBe false
	}

	test("SPA 2D Classification only feeds another 2D Classification, Class Selection, Map operations, or Stack operations") {
		feeds(SingleParticleClass2dRefinementNodeConfig, SingleParticleClass2dRefinementNodeConfig) shouldBe true
		feeds(SingleParticleClass2dRefinementNodeConfig, SingleParticleClassSelectionNodeConfig) shouldBe true
		feeds(SingleParticleClass2dRefinementNodeConfig, SingleParticleImageHandlerNodeConfig) shouldBe true
		feeds(SingleParticleClass2dRefinementNodeConfig, SingleParticleStackHandlerNodeConfig) shouldBe true
		feeds(SingleParticleClass2dRefinementNodeConfig, SingleParticleMaskingNodeConfig) shouldBe false
		feeds(SingleParticleClass2dRefinementNodeConfig, SingleParticleHelixInimodel2dNodeConfig) shouldBe false
		feeds(SingleParticleClass2dRefinementNodeConfig, SingleParticleRelionRefinementNodeConfig) shouldBe false
		feeds(SingleParticleClass2dRefinementNodeConfig, SingleParticleRelionClass3dNodeConfig) shouldBe false
		feeds(SingleParticleClass2dRefinementNodeConfig, SingleParticleInitialRefineRelionNodeConfig) shouldBe false
		feeds(SingleParticleClass2dRefinementNodeConfig, SingleParticleCoarseRefinementNodeConfig) shouldBe false
		feeds(SingleParticleClass2dRefinementNodeConfig, SingleParticleFineRefinementNodeConfig) shouldBe false
	}

	test("SPA Class Selection feeds 2D Classification and Relion 3D blocks, not another Class Selection") {
		feeds(SingleParticleClassSelectionNodeConfig, SingleParticleClass2dRefinementNodeConfig) shouldBe true
		feeds(SingleParticleClassSelectionNodeConfig, SingleParticleRelionClass3dNodeConfig) shouldBe true
		feeds(SingleParticleClassSelectionNodeConfig, SingleParticleRelionRefinementNodeConfig) shouldBe true
		feeds(SingleParticleClassSelectionNodeConfig, SingleParticleHelixInimodel2dNodeConfig) shouldBe true
		feeds(SingleParticleClassSelectionNodeConfig, SingleParticleInitialRefineRelionNodeConfig) shouldBe true
		feeds(SingleParticleClassSelectionNodeConfig, SingleParticleRelionCtfRefineNodeConfig) shouldBe false
		feeds(SingleParticleClassSelectionNodeConfig, SingleParticleRelionPolishNodeConfig) shouldBe false
		feeds(SingleParticleClassSelectionNodeConfig, SingleParticleRelionExtractNodeConfig) shouldBe true
		feeds(SingleParticleClassSelectionNodeConfig, SingleParticleImageHandlerNodeConfig) shouldBe true
		feeds(SingleParticleClassSelectionNodeConfig, SingleParticleStackHandlerNodeConfig) shouldBe true
		feeds(SingleParticleClassSelectionNodeConfig, SingleParticleMaskingNodeConfig) shouldBe false
		feeds(SingleParticleClassSelectionNodeConfig, SingleParticleClassSelectionNodeConfig) shouldBe false
		feeds(SingleParticleClassSelectionNodeConfig, SingleParticleCoarseRefinementNodeConfig) shouldBe false
		feeds(SingleParticleClassSelectionNodeConfig, SingleParticleFineRefinementNodeConfig) shouldBe false
	}

	test("SPA Relion helical reconstruction feeds Relion refinement and Class3D") {
		feeds(SingleParticleHelixInimodel2dNodeConfig, SingleParticleRelionRefinementNodeConfig) shouldBe true
		feeds(SingleParticleHelixInimodel2dNodeConfig, SingleParticleRelionClass3dNodeConfig) shouldBe true
	}

	test("SPA Relion CTF refine and Polish follow Refine3D and each other") {
		feeds(SingleParticleRelionRefinementNodeConfig, SingleParticleRelionCtfRefineNodeConfig) shouldBe true
		feeds(SingleParticleRelionCtfRefineNodeConfig, SingleParticleRelionPolishNodeConfig) shouldBe true
		feeds(SingleParticleRelionPolishNodeConfig, SingleParticleRelionRefinementNodeConfig) shouldBe true
		feeds(SingleParticleRelionRefinementNodeConfig, SingleParticleRelionPolishNodeConfig) shouldBe true
		feeds(SingleParticleRelionCtfRefineNodeConfig, SingleParticleRelionCtfRefineNodeConfig) shouldBe true
		feeds(SingleParticleRelionPolishNodeConfig, SingleParticleRelionPolishNodeConfig) shouldBe true
		feeds(SingleParticleRelionPolishNodeConfig, SingleParticleRelionCtfRefineNodeConfig) shouldBe true
		feeds(SingleParticleRelionCtfRefineNodeConfig, SingleParticleRelionRefinementNodeConfig) shouldBe true
		feeds(SingleParticleRelionCtfRefineNodeConfig, SingleParticleRelionClass3dNodeConfig) shouldBe true
		feeds(SingleParticleRelionPolishNodeConfig, SingleParticleRelionClass3dNodeConfig) shouldBe true
	}

	test("SPA Relion CTF refine and Polish reject initial, Class3D, helical, Class Selection, and native parents") {
		feeds(SingleParticleInitialRefineRelionNodeConfig, SingleParticleRelionCtfRefineNodeConfig) shouldBe false
		feeds(SingleParticleInitialRefineRelionNodeConfig, SingleParticleRelionPolishNodeConfig) shouldBe false
		feeds(SingleParticleRelionClass3dNodeConfig, SingleParticleRelionCtfRefineNodeConfig) shouldBe false
		feeds(SingleParticleRelionClass3dNodeConfig, SingleParticleRelionPolishNodeConfig) shouldBe false
		feeds(SingleParticleHelixInimodel2dNodeConfig, SingleParticleRelionCtfRefineNodeConfig) shouldBe false
		feeds(SingleParticleHelixInimodel2dNodeConfig, SingleParticleRelionPolishNodeConfig) shouldBe false
		feeds(SingleParticleClass2dRefinementNodeConfig, SingleParticleRelionCtfRefineNodeConfig) shouldBe false
		feeds(SingleParticleClass2dRefinementNodeConfig, SingleParticleRelionPolishNodeConfig) shouldBe false
		feeds(SingleParticleCoarseRefinementNodeConfig, SingleParticleRelionCtfRefineNodeConfig) shouldBe false
		feeds(SingleParticleCoarseRefinementNodeConfig, SingleParticleRelionPolishNodeConfig) shouldBe false
		feeds(SingleParticleFineRefinementNodeConfig, SingleParticleRelionCtfRefineNodeConfig) shouldBe false
		feeds(SingleParticleFineRefinementNodeConfig, SingleParticleRelionPolishNodeConfig) shouldBe false
		feeds(SingleParticleRelionCtfRefineNodeConfig, SingleParticleHelixInimodel2dNodeConfig) shouldBe false
		feeds(SingleParticleRelionPolishNodeConfig, SingleParticleHelixInimodel2dNodeConfig) shouldBe false
		feeds(SingleParticleRelionCtfRefineNodeConfig, SingleParticleInitialRefineRelionNodeConfig) shouldBe false
		feeds(SingleParticleRelionPolishNodeConfig, SingleParticleInitialRefineRelionNodeConfig) shouldBe false
		feeds(SingleParticleRelionCtfRefineNodeConfig, SingleParticleClassSelectionNodeConfig) shouldBe false
		feeds(SingleParticleRelionPolishNodeConfig, SingleParticleClassSelectionNodeConfig) shouldBe false
	}

	test("forceUnrun moves finished args to next when there is no pending set") {
		val args = JobArgs<TomographySvaArgs>()
		args.finished = TomographySvaArgs("finished=true")
		args.forceUnrun()
		args.finished shouldBe null
		args.next shouldBe TomographySvaArgs("finished=true")
	}

	test("forceUnrun drops finished even when next args already exist") {
		val args = JobArgs<TomographySvaArgs>()
		args.finished = TomographySvaArgs("finished=true")
		args.next = TomographySvaArgs("next=true")
		args.unrun()
		args.finished shouldBe TomographySvaArgs("finished=true")
		args.forceUnrun()
		args.finished shouldBe null
		args.next shouldBe TomographySvaArgs("next=true")
	}
})

private fun compatible(outNode: NodeConfig, inNode: NodeConfig): Boolean {
	val outData = outNode.outputs.first()
	val inData = inNode.inputs.firstOrNull { it.type == outData.type } ?: return false
	return NodeConfigs.isCompatibleConnection(outNode, outData, inNode, inData)
}

private fun feeds(outNode: NodeConfig, inNode: NodeConfig): Boolean =
	outNode.outputs.any { outData ->
		NodeConfigs.findCompatibleConsumers(outNode, outData).any { it.first.id == inNode.id }
	}
