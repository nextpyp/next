package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.nodes.NodeConfigs
import edu.duke.bartesaghi.micromon.nodes.SvaFamily
import edu.duke.bartesaghi.micromon.nodes.Tomography3DAVGNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyClassSelectionNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyCoarseRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyInitialRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyNewCoarseRefinementNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyPickingNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyReferenceBasedRefinementNodeConfig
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

	test("classification feeds refine and the reconstruction family, not Class Selection") {
		compatible(TomographySvaClassifyNodeConfig, TomographySvaRefineNodeConfig) shouldBe true
		compatible(TomographySvaClassifyNodeConfig, TomographyReferenceFreeRefinementNodeConfig) shouldBe true
		compatible(TomographySvaClassifyNodeConfig, TomographyInitialRefinementNodeConfig) shouldBe true
		compatible(TomographySvaClassifyNodeConfig, TomographyReferenceBasedRefinementNodeConfig) shouldBe true
		compatible(TomographySvaClassifyNodeConfig, TomographyClassSelectionNodeConfig) shouldBe false
		compatible(TomographySvaClassifyNodeConfig, TomographyCoarseRefinementNodeConfig) shouldBe false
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

	test("refine and mra stay in the SVA cycle") {
		compatible(TomographySvaRefineNodeConfig, TomographySvaMraNodeConfig) shouldBe true
		compatible(TomographySvaMraNodeConfig, TomographySvaClassifyNodeConfig) shouldBe true
		compatible(TomographySvaRefineNodeConfig, TomographyClassSelectionNodeConfig) shouldBe false
		compatible(TomographySvaMraNodeConfig, TomographyReferenceFreeRefinementNodeConfig) shouldBe false
		compatible(TomographySvaRefineNodeConfig, TomographyCoarseRefinementNodeConfig) shouldBe false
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
