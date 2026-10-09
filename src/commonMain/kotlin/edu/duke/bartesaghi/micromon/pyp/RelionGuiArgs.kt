package edu.duke.bartesaghi.micromon.pyp

/**
 * Saved keys after regrouping Relion GUI fields. Existing jobs still have the
 * old `relion_refine_*` keys; map those onto the new `relion_gui_*` keys so
 * the form and PYP launch keep the stored values.
 */
val RELION_GUI_KEY_ALIASES: Map<String, String> = mapOf(
	"relion_refine_init_ref" to "relion_gui_io_ref",
	"relion_refine_general_solvent_mask" to "relion_gui_io_solvent_mask",
	"relion_refine_init_firstiter_cc" to "relion_gui_io_firstiter_cc",
	"relion_gui_io_firstiter_cc" to "relion_gui_ref_firstiter_cc",
	"relion_refine_expert_trust_ref_size" to "relion_gui_io_trust_ref_size",
	"relion_gui_io_trust_ref_size" to "relion_gui_ref_trust_ref_size",
	"relion_refine_init_ini_high" to "relion_gui_io_ini_high",
	"relion_gui_io_ini_high" to "relion_gui_ref_ini_high",
	"relion_gui_io_sym" to "relion_gui_ref_sym",
	"relion_classify_general_ctf" to "relion_classify_ctf_ctf",
	"relion_classify_general_intact_first_peak" to "relion_classify_ctf_intact_first_peak",
	"relion_classify_general_skip_align" to "relion_classify_sampling_skip_align",
	"relion_classify_general_psi_step" to "relion_classify_sampling_psi_step",
	"relion_classify_general_offset_range" to "relion_classify_sampling_offset_range",
	"relion_classify_general_offset_step" to "relion_classify_sampling_offset_step",
	"relion_classify_general_allow_coarser_sampling" to "relion_classify_sampling_allow_coarser_sampling",
	"relion_classify_general_helix" to "relion_classify_helix_helix",
	"relion_classify_general_helical_outer_diameter" to "relion_classify_helix_helical_outer_diameter",
	"relion_classify_general_bimodal_psi" to "relion_classify_helix_bimodal_psi",
	"relion_classify_general_search_range" to "relion_classify_helix_search_range",
	"relion_classify_general_ignore_helical_symmetry" to "relion_classify_helix_ignore_helical_symmetry",
	"relion_classify_general_helical_rise_initial" to "relion_classify_helix_helical_rise_initial",
	// Dendrogram filament picking left the Class2D Helix tab for Class Selection.
	"relion_classify_general_helical_selection_by_dendrogram" to "select_filaments_enable",
	"relion_classify_helix_helical_selection_by_dendrogram" to "select_filaments_enable",
	"relion_classify_general_helical_selection_threshold" to "select_filaments_threshold",
	"relion_classify_helix_helical_selection_threshold" to "select_filaments_threshold",
	"relion_classify_general_helical_selection_classmin" to "select_filaments_min_class_size",
	"relion_classify_helix_helical_selection_classmin" to "select_filaments_min_class_size",
	"relion_refine_corrections_ctf" to "relion_gui_ctf_ctf",
	"relion_refine_corrections_ctf_intact_first_peak" to "relion_gui_ctf_ctf_intact_first_peak",
	"relion_refine_general_k" to "relion_gui_optim_k",
	"relion_refine_general_tau2_fudge" to "relion_gui_optim_tau2_fudge",
	"relion_gui_optim_tau2_fudge_tomo" to "relion_gui_optim_tau2_fudge",
	"relion_refine_general_iter" to "relion_gui_optim_iter",
	"relion_refine_computation_fast_subsets" to "relion_gui_optim_fast_subsets",
	"relion_refine_general_zero_mask" to "relion_gui_optim_zero_mask",
	"relion_refine_expert_strict_highres_exp" to "relion_gui_optim_strict_highres_exp",
	"relion_refine_expert_blush" to "relion_gui_optim_blush",
	"relion_refine_expert_solvent_correct_fsc" to "relion_gui_optim_solvent_correct_fsc",
	"relion_refine_orientations_sigma_tilt" to "relion_gui_optim_sigma_tilt",
	"relion_gui_optim_sigma_tilt" to "relion_gui_sampling_sigma_tilt",
	"relion_gui_sampling_sigma_tilt" to "relion_gui_autosampling_sigma_tilt",
	"relion_refine_orientations_skip_align" to "relion_gui_sampling_skip_align",
	"relion_refine_orientations_healpix_order" to "relion_gui_sampling_healpix_order",
	"relion_gui_sampling_healpix_order" to "relion_gui_autosampling_healpix_order",
	"relion_refine_orientations_offset_range" to "relion_gui_sampling_offset_range",
	"relion_gui_sampling_offset_range" to "relion_gui_autosampling_offset_range",
	"relion_refine_orientations_offset_step" to "relion_gui_sampling_offset_step",
	"relion_gui_sampling_offset_step" to "relion_gui_autosampling_offset_step",
	"relion_refine_orientations_sigma_ang" to "relion_gui_sampling_sigma_ang",
	"relion_refine_expert_allow_coarser_sampling" to "relion_gui_sampling_allow_coarser_sampling",
	"relion_refine_orientations_relax_sym" to "relion_gui_sampling_relax_sym",
	"relion_gui_sampling_relax_sym" to "relion_gui_autosampling_relax_sym",
	"relion_refine_orientations_auto_local_healpix_order" to "relion_gui_autosampling_auto_local_healpix_order",
	"relion_refine_expert_auto_ignore_angles" to "relion_gui_autosampling_auto_ignore_angles",
	"relion_refine_expert_auto_resol_angles" to "relion_gui_autosampling_auto_resol_angles",
	"relion_gui_sampling_auto_local_healpix_order" to "relion_gui_autosampling_auto_local_healpix_order",
	"relion_gui_sampling_auto_ignore_angles" to "relion_gui_autosampling_auto_ignore_angles",
	"relion_gui_sampling_auto_resol_angles" to "relion_gui_autosampling_auto_resol_angles",
	"relion_refine_computation_pool" to "relion_gui_compute_pool",
	"relion_refine_computation_no_parallel_disc_io" to "relion_gui_compute_no_parallel_disc_io",
	"relion_refine_computation_preread_images" to "relion_gui_compute_preread_images",
	"relion_refine_computation_dont_combine_weights_via_disc" to "relion_gui_compute_dont_combine_weights_via_disc",
	"relion_refine_computation_gpu" to "relion_gui_compute_gpu",
	"relion_gui_io_helix" to "relion_gui_helix_helix"
)

