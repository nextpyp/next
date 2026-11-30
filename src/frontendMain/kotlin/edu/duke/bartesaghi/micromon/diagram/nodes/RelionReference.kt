package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.components.forms.ArgsForm
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.pyp.RELION_CONTINUE_ARG
import edu.duke.bartesaghi.micromon.pyp.toArgValues


/**
 * The Reference map of a tomography Relion refinement or 3D classification.
 *
 * Left empty ("auto"), pyp takes the map from the nearest upstream Relion 3D initial
 * reference, refinement, 3D classification or 3D class selection. Without one, the job
 * has no reference (issue 153). A plain required field would also block the auto case.
 */
object RelionReference {

	const val REF_ARG = "relion_gui_io_ref"

	private fun isAuto(value: Any?): Boolean =
		value?.toString()?.trim()?.lowercase() in setOf(null, "", "auto", "none")

	/** True when a block upstream gives pyp a reference to take; matches relion5._discover_tomo_reference_map. */
	fun hasUpstreamReference(upstream: Node): Boolean =
		(listOf(upstream) + upstream.getUpstreamNodesIteratively()).any {
			it is TomographyInitialRefineRelionNode
				|| it is TomographyRelionRefinementNode
				|| it is TomographyRelionClass3dNode
				|| it is TomographyClass3dSelectionNode
		}

	/** Why Run is off for want of a reference, or null. */
	fun problem(argsForm: ArgsForm, pypArgs: Args, upstream: Node): String? {
		val refArg = pypArgs.arg(REF_ARG)
			?: return null
		val values = (argsForm.value ?: "").toArgValues(pypArgs)
		if (!isAuto(values[refArg])) {
			return null
		}
		// Continue from here restarts from a checkpoint and needs no reference
		val continueArg = pypArgs.arg(RELION_CONTINUE_ARG)
		if (continueArg != null && !values[continueArg]?.toString().isNullOrBlank()) {
			return null
		}
		if (hasUpstreamReference(upstream)) {
			return null
		}
		return "Missing: ${refArg.name} (no Relion 3D initial reference, refinement or classification upstream to take it from)"
	}

	/** Keeps Run off, with the reason in the Parameters footer, while there is no reference. */
	fun install(argsForm: ArgsForm, pypArgs: Args, upstream: Node): ArgsForm {
		argsForm.extraProblems = { listOfNotNull(problem(argsForm, pypArgs, upstream)) }
		return argsForm
	}
}
