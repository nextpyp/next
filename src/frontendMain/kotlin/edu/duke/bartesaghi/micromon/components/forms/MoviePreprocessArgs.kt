package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.pyp.movieMdocPrefix
import edu.duke.bartesaghi.micromon.pyp.movieMdocPrefixSep
import edu.duke.bartesaghi.micromon.pyp.movieNoFrames
import edu.duke.bartesaghi.micromon.pyp.moviePattern
import edu.duke.bartesaghi.micromon.pyp.movieSource
import edu.duke.bartesaghi.micromon.pyp.movieTiltScheme
import edu.duke.bartesaghi.micromon.pyp.toArgValues

/**
 * When import (or this block's copied values) says there are no movie frames, drop every
 * [movie] arg so the Frame alignment tab is omitted on preprocess forms. Grouping is
 * configured on import; preprocess only shows alignment options when frames exist.
 */
fun excludeMovieArgsWhenNoFrames(
	args: Args,
	upstream: Node,
	localValues: ArgValuesToml? = null,
): Set<String> {
	val noFrames = sequenceOf(upstream.newestArgValues(), localValues)
		.filterNotNull()
		.any { it.toArgValues(args).movieNoFrames == true }
	if (!noFrames) {
		return emptySet()
	}
	return args.args
		.filter { it.groupId == "movie" }
		.map { it.fullId }
		.toSet()
}

/**
 * Grouping values found on a downstream block (typically legacy preprocess that still
 * owns movie.no_frames / pattern from before import owned Grouping).
 */
data class DownstreamMovieGroupingSeed(
	val noFrames: Boolean,
	val source: String,
	val pattern: String,
	val mdocPrefix: Boolean,
	val mdocPrefixSep: String,
	val tiltScheme: String,
)

/**
 * Prefer the nearest downstream node that still has [movie.no_frames]=true — the usual
 * legacy layout when that flag lived on preprocess instead of import.
 */
fun movieGroupingSeedFromDownstream(downstream: List<Node>, pypArgs: Args): DownstreamMovieGroupingSeed? {
	for (node in downstream) {
		val toml = node.newestArgValues()
			?: continue
		val values = toml.toArgValues(pypArgs)
		if (values.movieNoFrames != true) {
			continue
		}
		return DownstreamMovieGroupingSeed(
			noFrames = true,
			source = values.movieSource ?: "pattern",
			pattern = values.moviePattern ?: "TILTSERIES_SCANORD_ANGLE.tif",
			mdocPrefix = values.movieMdocPrefix,
			mdocPrefixSep = values.movieMdocPrefixSep,
			tiltScheme = values.movieTiltScheme,
		)
	}
	return null
}
