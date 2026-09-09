package edu.duke.bartesaghi.micromon.nodes

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe


class TestWorkflowAttach : FunSpec({

	fun block(
		instanceId: String,
		blockId: String,
		parentInstanceId: String? = null,
	) = Workflow.BlockInstance(
		instanceId = instanceId,
		blockId = blockId,
		name = null,
		parentInstanceId = parentInstanceId,
		askArgs = emptyList(),
		argValues = ""
	)

	fun workflow(vararg blocks: Workflow.BlockInstance) = WorkflowData(
		id = "test/1",
		source = WorkflowSource.User,
		owner = null,
		permissions = emptySet(),
		name = "Test",
		tile = "Test",
		description = null,
		type = WorkflowType.SingleParticle,
		blocks = blocks.toList()
	)

	test("a single import root is standalone, not attachable") {
		val wf = workflow(block("raw", SingleParticleRawDataNodeConfig.ID))
		wf.isStandalone() shouldBe true
		wf.isAttachable() shouldBe false
	}

	test("a single processing root is attachable, not standalone") {
		val wf = workflow(block("prep", SingleParticlePurePreprocessingNodeConfig.ID))
		wf.isStandalone() shouldBe false
		wf.isAttachable() shouldBe true
	}

	test("an import root with downstream children stays standalone") {
		val wf = workflow(
			block("raw", SingleParticleRawDataNodeConfig.ID),
			block("prep", SingleParticlePurePreprocessingNodeConfig.ID, parentInstanceId = "raw")
		)
		wf.isStandalone() shouldBe true
		wf.isAttachable() shouldBe false
	}

	test("a processing chain with one root is attachable") {
		val wf = workflow(
			block("prep", SingleParticlePurePreprocessingNodeConfig.ID),
			block("pick", SingleParticlePickingNodeConfig.ID, parentInstanceId = "prep")
		)
		wf.isStandalone() shouldBe false
		wf.isAttachable() shouldBe true
	}

	test("multiple processing roots are neither standalone nor attachable") {
		val wf = workflow(
			block("prep", SingleParticlePurePreprocessingNodeConfig.ID),
			block("pick", SingleParticlePickingNodeConfig.ID)
		)
		wf.isStandalone() shouldBe false
		wf.isAttachable() shouldBe false
	}

	test("multiple import roots are standalone, not attachable") {
		val wf = workflow(
			block("spr", SingleParticleRelionDataNodeConfig.ID),
			block("tomo", TomographyRelionDataNodeConfig.ID)
		)
		wf.isStandalone() shouldBe true
		wf.isAttachable() shouldBe false
	}

	test("mixed import and processing roots are neither standalone nor attachable") {
		val wf = workflow(
			block("raw", SingleParticleRawDataNodeConfig.ID),
			block("prep", SingleParticlePurePreprocessingNodeConfig.ID)
		)
		wf.isStandalone() shouldBe false
		wf.isAttachable() shouldBe false
	}

	test("an empty workflow is neither standalone nor attachable") {
		val wf = workflow()
		wf.isStandalone() shouldBe false
		wf.isAttachable() shouldBe false
	}

	test("preprocessing attaches to raw-data movies, not tilt-series") {
		val wf = workflow(block("prep", SingleParticlePurePreprocessingNodeConfig.ID))
		val movies = SingleParticleRawDataNodeConfig.movies
		val tilts = TomographyRawDataNodeConfig.tiltSeries

		wf.compatibleAttachInput(SingleParticleRawDataNodeConfig, movies)
			.shouldNotBeNull()
			.type shouldBe NodeConfig.Data.Type.Movies

		wf.compatibleAttachInput(TomographyRawDataNodeConfig, tilts).shouldBeNull()
	}

	test("compatibleWith lists only attachable templates for that output") {
		val standalone = workflow(block("raw", SingleParticleRawDataNodeConfig.ID)).copy(id = "s")
		val attachable = workflow(block("prep", SingleParticlePurePreprocessingNodeConfig.ID)).copy(id = "a")
		val multiRoot = workflow(
			block("prep", SingleParticlePurePreprocessingNodeConfig.ID),
			block("pick", SingleParticlePickingNodeConfig.ID)
		).copy(id = "m")

		val matches = listOf(standalone, attachable, multiRoot)
			.compatibleWith(SingleParticleRawDataNodeConfig, SingleParticleRawDataNodeConfig.movies)

		matches.map { it.first.id } shouldBe listOf("a")
		matches.single().second.id shouldBe SingleParticlePurePreprocessingNodeConfig.movies.id
	}

	test("attachable title is name and block count") {
		val twoBlocks = workflow(
			block("prep", SingleParticlePurePreprocessingNodeConfig.ID),
			block("pick", SingleParticlePickingNodeConfig.ID, parentInstanceId = "prep")
		).copy(
			name = "Pick after preprocess",
			description = "Short note\nmore detail"
		)
		twoBlocks.attachableTitle() shouldBe "Pick after preprocess (2)"
		twoBlocks.shortDescription() shouldBe "Short note"

		val unnamed = workflow(block("prep", SingleParticlePurePreprocessingNodeConfig.ID))
			.copy(name = "Prep only", description = null)
		unnamed.attachableTitle() shouldBe "Prep only (1)"
	}
})
