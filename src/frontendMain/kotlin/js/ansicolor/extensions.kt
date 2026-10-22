package js.ansicolor

import edu.duke.bartesaghi.micromon.components.LogLevelColors
import edu.duke.bartesaghi.micromon.stripAnsiControls
import io.kvision.core.Container
import io.kvision.html.Span
import js.JsIterator
import kotlinx.browser.document
import org.w3c.dom.HTMLElement
import org.w3c.dom.Node


fun Container.addAnsiContent(text: String, format: Boolean = true) {
	if (format) {
		JsIterator<SegmentInfo>(Ansicolor.parse(text))
			.asSequence()
			.map { it.toSpan() }
			.forEach { add(it) }
	} else {
		add(Span(text.stripAnsi()))
	}
}

fun String.stripAnsi(): String =
	stripAnsiControls()

fun SegmentInfo.toSpan(): Span {

	val span = Span(classes = levelClass()?.let { setOf(it) } ?: emptySet())
	span.content = text
	// In the same vnode as the letters. A colour applied on a later pass fades from the body text,
	// which is black, and INFO is the one that shows it.
	span.setStyle("transition", "none")
	val fixed = levelCssColor()

	// attempt to parse the CSS string into something KVision can understand
	// (just so it can render it back into the original CSS string again ... *sigh*)
	forEachStyle { name, value ->
		if (name.equals("color", ignoreCase = true) && fixed != null) {
			span.setStyle("color", fixed)
			return@forEachStyle
		}
		span.setStyle(name, value)
	}
	if (fixed != null) {
		span.setStyle("color", fixed)
	}

	return span
}

/**
 * The segments of [text] as plain DOM, for log content that is built without widgets.
 *
 * The KVision counterpart is [addAnsiContent], which this is otherwise the same as; see
 * `LogView.appendParsedLogLine` for why some of the log is drawn this way.
 */
fun Node.appendAnsiContent(text: String) {
	JsIterator<SegmentInfo>(Ansicolor.parse(text))
		.asSequence()
		.forEach { appendChild(it.toElem()) }
}

fun SegmentInfo.toElem(): HTMLElement {

	val elem = document.createElement("span") as HTMLElement
	elem.textContent = text
	levelClass()?.let { elem.className = it }
	elem.style.setProperty("transition", "none", "important")
	val fixed = levelCssColor()

	forEachStyle { name, value ->
		if (name.equals("color", ignoreCase = true) && fixed != null) {
			return@forEachStyle
		}
		elem.style.setProperty(name, value)
	}
	if (fixed != null) {
		elem.style.setProperty("color", fixed, "important")
	}

	return elem
}

/**
 * A class for the level word itself, so its colour is in the stylesheet on the first paint.
 *
 * The inline colour from the ANSI codes arrives as a style on that same span. Without the class,
 * INFO is ordinary text until that style is applied, and it fades from black to green. WARNING's
 * ANSI colour is already the colour the row uses, so it never shows that fade.
 */
private fun SegmentInfo.levelClass(): String? =
	when (text.trim()) {
		"INFO" -> "log-level-info"
		"WARNING" -> "log-level-warning"
		"ERROR", "CRITICAL" -> "log-level-error"
		"DEBUG" -> "log-level-debug"
		"TRACE" -> "log-level-trace"
		else -> null
	}

/** The colour the level word is drawn in, as a literal, so it is set before the span is shown. */
private fun SegmentInfo.levelCssColor(): String? =
	when (levelClass()) {
		"log-level-info" -> LogLevelColors.info.cssHex()
		"log-level-warning" -> LogLevelColors.warning.cssHex()
		"log-level-error" -> LogLevelColors.error.cssHex()
		"log-level-debug" -> LogLevelColors.debug.cssHex()
		"log-level-trace" -> LogLevelColors.trace.cssHex()
		else -> null
	}

private fun Int.cssHex(): String =
	"#${toString(16).padStart(6, '0')}"

/** The library's CSS string for this segment, one property at a time, in the app's colours. */
private inline fun SegmentInfo.forEachStyle(block: (String, String) -> Unit) {
	for (nameValue in css.split(';')) {
		val parts = nameValue.split(':')
			.map { it.trim() }
		if (parts.size < 2) {
			continue
		}
		block(parts[0], parts[1].recoloredForApp())
	}
}

/**
 * The library's colours for the levels pyp logs in, mapped to the ones the app draws a level in.
 *
 * pyp colours a record's level with plain ANSI codes - green for INFO, red for ERROR and CRITICAL, cyan
 * for DEBUG - which the library resolves from a palette of display colours, brighter on white than
 * anything else in the app. [LogLevelColors] is where they land, so a file's records look like the
 * streaming records they follow rather than lighting up in terminal colours.
 *
 * Keyed on the CSS the library emits, up to the alpha, which it halves for dim text. The bright entries
 * are for bold text, which resolves to the light variant of its colour - so bold INFO still lands on the
 * same green as the plain kind, which is the library's own now that INFO is drawn in it. Two of pyp's
 * levels need no entry at all, their ANSI colours being the app's already: yellow is #cc6600, the
 * warning colour, and magenta is #cc00cc, the trace one.
 */
private val paletteChannels = mapOf(
	"rgba(0,204,0," to LogLevelColors.info.channels(), // green
	"rgba(51,204,51," to LogLevelColors.info.channels(), // bright green
	"rgba(204,0,0," to LogLevelColors.error.channels(), // red
	"rgba(255,51,0," to LogLevelColors.error.channels(), // bright red
	"rgba(0,153,255," to LogLevelColors.debug.channels(), // cyan
)

/** A packed colour as `r,g,b`, the way the library writes the channels it emits. */
private fun Int.channels(): String =
	"${(this shr 16) and 0xff},${(this shr 8) and 0xff},${this and 0xff}"

/** Swap a colour the library resolved for the app's, keeping the alpha it asked for. */
private fun String.recoloredForApp(): String =
	paletteChannels.entries
		.firstOrNull { startsWith(it.key) }
		?.let { "rgba(${it.value},${removePrefix(it.key)}" }
		?: this
