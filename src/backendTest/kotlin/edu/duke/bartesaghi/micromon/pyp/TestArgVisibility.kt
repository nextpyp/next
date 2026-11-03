package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestArgVisibility : FunSpec({

	val toml = """
		|
		|[blocks.b1]
		|name = "Block 1"
		|description = "block 1"
		|tabs = [ "g1" ]
		|
		|[blocks.b2]
		|name = "Block 2"
		|description = "block 2"
		|tabs = [ "g1" ]
		|
		|[blocks.b3]
		|name = "Block 3"
		|description = "block 3"
		|tabs = [ "g1" ]
		|
		|[tabs.g1]
		|_name = "Group 1"
		|_description = "group 1"
		|
		|[tabs.g1.everywhere]
		|name = "Everywhere"
		|description = "visible in every block"
		|type = "bool"
		|default = false
		|
		|[tabs.g1.blocked]
		|name = "Blocked"
		|description = "hidden from one block"
		|type = "bool"
		|default = false
		|hidden = [ "b1" ]
		|
		|[tabs.g1.allowed]
		|name = "Allowed"
		|description = "visible in only one block"
		|type = "bool"
		|default = false
		|visible = [ "b2" ]
		|
		|[tabs.g1.both]
		|name = "Both"
		|description = "allowlisted, then hidden again"
		|type = "bool"
		|default = false
		|visible = [ "b1", "b2", "b3" ]
		|hidden = [ "b3" ]
		|
	""".trimMargin()

	fun visibleArgIds(args: Args, blockId: String): List<String> =
		args.filter(blockId).args.map { it.argId }

	test("visible allowlists an arg to a subset of blocks") {
		val args = Args.fromToml(toml)
		visibleArgIds(args, "b1") shouldBe listOf("everywhere", "both")
		visibleArgIds(args, "b2") shouldBe listOf("everywhere", "blocked", "allowed", "both")
		// hidden still wins over the allowlist
		visibleArgIds(args, "b3") shouldBe listOf("everywhere", "blocked")
	}

	test("filter keeps a hidden arg that visible rows condition on") {
		val conditionedToml = """
			|
			|[blocks.legacy]
			|name = "Legacy"
			|description = "legacy"
			|tabs = [ "sva" ]
			|
			|[blocks.center]
			|name = "Center"
			|description = "center"
			|tabs = [ "sva" ]
			|
			|[tabs.sva]
			|_name = "SVA"
			|_description = "sva"
			|
			|[tabs.sva.mode]
			|name = "Mode"
			|description = "mode"
			|type = "enum"
			|enum = { 0="centering", 1="classify" }
			|default = "0"
			|hidden = [ "center" ]
			|
			|[tabs.sva.centering_iterations]
			|name = "Centering iterations"
			|description = "iterations"
			|type = "int"
			|default = 0
			|condition = { arg="mode", value="0" }
			|
			|[tabs.sva.class_num]
			|name = "Classes"
			|description = "classes"
			|type = "int"
			|default = 10
			|condition = { arg="mode", value="1" }
			|
			|[tabs.sva.refine_iter]
			|name = "Iteration"
			|description = "iteration"
			|type = "int"
			|default = 1
			|hidden = [ "center" ]
			|
		""".trimMargin()
		val args = Args.fromToml(conditionedToml)
		visibleArgIds(args, "legacy") shouldBe listOf("mode", "centering_iterations", "class_num", "refine_iter")
		// mode stays in the filtered schema so the form can evaluate conditions
		visibleArgIds(args, "center") shouldBe listOf("mode", "centering_iterations", "class_num")
		args.filter("center").arg("sva", "mode")!!.hidden.isVisibleInBlock("center") shouldBe false
	}

	test("visible survives the json round trip") {
		val args = Args.fromJson(Args.fromToml(toml).toJson())
		visibleArgIds(args, "b1") shouldBe listOf("everywhere", "both")
		visibleArgIds(args, "b2") shouldBe listOf("everywhere", "blocked", "allowed", "both")
		visibleArgIds(args, "b3") shouldBe listOf("everywhere", "blocked")
	}

	test("milo train hides class labels and exclude labels") {
		val config = listOf(
			java.io.File("../pyp/config/pyp_config.toml"),
			java.io.File("/nfs/bartesaghilab/micromon/research-bartesaghilab-03/pyp/config/pyp_config.toml")
		).firstOrNull { it.exists() } ?: return@test
		val args = Args.fromToml(config.readText())
		args.arg("detect_milo", "labels")!!.hidden.isVisibleInBlock("tomo_milo_train") shouldBe false
		args.arg("detect_milo", "exclude_labels")!!.hidden.isVisibleInBlock("tomo_milo_train") shouldBe false
		args.arg("detect_milo", "use_iterative")!!.hidden.isVisibleInBlock("tomo_milo_train") shouldBe true
		args.arg("detect_milo", "labels")!!.hidden.isVisibleInBlock("tomo_milo_eval") shouldBe false
	}

	test("particle stack extraction hides Split and Merge resources") {
		val config = listOf(
			java.io.File("../pyp/config/pyp_config.toml"),
			java.io.File("/nfs/bartesaghilab/micromon/research-bartesaghilab-03/pyp/config/pyp_config.toml")
		).firstOrNull { it.exists() } ?: return@test
		val args = Args.fromToml(config.readText())
			.appendAll(listOf(MicromonArgs.slurmSplitTemplate, MicromonArgs.slurmMergeTemplate))
		val blockId = "tomo_stack_extract"
		val splitMerge = args.args.filter { arg ->
			arg.groupId == "slurm" && (
				arg.name.startsWith("Split, ") || arg.name.startsWith("Merge, ")
			)
		}
		splitMerge.isNotEmpty() shouldBe true
		for (arg in splitMerge) {
			arg.hidden.isVisibleInBlock(blockId) shouldBe false
		}
		// Warp/M resources stay available on this block.
		args.arg("slurm", "warp_tasks")!!.hidden.isVisibleInBlock(blockId) shouldBe true
		// Other blocks still show Split.
		args.arg("slurm", "tasks")!!.hidden.isVisibleInBlock("tomo_subvol_extract") shouldBe true
	}

	test("fulltilt eval hides pre-processing and 2D classification resources") {
		val config = listOf(
			java.io.File("../pyp/config/pyp_config.toml"),
			java.io.File("/nfs/bartesaghilab/micromon/research-bartesaghilab-03/pyp/config/pyp_config.toml")
		).firstOrNull { it.exists() } ?: return@test
		val args = Args.fromToml(config.readText())
		for (argId in listOf(
			"daemon_tasks",
			"daemon_memory_per_task",
			"daemon_gres",
			"daemon_walltime",
			"class2d_tasks",
			"class2d_memory_per_task",
			"class2d_gres",
			"class2d_walltime",
		)) {
			args.arg("slurm", argId)!!.hidden.isVisibleInBlock("tomo_fulltilt_eval") shouldBe false
		}
	}
})
