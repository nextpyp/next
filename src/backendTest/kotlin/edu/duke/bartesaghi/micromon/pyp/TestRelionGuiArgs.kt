package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestRelionGuiArgs : FunSpec({

	test("Class2D general keys map onto the split CTF/Sampling/Helix tabs") {
		RELION_GUI_KEY_ALIASES["relion_classify_general_ctf"] shouldBe "relion_classify_ctf_ctf"
		RELION_GUI_KEY_ALIASES["relion_classify_general_psi_step"] shouldBe "relion_classify_sampling_psi_step"
		RELION_GUI_KEY_ALIASES["relion_classify_general_helix"] shouldBe "relion_classify_helix_helix"
		RELION_GUI_KEY_ALIASES["relion_classify_general_helical_selection_by_dendrogram"] shouldBe
			"relion_classify_helix_helical_selection_by_dendrogram"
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

	test("Reference-tab keys hop from I/O and legacy refine ids") {
		RELION_GUI_KEY_ALIASES["relion_refine_init_firstiter_cc"] shouldBe "relion_gui_io_firstiter_cc"
		RELION_GUI_KEY_ALIASES["relion_gui_io_firstiter_cc"] shouldBe "relion_gui_ref_firstiter_cc"
		RELION_GUI_KEY_ALIASES["relion_gui_io_ini_high"] shouldBe "relion_gui_ref_ini_high"
		RELION_GUI_KEY_ALIASES["relion_gui_io_sym"] shouldBe "relion_gui_ref_sym"
		RELION_GUI_KEY_ALIASES["relion_gui_io_trust_ref_size"] shouldBe "relion_gui_ref_trust_ref_size"
	}
})
