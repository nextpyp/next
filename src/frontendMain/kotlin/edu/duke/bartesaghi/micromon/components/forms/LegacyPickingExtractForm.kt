package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.pyp.ALL_PYP_ARGS
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.pyp.LegacyPickingExtract


suspend fun Args.withLegacyPickingExtract(include: Boolean): Args {
	if (!include || group(LegacyPickingExtract.GROUP_ID) != null) {
		return this
	}
	return plusGroups(ALL_PYP_ARGS.get(), listOf(LegacyPickingExtract.GROUP_ID))
}

fun includeLegacyPickingExtract(vararg tomls: ArgValuesToml?): Boolean =
	LegacyPickingExtract.includeInForm(*tomls)
