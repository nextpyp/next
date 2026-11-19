package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestRelionGuiArgs : FunSpec({

	test("Class2D general keys map onto the split CTF/Sampling/Helix tabs") {
		RELION_GUI_KEY_ALIASES["relion_classify_general_ctf"] shouldBe "relion_classify_ctf_ctf"
		RELION_GUI_KEY_ALIASES["relion_classify_general_psi_step"] shouldBe "relion_classify_sampling_psi_step"
		RELION_GUI_KEY_ALIASES["relion_classify_general_helix"] shouldBe "relion_classify_helix_helix"
		RELION_GUI_KEY_ALIASES["relion_classify_general_helical_selection_by_dendrogram"] shouldBe
			"select_filaments_enable"
		RELION_GUI_KEY_ALIASES["relion_classify_helix_helical_selection_by_dendrogram"] shouldBe
			"select_filaments_enable"
		RELION_GUI_KEY_ALIASES["relion_classify_general_helical_selection_threshold"] shouldBe
			"select_filaments_threshold"
		RELION_GUI_KEY_ALIASES["relion_classify_helix_helical_selection_classmin"] shouldBe
			"select_filaments_min_class_size"
	}

	test("removed Class2D dendrogram fields resolve only on Class Selection") {
		val args = Args.fromToml(
			"""
			|[blocks.spr_class_refine]
			|name = "Class2D"
			|description = "class2d"
			|tabs = [ "relion_classify_helix" ]
			|
			|[blocks.spr_class_select]
			|name = "Class Selection"
			|description = "select"
			|tabs = [ "select_filaments" ]
			|
			|[tabs.relion_classify_helix]
			|_name = "Helix"
			|_description = "helix"
			|
			|[tabs.relion_classify_helix.helix]
			|name = "Classify 2D helical segments?"
			|description = "helix"
			|type = "bool"
			|default = false
			|
			|[tabs.select_filaments]
			|_name = "Filaments"
			|_description = "filaments"
			|
			|[tabs.select_filaments.enable]
			|name = "Select filaments by dendrogram"
			|description = "enable"
			|type = "bool"
			|default = false
			|
			""".trimMargin()
		)
		args.arg("relion_classify_helix", "helical_selection_by_dendrogram") shouldBe null
		args.workflowArg(
			"relion_classify_helix_helical_selection_by_dendrogram",
			"spr_class_refine"
		) shouldBe null
		args.workflowArg(
			"relion_classify_general_helical_selection_by_dendrogram",
			"spr_class_select"
		)!!.fullId shouldBe "select_filaments_enable"
	}

	test("auto-sampling healpix orders map onto degree enum ids") {
		relionHealpixToEnumId(4) shouldBe "1_8"
		relionHealpixToEnumId(2) shouldBe "7_5"
		relionHealpixToEnumId(1.8) shouldBe "1_8"
		relionHealpixToEnumId("0.9") shouldBe "0_9"
		relionHealpixToEnumId("30") shouldBe "30"
		relionHealpixToEnumId(2).let { id ->
			// saved Class3D healpix order 2 (7.5°) must not become the new 1.8 default
			id shouldBe "7_5"
		}
	}

	test("translateRelionGuiEnumValue accepts legacy integer healpix orders") {
		val args = Args.fromToml(
			"""
			|[blocks.tomo_relion_refine]
			|name = "Refine"
			|description = "refine"
			|tabs = [ "relion_gui_autosampling" ]
			|
			|[tabs.relion_gui_autosampling]
			|_name = "Auto-sampling"
			|_description = "auto"
			|
			|[tabs.relion_gui_autosampling.healpix_order]
			|name = "Initial angular sampling"
			|description = "sampling"
			|type = "enum"
			|enum = { 0_1 = "0.1", 0_2 = "0.2", 0_5 = "0.5", 0_9 = "0.9", 1_8 = "1.8", 3_7 = "3.7", 7_5 = "7.5", "15" = "15", "30" = "30" }
			|default = "7_5"
			|
			|[tabs.relion_gui_autosampling.auto_local_healpix_order]
			|name = "Local sampling from auto-refine"
			|description = "local"
			|type = "enum"
			|enum = { 0_1 = "0.1", 0_2 = "0.2", 0_5 = "0.5", 0_9 = "0.9", 1_8 = "1.8", 3_7 = "3.7", 7_5 = "7.5", "15" = "15", "30" = "30" }
			|default = "1_8"
			|
			""".trimMargin()
		)
		val healpix = args.arg("relion_gui_autosampling", "healpix_order")!!
		val local = args.arg("relion_gui_autosampling", "auto_local_healpix_order")!!
		2.translateRelionGuiEnumValue(healpix) shouldBe "7_5"
		4.translateRelionGuiEnumValue(local) shouldBe "1_8"
		// Same conversion the workflow loader applies before ArgValues.set
		val values = ArgValues(args)
		values[healpix] = 2.translateTomlValueForReading(healpix).translateRelionGuiEnumValue(healpix)
		values[local] = 4.translateTomlValueForReading(local).translateRelionGuiEnumValue(local)
		values[healpix] shouldBe "7_5"
		values[local] shouldBe "1_8"
	}

	test("auto-sampling enum and class3d bounds parse from TOML") {
		val args = Args.fromToml(
			"""
			|[blocks.tomo_relion_refine]
			|name = "Refine"
			|description = "refine"
			|tabs = [ "relion_gui_autosampling" ]
			|
			|[blocks.tomo_relion_class3d]
			|name = "Class3D"
			|description = "class3d"
			|tabs = [ "relion_gui_optim", "relion_gui_sampling" ]
			|
			|[blocks.spr_class_refine]
			|name = "Class2D"
			|description = "class2d"
			|tabs = [ "relion_classify_optimize", "relion_gui_compute" ]
			|
			|[tabs.relion_gui_autosampling]
			|_name = "Auto-sampling"
			|_description = "auto"
			|
			|[tabs.relion_gui_autosampling.auto_local_healpix_order]
			|name = "Local searches from auto-sampling (degrees)"
			|description = "local"
			|type = "enum"
			|enum = { 0_1 = "0.1", 0_2 = "0.2", 0_5 = "0.5", 0_9 = "0.9", 1_8 = "1.8", 3_7 = "3.7", 7_5 = "7.5", "15" = "15", "30" = "30" }
			|default = "1_8"
			|
			|[tabs.relion_gui_optim]
			|_name = "Optimization"
			|_description = "optim"
			|
			|[tabs.relion_gui_optim.strict_highres_exp]
			|name = "Limit resolution E-step to (A)"
			|description = "estep"
			|type = "int"
			|default = -1
			|min = -1
			|max = 20
			|
			|[tabs.relion_gui_sampling]
			|_name = "Sampling"
			|_description = "sampling"
			|
			|[tabs.relion_gui_sampling.sigma_ang]
			|name = "Local angular search range (degrees)"
			|description = "range"
			|type = "float"
			|default = 0
			|min = 0
			|max = 15
			|step = 0.1
			|
			|[tabs.relion_gui_sampling.sigma_tilt]
			|name = "Prior width on tilt angle (degrees)"
			|description = "tilt"
			|type = "int"
			|default = -1
			|min = -1
			|max = 30
			|
			|[tabs.relion_classify_optimize]
			|_name = "Optimization"
			|_description = "class2d"
			|
			|[tabs.relion_classify_optimize.blush]
			|name = "Use Blush regularisation?"
			|description = "blush"
			|type = "bool"
			|default = false
			|hidden = true
			|
			|[tabs.relion_gui_compute]
			|_name = "Compute"
			|_description = "compute"
			|
			|[tabs.relion_gui_compute.pad]
			|name = "Skip padding?"
			|description = "pad"
			|type = "bool"
			|default = false
			|hidden = [ "spr_class_refine" ]
			|
			""".trimMargin()
		)
		val healpix = args.arg("relion_gui_autosampling", "auto_local_healpix_order")!!
		(healpix.default as ArgValue.VEnum).value shouldBe "1_8"
		(healpix.type as ArgType.TEnum).values.map { it.id } shouldBe
			listOf("0_1", "0_2", "0_5", "0_9", "1_8", "3_7", "7_5", "15", "30")

		val estep = args.arg("relion_gui_optim", "strict_highres_exp")!!
		estep.min shouldBe -1.0
		estep.max shouldBe 20.0
		(estep.default as ArgValue.VInt).value shouldBe -1L

		val sigmaAng = args.arg("relion_gui_sampling", "sigma_ang")!!
		sigmaAng.min shouldBe 0.0
		sigmaAng.max shouldBe 15.0
		sigmaAng.step shouldBe 0.1
		(sigmaAng.default as ArgValue.VFloat).value shouldBe 0.0

		val sigmaTilt = args.arg("relion_gui_sampling", "sigma_tilt")!!
		sigmaTilt.min shouldBe -1.0
		sigmaTilt.max shouldBe 30.0

		args.arg("relion_classify_optimize", "blush")!!.hidden.isVisibleInBlock("spr_class_refine") shouldBe false
		args.arg("relion_gui_compute", "pad")!!.hidden.isVisibleInBlock("spr_class_refine") shouldBe false
		args.arg("relion_gui_compute", "pad")!!.hidden.isVisibleInBlock("tomo_relion_refine") shouldBe true
	}

	test("relion_flag and relion_omit_if parse from TOML") {
		val args = Args.fromToml(
			"""
			|[blocks.tomo_initial_refine_relion]
			|name = "Initial"
			|description = "initial"
			|tabs = [ "relion_initial_optimize" ]
			|
			|[tabs.relion_initial_optimize]
			|_name = "Optimization"
			|_description = "opt"
			|
			|[tabs.relion_initial_optimize.particle_diameter]
			|name = "Mask diameter (A)"
			|description = "diameter"
			|type = "float"
			|default = 200
			|relion_flag = "--particle_diameter"
			|
			|[tabs.relion_initial_optimize.sigma_tilt]
			|name = "Prior width on tilt angle (degrees)"
			|description = "tilt"
			|type = "float"
			|default = -1
			|relion_flag = "--sigma_tilt"
			|relion_omit_if = -1
			|visible = [ "tomo_initial_refine_relion" ]
			|
			""".trimMargin()
		)
		val diameter = args.arg("relion_initial_optimize", "particle_diameter")!!
		diameter.relionFlag shouldBe "--particle_diameter"
		(diameter.default as ArgValue.VFloat).value shouldBe 200.0
		val tilt = args.arg("relion_initial_optimize", "sigma_tilt")!!
		tilt.relionFlag shouldBe "--sigma_tilt"
		tilt.relionOmitIf shouldBe -1.0
		tilt.hidden.isVisibleInBlock("tomo_initial_refine_relion") shouldBe true
		tilt.hidden.isVisibleInBlock("spr_initial_refine_relion") shouldBe false
	}

	test("inheritRelionFlagsFrom copies 130 by relion_flag onto Refine") {
		val parentArgs = Args.fromToml(
			"""
			|[blocks.spr_initial_refine_relion]
			|name = "Initial"
			|description = "initial"
			|tabs = [ "relion_initial_optimize" ]
			|
			|[tabs.relion_initial_optimize]
			|_name = "Optimization"
			|_description = "opt"
			|
			|[tabs.relion_initial_optimize.particle_diameter]
			|name = "Mask diameter (A)"
			|description = "diameter"
			|type = "float"
			|default = 200
			|relion_flag = "--particle_diameter"
			|
			""".trimMargin()
		)
		val destArgs = Args.fromToml(
			"""
			|[blocks.spr_relion_refine]
			|name = "Refine"
			|description = "refine"
			|tabs = [ "relion_gui_optim" ]
			|
			|[tabs.relion_gui_optim]
			|_name = "Optimization"
			|_description = "optim"
			|
			|[tabs.relion_gui_optim.particle_diameter]
			|name = "Mask diameter (A)"
			|description = "diameter"
			|type = "float"
			|default = 200
			|relion_flag = "--particle_diameter"
			|
			""".trimMargin()
		)
		val parent = ArgValues(parentArgs)
		parent["relion_initial_optimize", "particle_diameter"] = 130.0
		val dest = ArgValues(destArgs)
		dest.inheritRelionFlagsFrom(parent)
		dest["relion_gui_optim", "particle_diameter"] shouldBe 130.0
	}

	test("inheritRelionFlagsFrom keeps child override") {
		val parentArgs = Args.fromToml(
			"""
			|[blocks.spr_initial_refine_relion]
			|name = "Initial"
			|description = "initial"
			|tabs = [ "relion_initial_optimize" ]
			|
			|[tabs.relion_initial_optimize]
			|_name = "Optimization"
			|_description = "opt"
			|
			|[tabs.relion_initial_optimize.particle_diameter]
			|name = "Mask diameter (A)"
			|description = "diameter"
			|type = "float"
			|default = 200
			|relion_flag = "--particle_diameter"
			|
			""".trimMargin()
		)
		val destArgs = Args.fromToml(
			"""
			|[blocks.spr_relion_class3d]
			|name = "Class3D"
			|description = "class3d"
			|tabs = [ "relion_gui_optim" ]
			|
			|[tabs.relion_gui_optim]
			|_name = "Optimization"
			|_description = "optim"
			|
			|[tabs.relion_gui_optim.particle_diameter]
			|name = "Mask diameter (A)"
			|description = "diameter"
			|type = "float"
			|default = 200
			|relion_flag = "--particle_diameter"
			|
			""".trimMargin()
		)
		val parent = ArgValues(parentArgs)
		parent["relion_initial_optimize", "particle_diameter"] = 130.0
		val dest = ArgValues(destArgs)
		dest["relion_gui_optim", "particle_diameter"] = 150.0
		dest.inheritRelionFlagsFrom(parent)
		dest["relion_gui_optim", "particle_diameter"] shouldBe 150.0
	}

	test("inheritRelionFlagsFrom skips parent default 200 onto Class2D default 100") {
		val parentArgs = Args.fromToml(
			"""
			|[blocks.spr_initial_refine_relion]
			|name = "Initial"
			|description = "initial"
			|tabs = [ "relion_initial_optimize" ]
			|
			|[tabs.relion_initial_optimize]
			|_name = "Optimization"
			|_description = "opt"
			|
			|[tabs.relion_initial_optimize.particle_diameter]
			|name = "Mask diameter (A)"
			|description = "diameter"
			|type = "float"
			|default = 200
			|relion_flag = "--particle_diameter"
			|
			""".trimMargin()
		)
		val destArgs = Args.fromToml(
			"""
			|[blocks.spr_class_refine]
			|name = "Class2D"
			|description = "class2d"
			|tabs = [ "relion_classify_optimize" ]
			|
			|[tabs.relion_classify_optimize]
			|_name = "Optimization"
			|_description = "class2d"
			|
			|[tabs.relion_classify_optimize.particle_diameter]
			|name = "Mask diameter (A)"
			|description = "diameter"
			|type = "float"
			|default = 100
			|relion_flag = "--particle_diameter"
			|
			""".trimMargin()
		)
		val parent = ArgValues(parentArgs)
		parent["relion_initial_optimize", "particle_diameter"] = 200.0
		val dest = ArgValues(destArgs)
		dest.inheritRelionFlagsFrom(parent)
		(dest["relion_classify_optimize", "particle_diameter"] == null) shouldBe true
	}

	test("Relion block tabs fields defaults and visibility match pyp_config") {
		val config = listOf(
			java.io.File("../pyp/config/pyp_config.toml"),
			java.io.File("/nfs/bartesaghilab/ab690/nextpyp/pyp/config/pyp_config.toml")
		).firstOrNull { it.exists() } ?: return@test
		val args = Args.fromToml(config.readText())

		args.blockOrThrow("spr_initial_refine_relion").groupIds shouldBe listOf(
			"relion_continue", "relion_initial_ctf", "relion_initial_optimize", "relion_initial_compute", "slurm"
		)
		args.blockOrThrow("tomo_initial_refine_relion").groupIds shouldBe listOf(
			"relion_continue", "relion_initial_ctf", "relion_initial_optimize", "relion_initial_compute", "slurm"
		)
		args.blockOrThrow("spr_relion_refine").groupIds shouldBe listOf(
			"relion_continue", "relion_gui_io", "relion_gui_ref", "relion_gui_ctf", "relion_gui_optim",
			"relion_gui_autosampling", "relion_gui_helix", "relion_gui_compute", "slurm"
		)
		args.blockOrThrow("spr_relion_class3d").groupIds shouldBe listOf(
			"relion_continue", "relion_gui_io", "relion_gui_ref", "relion_gui_ctf", "relion_gui_optim",
			"relion_gui_sampling", "relion_gui_helix", "relion_gui_compute", "slurm"
		)
		args.blockOrThrow("spr_relion_extract").groupIds shouldBe listOf(
			"extract", "slurm"
		)
		args.arg("extract", "stacks")!!.hidden.isVisibleInBlock("spr_relion_extract") shouldBe false
		args.arg("slurm", "tasks")!!.hidden.isVisibleInBlock("spr_relion_extract") shouldBe true
		args.arg("slurm", "merge_tasks")!!.hidden.isVisibleInBlock("spr_relion_extract") shouldBe true
		args.arg("slurm", "merge_retries")!!.hidden.isVisibleInBlock("spr_relion_extract") shouldBe true
		args.arg("slurm", "daemon_tasks")!!.hidden.isVisibleInBlock("spr_relion_extract") shouldBe false
		args.arg("slurm", "class2d_tasks")!!.hidden.isVisibleInBlock("spr_relion_extract") shouldBe false
		args.arg("slurm", "relion_tasks")!!.hidden.isVisibleInBlock("spr_relion_extract") shouldBe false
		args.arg("slurm", "relion_nodes")!!.hidden.isVisibleInBlock("spr_relion_extract") shouldBe false
		args.arg("slurm", "relion_j")!!.hidden.isVisibleInBlock("spr_relion_extract") shouldBe false
		args.blockOrThrow("spr_class_refine").groupIds shouldBe listOf(
			"relion_continue", "relion_classify_ctf", "relion_classify_optimize",
			"relion_classify_sampling", "relion_classify_helix", "relion_gui_compute", "slurm"
		)
		args.arg("relion_classify_helix", "helical_selection_by_dendrogram") shouldBe null
		args.arg("relion_classify_helix", "helix")!!.name shouldBe "Classify 2D helical segments?"
		args.arg("select_filaments", "enable")!!.name shouldBe "Select filaments by dendrogram"
		args.blockOrThrow("spr_class_select").groupIds shouldBe listOf(
			"select_ranker", "select_metadata", "select_duplicates", "select_filaments", "slurm"
		)
		val continueFromHere = args.arg("relion_continue", "fn_cont")!!
		continueFromHere.copyToNewBlock shouldBe false
		continueFromHere.name shouldBe "Continue from here"
		(continueFromHere.input is edu.duke.bartesaghi.micromon.pyp.ArgInput.StarFile) shouldBe true
		args.arg("slurm", "merge_tasks")!!.hidden.isVisibleInBlock("spr_class_refine") shouldBe true
		args.arg("slurm", "merge_memory_per_task")!!.hidden.isVisibleInBlock("spr_class_refine") shouldBe true
		args.arg("slurm", "merge_gres")!!.hidden.isVisibleInBlock("spr_class_refine") shouldBe true
		args.arg("slurm", "merge_walltime")!!.hidden.isVisibleInBlock("spr_class_refine") shouldBe true
		args.arg("slurm", "merge_retries")!!.hidden.isVisibleInBlock("spr_class_refine") shouldBe true
		args.arg("slurm", "merge_only")!!.hidden.isVisibleInBlock("spr_class_refine") shouldBe false
		args.arg("relion_classify_optimize", "nr_split")!!.condition?.argId shouldBe "optimizer"

		val class2d = args.arg("relion_classify_optimize", "particle_diameter")!!
		(class2d.default as ArgValue.VFloat).value shouldBe 100.0
		class2d.relionFlag shouldBe "--particle_diameter"

		val initial = args.arg("relion_initial_optimize", "particle_diameter")!!
		(initial.default as ArgValue.VFloat).value shouldBe 200.0
		initial.relionFlag shouldBe "--particle_diameter"

		val refine = args.arg("relion_gui_optim", "particle_diameter")!!
		(refine.default as ArgValue.VFloat).value shouldBe 200.0
		refine.relionFlag shouldBe "--particle_diameter"

		val tilt = args.arg("relion_initial_optimize", "sigma_tilt")!!
		tilt.hidden.isVisibleInBlock("tomo_initial_refine_relion") shouldBe true
		tilt.hidden.isVisibleInBlock("spr_initial_refine_relion") shouldBe false

		val threadsPerRank = args.arg("slurm", "relion_j")!!
		threadsPerRank.hidden.isVisibleInBlock("spr_initial_refine_relion") shouldBe false
		threadsPerRank.hidden.isVisibleInBlock("tomo_initial_refine_relion") shouldBe false
		threadsPerRank.hidden.isVisibleInBlock("spr_relion_refine") shouldBe true
		threadsPerRank.hidden.isVisibleInBlock("tomo_relion_refine") shouldBe true

		args.arg("relion_classify_optimize", "blush")!!.hidden.isVisibleInBlock("spr_class_refine") shouldBe false
		args.arg("relion_gui_compute", "gpu")!!.copyToNewBlock shouldBe false
		args.arg("relion_initial_compute", "gpu")!!.copyToNewBlock shouldBe false

		val relionNodes = args.arg("slurm", "relion_nodes")!!
		relionNodes.hidden.isVisibleInBlock("spr_class_refine") shouldBe true
		relionNodes.hidden.isVisibleInBlock("spr_relion_refine") shouldBe true
		relionNodes.copyToNewBlock shouldBe false
		relionNodes.condition?.argId shouldBe "optimizer"
		relionNodes.condition?.groupId shouldBe "relion_classify_optimize"
		relionNodes.condition?.values shouldBe listOf("em")

		val interval = args.arg("relion_gui_sampling", "healpix_order")!!
		val initialSampling = args.arg("relion_gui_autosampling", "healpix_order")!!
		(interval.type as ArgType.TEnum).values.map { it.id } shouldBe
			listOf("0_1", "0_2", "0_5", "0_9", "1_8", "3_7", "7_5", "15", "30")
		(initialSampling.type as ArgType.TEnum).values.map { it.id } shouldBe
			(interval.type as ArgType.TEnum).values.map { it.id }
		(initialSampling.default as ArgValue.VEnum).value shouldBe "7_5"
	}

	test("withoutRelionContinue drops only the continue assignment") {
		val toml = """
			relion_gui_optim_iter = 25
			relion_continue_fn_cont = "/data/relion/Refine3D/job001/run_it003_optimiser.star"
			relion_gui_compute_gpu = true
		""".trimIndent() + "\n"
		val stripped = toml.withoutRelionContinue()
		stripped.contains("relion_continue_fn_cont") shouldBe false
		stripped.contains("relion_gui_optim_iter = 25") shouldBe true
		stripped.contains("relion_gui_compute_gpu = true") shouldBe true
		stripped.withoutRelionContinue() shouldBe stripped
	}

	test("Reference-tab keys hop from I/O and legacy refine ids") {
		RELION_GUI_KEY_ALIASES["relion_refine_init_firstiter_cc"] shouldBe "relion_gui_io_firstiter_cc"
		RELION_GUI_KEY_ALIASES["relion_gui_io_firstiter_cc"] shouldBe "relion_gui_ref_firstiter_cc"
		RELION_GUI_KEY_ALIASES["relion_gui_io_ini_high"] shouldBe "relion_gui_ref_ini_high"
		RELION_GUI_KEY_ALIASES["relion_gui_io_sym"] shouldBe "relion_gui_ref_sym"
		RELION_GUI_KEY_ALIASES["relion_gui_io_trust_ref_size"] shouldBe "relion_gui_ref_trust_ref_size"
	}
})
