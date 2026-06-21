package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import io.kvision.html.*
import io.kvision.html.div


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


	private val wrapPill = LogFilterPill(
		value = Storage.logWrapLines ?: true,
		label = "Wrap",
		title = "Wrap long lines",
	).apply {
		onChange = { value ->
			Storage.logWrapLines = value
			if (value) {
				this@ScriptView.lines.removeCssClass(nowrapClassname)
			} else {
				this@ScriptView.lines.addCssClass(nowrapClassname)
			}
		}
	}

	private val fontSizeControl = LogFontSizeControl()

	private val lines = Table()

	private var nextLineNum = 1

	init {

		// the natural state (which comes from the CSS) is wrapping
		// so if we're starting with norwap, we need to change the css here
		if (!wrapPill.value) {
			lines.addCssClass(nowrapClassname)
		}

		// layout the elements
		div(classes = setOf("controls")) {
			add(this@ScriptView.fontSizeControl)
			add(this@ScriptView.wrapPill)
		}
		add(lines)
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
