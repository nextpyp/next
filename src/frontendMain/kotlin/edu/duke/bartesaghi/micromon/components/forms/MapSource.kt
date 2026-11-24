package edu.duke.bartesaghi.micromon.components.forms


enum class MapSourceKind {
	/** EMDB download uses the primary deposited map. */
	Reference,
	/** EMDB download uses a mask deposited with the entry. */
	Mask
}


object MapSourceFields {

	private val reference = setOf(
		"refine_model",
		"csp_tomo_reference_model",
		"relion_gui_io_ref",
		"sva_external_reference_path",
		"tomodrgn_rec_ref",
		"helix_inimodel2d_iniref",
		"tomo_pick_warp_template"
	)

	private val mask = setOf(
		"refine_maskth",
		"metric_maskth",
		"mcore_refine_mask_path",
		"sharpen_mask",
		"tomo_pick_pytom_mask_file",
		"tomodrgn_analyze_volumes_mask_path",
		"relion_gui_io_solvent_mask"
	)

	fun of(fullId: String): MapSourceKind? =
		when {
			fullId in reference -> MapSourceKind.Reference
			fullId in mask -> MapSourceKind.Mask
			else -> null
		}
}
