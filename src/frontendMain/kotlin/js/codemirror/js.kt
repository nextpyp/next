package js.codemirror

import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLTextAreaElement
import io.kvision.require
import kotlinx.browser.document


/**
 * CodeMirror 5 instance API we use for the cluster template editor.
 * Loaded via require() so static helpers live on the same object modes attach to.
 */
external interface CodeMirrorEditor {
	fun getValue(separator: String = definedExternally): String
	fun setValue(content: String)
	fun refresh()
	fun focus()
	fun setSize(width: dynamic, height: dynamic)
}


/** Same module instance modes register on (`require("codemirror")`). */
private val cmCtor: dynamic = require("codemirror")

private var modesReady = false

private fun ensureModes() {
	if (modesReady) {
		return
	}

	// Side-effect imports register on the same CommonJS CodeMirror export.
	require("codemirror/mode/shell/shell.js")
	require("codemirror/mode/jinja2/jinja2.js")
	require("codemirror/addon/mode/multiplex.js")

	try {
		cmCtor.defineMode("pebble-shell") { config: dynamic, _: dynamic ->
			val shell = cmCtor.getMode(config, "text/x-sh")
			val jinja = cmCtor.getMode(config, "jinja2")
			fun overlay(openTag: String, closeTag: String): dynamic {
				val o = js("{}")
				o.open = openTag
				o.close = closeTag
				o.mode = jinja
				o.parseDelimiters = true
				return o
			}
			cmCtor.multiplexingMode(
				shell,
				overlay("{{", "}}"),
				overlay("{%", "%}"),
				overlay("{#", "#}")
			)
		}
	} catch (t: Throwable) {
		console.warn("Failed to register pebble-shell mode; will use shell mode", t)
	}

	modesReady = true
}

fun createPebbleCodeMirror(host: HTMLElement, value: String): CodeMirrorEditor {
	ensureModes()

	host.innerHTML = ""
	val textarea = document.createElement("textarea") as HTMLTextAreaElement
	textarea.value = value
	host.appendChild(textarea)

	fun options(modeName: String): dynamic {
		val o = js("{}")
		o.mode = modeName
		o.theme = "idea"
		o.lineNumbers = true
		o.lineWrapping = false
		o.indentUnit = 4
		o.tabSize = 4
		o.indentWithTabs = false
		o.viewportMargin = 50
		return o
	}

	return try {
		cmCtor.fromTextArea(textarea, options("pebble-shell")) as CodeMirrorEditor
	} catch (t: Throwable) {
		console.warn("pebble-shell mode failed; falling back to shell", t)
		// fromTextArea may have partially replaced the textarea — rebuild and retry.
		host.innerHTML = ""
		val retry = document.createElement("textarea") as HTMLTextAreaElement
		retry.value = value
		host.appendChild(retry)
		cmCtor.fromTextArea(retry, options("text/x-sh")) as CodeMirrorEditor
	}
}
