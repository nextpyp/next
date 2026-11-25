package edu.duke.bartesaghi.micromon.nodes

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestParticleImportConnections : FunSpec({

	fun feeds(outNode: NodeConfig, inNode: NodeConfig): Boolean =
		outNode.outputs.any { outData ->
			NodeConfigs.findCompatibleConsumers(outNode, outData).any { it.first.id == inNode.id }
		}

	test("SPA particles imported from nextPYP feed Particle Extraction like picking, not 2D/Relion 3D") {
		feeds(SingleParticleMergeParticlesNodeConfig, SingleParticleRelionExtractNodeConfig) shouldBe true
		feeds(SingleParticleMergeParticlesNodeConfig, SingleParticleClass2dRefinementNodeConfig) shouldBe false
		feeds(SingleParticleMergeParticlesNodeConfig, SingleParticleInitialRefineRelionNodeConfig) shouldBe false
		feeds(SingleParticleMergeParticlesNodeConfig, SingleParticleRelionClass3dNodeConfig) shouldBe false
		feeds(SingleParticleMergeParticlesNodeConfig, SingleParticleRelionRefinementNodeConfig) shouldBe false
		feeds(SingleParticleMergeParticlesNodeConfig, SingleParticleClassSelectionNodeConfig) shouldBe false
	}

	test("Particle Picking keeps the same rules") {
		feeds(SingleParticlePickingNodeConfig, SingleParticleRelionExtractNodeConfig) shouldBe true
		feeds(SingleParticlePickingNodeConfig, SingleParticleClass2dRefinementNodeConfig) shouldBe false
		feeds(SingleParticlePickingNodeConfig, SingleParticleInitialRefineRelionNodeConfig) shouldBe false
	}
})
