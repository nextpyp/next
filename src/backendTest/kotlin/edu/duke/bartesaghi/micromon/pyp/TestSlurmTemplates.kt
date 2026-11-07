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
		slurmResourceSectionForClusterJob(null, "pyp_prismpyp") shouldBe SlurmResourceSection.Merge
		slurmResourceSectionForClusterJob(null, "pyp_sess_pre") shouldBe SlurmResourceSection.Preprocessing
		slurmResourceSectionForClusterJob(null, "pyp_sess_ref") shouldBe SlurmResourceSection.Class2d
	}

	test("maps relion and warp jobs onto their own resource sections") {
		slurmResourceSectionForClusterJob(null, "pyp_relion_refine") shouldBe SlurmResourceSection.Relion
		slurmResourceSectionForClusterJob(null, "pyp_relion_class3d") shouldBe SlurmResourceSection.Relion
		slurmResourceSectionForClusterJob(null, "pyp_relion_initial_refine") shouldBe SlurmResourceSection.Relion
		slurmResourceSectionForClusterJob(null, "pyp_relion_classify") shouldBe SlurmResourceSection.Relion
		slurmResourceSectionForClusterJob(null, "pyp_relion_class_ranker") shouldBe SlurmResourceSection.Relion
		slurmResourceSectionForClusterJob(null, "pyp_relion_helix_inimodel2d") shouldBe SlurmResourceSection.Relion
		slurmResourceSectionForClusterJob(null, "pyp_relion_image_handler") shouldBe SlurmResourceSection.Relion
		slurmResourceSectionForClusterJob(null, "pyp_relion_helix_toolbox") shouldBe SlurmResourceSection.Relion
		slurmResourceSectionForClusterJob(null, "pyp_relion_extract") shouldBe SlurmResourceSection.Split
		slurmResourceSectionForClusterJob(null, "pyp_relion_extract_merge") shouldBe SlurmResourceSection.Merge
		slurmResourceSectionForClusterJob(null, "pyp_warptools_refine") shouldBe SlurmResourceSection.Warp
		slurmResourceSectionForClusterJob(null, "pyp_warptools_export_particles") shouldBe SlurmResourceSection.Warp
	}

	test("uses the global template unless a section override is set") {
		val values = ArgValues(Args.from(MicromonArgs.slurmResourceArgs))
		values[MicromonArgs.slurmTemplate] = "gpu.peb"
		values.slurmTemplateFor(SlurmResourceSection.Launch) shouldBe "gpu.peb"
		values.slurmTemplateFor(SlurmResourceSection.Split) shouldBe "gpu.peb"
		values.slurmTemplateFor(SlurmResourceSection.Merge) shouldBe "gpu.peb"
		values.slurmTemplateFor(SlurmResourceSection.Relion) shouldBe "gpu.peb"
		values.slurmTemplateFor(SlurmResourceSection.Warp) shouldBe "gpu.peb"

		values[MicromonArgs.slurmSplitTemplate] = "cpu.peb"
		values.slurmTemplateFor(SlurmResourceSection.Launch) shouldBe "gpu.peb"
		values.slurmTemplateFor(SlurmResourceSection.Split) shouldBe "cpu.peb"
		values.slurmTemplateFor(SlurmResourceSection.Merge) shouldBe "gpu.peb"

		values[MicromonArgs.slurmRelionTemplate] = "mpi.peb"
		values.slurmTemplateFor(SlurmResourceSection.Relion) shouldBe "mpi.peb"
		values.slurmTemplateFor(SlurmResourceSection.Warp) shouldBe "gpu.peb"
	}

	test("allows the multi-node sbatch arguments used by Relion MPI jobs") {
		("nodes" in SBatch.SUPPORTED_ARGS) shouldBe true
		("ntasks" in SBatch.SUPPORTED_ARGS) shouldBe true
		("ntasks-per-node" in SBatch.SUPPORTED_ARGS) shouldBe true
	}
})