/** Relion 5.1 GUI names that cannot be TOML enum ids (dots). */
fun Any.translateRelionGuiEnumValue(arg: Arg): Any {
	if (arg.type !is ArgType.TEnum) {
		return this
	}
	if (arg.argId == "auto_local_healpix_order" || arg.argId == "healpix_order") {
		relionHealpixToEnumId(this)?.let { return it }
	}
	if (this !is String) {
		return this
	}
	return when (this) {
		"v1.0" -> "v1_0"
		"amy-v1.0" -> "amy_v1_0"
		else -> this
	}
}

/** Saved healpix orders (0–8) or degree labels → auto-sampling enum ids. */
fun relionHealpixToEnumId(value: Any): String? {
	return when (value) {
		is Number -> {
			val degrees = value.toDouble()
			val whole = degrees == kotlin.math.floor(degrees)
			if (whole) {
				val order = degrees.toInt()
				if (order == 15 || order == 30) {
					relionHealpixDegreesToEnumId(degrees)
				} else {
					relionHealpixOrderToEnumId(order)
				}
			} else {
				relionHealpixDegreesToEnumId(degrees)
			}
		}
		is String -> {
			value.toIntOrNull()?.let { relionHealpixOrderToEnumId(it) }
				?: relionHealpixDegreesToEnumId(value.toDoubleOrNull())
				?: when (value) {
					"0.1", "0_1" -> "0_1"
					"0.2", "0_2" -> "0_2"
					"0.5", "0_5" -> "0_5"
					"0.9", "0_9" -> "0_9"
					"1.8", "1_8" -> "1_8"
					"3.7", "3_7" -> "3_7"
					"7.5", "7_5" -> "7_5"
					"15", "15.0" -> "15"
					"30", "30.0" -> "30"
					else -> null
				}
		}
		else -> null
	}
}

private fun relionHealpixOrderToEnumId(order: Int): String? =
	when (order) {
		0 -> "30"
		1 -> "15"
		2 -> "7_5"
		3 -> "3_7"
		4 -> "1_8"
		5 -> "0_9"
		6 -> "0_5"
		7 -> "0_2"
		8 -> "0_1"
		else -> null
	}

private fun relionHealpixDegreesToEnumId(degrees: Double?): String? =
	when (degrees) {
		0.1 -> "0_1"
		0.2 -> "0_2"
		0.5 -> "0_5"
		0.9 -> "0_9"
		1.8 -> "1_8"
		3.7 -> "3_7"
		7.5 -> "7_5"
		15.0 -> "15"
		30.0 -> "30"
		else -> null
	}

fun Args.argOrRelionGuiAlias(key: String): Arg? {
	arg(key)?.let { return it }
	val aliased = RELION_GUI_KEY_ALIASES[key] ?: return null
	arg(aliased)?.let { return it }
	return RELION_GUI_KEY_ALIASES[aliased]?.let { arg(it) }
}

/**
 * Saved workflow ids, after Relion GUI renames.
 * Null when the id is unknown, or when the field is not on [pypBlockId].
 * A missing block id keeps the resolved field so shared args (for example slurm) still load.
 */
fun Args.workflowArg(fullId: String, pypBlockId: String? = null): Arg? {
	val arg = arg(fullId) ?: argOrRelionGuiAlias(fullId) ?: return null
	val groups = pypBlockId?.let { block(it) }?.groupIds ?: return arg
	if (arg.groupId !in groups) {
		return null
	}
	return arg
}

/**
 * Copy parent values onto dest fields that share the same [Arg.relionFlag]
 * and are still unset. Skips values that equal the dest field's default.
 */
fun ArgValues.inheritRelionFlagsFrom(parent: ArgValues) {
	val destByFlag = args.args
		.filter { it.relionFlag != null && it.copyToNewBlock }
		.groupBy { it.relionFlag }
	for (parentArg in parent.args.args) {
		val flag = parentArg.relionFlag
			?: continue
		if (!parentArg.copyToNewBlock) {
			continue
		}
		val raw = parent[parentArg]
			?: continue
		// Parent left their own default (e.g. Initial Model 200): do not force
		// that onto a child whose default differs (Class2D 100).
		if (parentArg.default != null && raw == parentArg.default.value) {
			continue
		}
		for (destArg in destByFlag[flag].orEmpty()) {
			if (destArg in this) {
				continue
			}
			if (destArg.default != null && raw == destArg.default.value) {
				continue
			}
			this[destArg] = raw
		}
	}
}
