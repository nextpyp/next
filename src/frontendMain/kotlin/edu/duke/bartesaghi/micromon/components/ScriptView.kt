package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.batch
import io.kvision.html.*


class ScriptView : Div(classes = setOf("log-view")) {

	companion object {

		private const val nowrapClassname = "nowrap"

		fun fromText(text: String) =
			ScriptView().apply {
				setScript(text)
			}
	}


	class LineElem(lineNum: Int?) : Tr(classes = setOf("log-line")) {

		val contentElem = Td()

		init {
			td {
				lineNum?.let { content = it.toString() }
			}
			add(contentElem)
		}
	}


	private val lines = Table()

	private var nextLineNum = 1

	init {
		// the natural state, which comes from the CSS, is wrapping
		add(lines)
	}

	/**
	 * Wrap or unwrap long lines.
	 *
	 * This view has no controls row of its own: it only ever appears inside the Launch tab, whose
	 * toolbar covers the whole tab, and a size stepper and Wrap pill here would be a second copy of
	 * the two controls already sitting above it. It keeps the `log-view` class regardless, since that
	 * is what its line and scroll styling is scoped to.
	 */
	fun setWrap(wrap: Boolean) {
		if (wrap) {
			lines.removeCssClass(nowrapClassname)
		} else {
			lines.addCssClass(nowrapClassname)
		}
	}

	fun setScript(script: String) {

		lines.removeAll()

		if (script.isBlank()) {
			content = "(the script is empty)"
			return
		} else {
			content = null
		}

		batch {
			for (text in script.lineSequence().iterator()) {
				val line = LineElem(nextLineNum++)
				line.contentElem.content = text
				lines.add(line)
			}
		}
	}
}
