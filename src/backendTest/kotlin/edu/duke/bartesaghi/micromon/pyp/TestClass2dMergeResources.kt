package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import java.io.File


class TestClass2dMergeResources : FunSpec({

	val toml = """
		|[blocks.spr_class_refine]
		|name = "Class2D"
		|description = "class2d"
		|tabs = [ "relion_classify_optimize", "slurm" ]
		|
		|[blocks.spr_relion_extract]
		|name = "Extract"
		|description = "extract"
		|tabs = [ "slurm" ]
		|
		|[tabs.relion_classify_optimize]
		|_name = "Optimization"
		|_description = "opt"
		|
		|[tabs.relion_classify_optimize.optimizer]
		|name = "Algorithm"
		|description = "algorithm"
		|type = "enum"
		|enum = { em="em", vdam="vdam" }
		|default = "em"
		|
		|[tabs.relion_classify_optimize.nr_split]
		|name = "Number of particle splits"
		|description = "splits"
		|type = "int"
		|default = 1
		|min = 1
		|max = 16
		|condition = { arg="optimizer", value="vdam" }
		|
		|[tabs.slurm]
		|_name = "Resources"
		|_description = "slurm"
		|
		|[tabs.slurm.merge_tasks]
		|name = "Merge, Threads"
		|description = "threads"
		|type = "int"
		|default = 6
		|
		|[tabs.slurm.tasks]
		|name = "Split, Threads"
		|description = "threads"
		|type = "int"
		|default = 1
		|
	""".trimMargin()

	fun gated() = Args.fromToml(toml)
		.appendAll(listOf(MicromonArgs.slurmMergeTemplate, MicromonArgs.slurmSplitTemplate))
		.gateMergeResourcesOnVdamSplits()

	test("merge resources follow vdam splits above 1") {
		val args = gated()
		val merge = args.argOrThrow("slurm", "merge_tasks")
		merge.condition?.argId shouldBe "nr_split"
		merge.condition?.groupId shouldBe "relion_classify_optimize"
		merge.condition?.values shouldBe (2..16).map { it.toString() }
		merge.condition?.targetFullId("slurm") shouldBe "relion_classify_optimize_nr_split"

		val template = args.argOrThrow("slurm", "merge_template")
		template.condition?.argId shouldBe "nr_split"
		template.condition?.values shouldBe merge.condition?.values

		args.argOrThrow("slurm", "tasks").condition shouldBe null
		args.argOrThrow("slurm", "split_template").condition shouldBe null
	}

	test("the merge condition survives the json round trip") {
		val args = Args.fromJson(gated().toJson())
		args.argOrThrow("slurm", "merge_tasks").condition?.values shouldBe (2..16).map { it.toString() }
		args.argOrThrow("slurm", "merge_template").condition?.groupId shouldBe "relion_classify_optimize"
	}

	test("real class2d config gates every Merge resource when present") {
		val config = listOf(
			File("../pyp/config/pyp_config.toml"),
			File("/nfs/bartesaghilab/ab690/nextpyp/pyp/config/pyp_config.toml")
		).firstOrNull { it.exists() } ?: return@test
		val args = Args.fromToml(config.readText())
			.appendAll(MicromonArgs.slurmResourceArgs)
			.gateMergeResourcesOnVdamSplits()
		val class2d = args.filter("spr_class_refine")
		val mergeArgs = class2d.args.filter { it.groupId == "slurm" && it.name.startsWith("Merge, ") }
		mergeArgs.map { it.argId } shouldContainExactlyInAnyOrder listOf(
			"merge_tasks",
			"merge_memory_per_task",
			"merge_gres",
			"merge_walltime",
			"merge_retries",
			"merge_template",
		)
		val expected = (2..16).map { it.toString() }
		for (arg in mergeArgs) {
			arg.condition?.argId shouldBe "nr_split"
			arg.condition?.groupId shouldBe "relion_classify_optimize"
			arg.condition?.values shouldBe expected
		}
		class2d.argOrThrow("slurm", "relion_tasks").condition shouldBe null
		class2d.argOrThrow("relion_classify_optimize", "nr_split").condition?.values shouldBe listOf("vdam")
	}
})
