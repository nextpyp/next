package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.cluster.slurm.SBatch
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestSlurmTemplates : FunSpec({

	test("maps launch jobs to the Launch template") {
		slurmResourceSectionForClusterJob("launch", "pyp_launch") shouldBe SlurmResourceSection.Launch
		slurmResourceSectionForClusterJob("launch", "pyp_sess_dta") shouldBe SlurmResourceSection.Launch
	}

	test("maps pyp child job names onto resource sections") {
		slurmResourceSectionForClusterJob(null, "pyp_cspswarm") shouldBe SlurmResourceSection.Split
		slurmResourceSectionForClusterJob(null, "pyp_sess_img") shouldBe SlurmResourceSection.Split
		slurmResourceSectionForClusterJob(null, "pyp_cspmerge") shouldBe SlurmResourceSection.Merge
		slurmResourceSectionForClusterJob(null, "pyp_classmerge") shouldBe SlurmResourceSection.Merge
		slurmResourceSectionForClusterJob(null, "pyp_relion_classify") shouldBe SlurmResourceSection.Merge
		slurmResourceSectionForClusterJob(null, "pyp_sess_pre") shouldBe SlurmResourceSection.Preprocessing
		slurmResourceSectionForClusterJob(null, "pyp_sess_ref") shouldBe SlurmResourceSection.Class2d
	}

	test("uses the global template unless a section override is set") {
		val values = ArgValues(Args.from(MicromonArgs.slurmResourceArgs))
		values[MicromonArgs.slurmTemplate] = "gpu.peb"
		values.slurmTemplateFor(SlurmResourceSection.Launch) shouldBe "gpu.peb"
		values.slurmTemplateFor(SlurmResourceSection.Split) shouldBe "gpu.peb"
		values.slurmTemplateFor(SlurmResourceSection.Merge) shouldBe "gpu.peb"

		values[MicromonArgs.slurmSplitTemplate] = "cpu.peb"
		values.slurmTemplateFor(SlurmResourceSection.Launch) shouldBe "gpu.peb"
		values.slurmTemplateFor(SlurmResourceSection.Split) shouldBe "cpu.peb"
		values.slurmTemplateFor(SlurmResourceSection.Merge) shouldBe "gpu.peb"
	}

	test("allows the multi-node sbatch arguments used by Relion MPI jobs") {
		("nodes" in SBatch.SUPPORTED_ARGS) shouldBe true
		("ntasks" in SBatch.SUPPORTED_ARGS) shouldBe true
		("ntasks-per-node" in SBatch.SUPPORTED_ARGS) shouldBe true
	}
})
