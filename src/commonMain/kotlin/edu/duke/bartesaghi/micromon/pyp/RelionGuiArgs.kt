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
	"relion_refine_expert_trust_ref_size" to "relion_gui_io_trust_ref_size",
	"relion_refine_init_ini_high" to "relion_gui_io_ini_high",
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
	if (arg.type !is ArgType.TEnum || this !is String) {
		return this
	}
	return when (this) {
		"v1.0" -> "v1_0"
		"amy-v1.0" -> "amy_v1_0"
		else -> this
	}
}

fun Args.argOrRelionGuiAlias(key: String): Arg? {
	arg(key)?.let { return it }
	val aliased = RELION_GUI_KEY_ALIASES[key] ?: return null
	arg(aliased)?.let { return it }
	return RELION_GUI_KEY_ALIASES[aliased]?.let { arg(it) }
}
