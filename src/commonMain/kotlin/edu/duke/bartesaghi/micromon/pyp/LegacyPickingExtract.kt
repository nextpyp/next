package edu.duke.bartesaghi.micromon.pyp


/**
 * Particle extraction used to live on picking-ish tomo blocks. New blocks hide that
 * tab (extraction is its own block). Jobs that already saved `tomo_ext_*` values
 * still get the Particle extraction controls.
 */
object LegacyPickingExtract {

	const val GROUP_ID = "tomo_ext"

	val CONFIG_IDS = setOf(
		"tomo_picking",
		"tomo_par_open",
		"tomo_par_close",
		"tomo_particles_eval",
		"tomo_fulltilt_eval",
		"tomo_easymode_eval",
		"tomo_milo_eval"
	)

	fun appliesTo(configId: String): Boolean =
		configId in CONFIG_IDS

	fun tomlHasGroupValues(toml: ArgValuesToml?): Boolean {
		if (toml.isNullOrBlank()) {
			return false
		}
		val prefix = "${GROUP_ID}_"
		return toml.lineSequence().any { line ->
			val trimmed = line.trim().trimStart('\uFEFF')
			trimmed.startsWith(prefix) && '=' in trimmed && !trimmed.startsWith('#')
		}
	}

	fun includeInForm(vararg tomls: ArgValuesToml?): Boolean =
		tomls.any { tomlHasGroupValues(it) }
}
