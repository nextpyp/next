package edu.duke.bartesaghi.micromon.components

import js.UnshadowedWidget
import js.codemirror.CodeMirrorEditor
import js.codemirror.createPebbleCodeMirror
import io.kvision.html.Div
import io.kvision.html.label
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLTextAreaElement


/**
 * Monospace CodeMirror editor for Pebble/shell cluster template bodies.
 * Falls back to a plain textarea if CodeMirror fails to initialize.
 */
class PebbleCodeEditor(
	initialValue: String,
	labelText: String = "Template body"
) : Div(classes = setOf("form-group", "cluster-template-editor")) {

	private val host = UnshadowedWidget(setOf("cluster-template-codemirror"))
	private var editor: CodeMirrorEditor? = null
	private var fallback: HTMLTextAreaElement? = null
	private var pendingValue: String = initialValue

	var value: String
		get() = editor?.getValue()
			?: fallback?.value
			?: pendingValue
		set(v) {
			pendingValue = v
			editor?.setValue(v)
			fallback?.let { it.value = v }
		}

	init {
		label(labelText)
		add(host)

		host.addAfterInsertHook {
			if (editor != null || fallback != null) {
				return@addAfterInsertHook
			}
			try {
				editor = createPebbleCodeMirror(host.elem, pendingValue).also { cm ->
					fun layout() {
						cm.setSize("100%", "100%")
						cm.refresh()
					}
					// Modal fade-in / max-height layout needs a refresh once visible.
					window.setTimeout({ layout() }, 0)
					window.setTimeout({ layout() }, 150)
				}
			} catch (t: Throwable) {
				console.error("CodeMirror failed; using textarea fallback", t)
				mountFallback()
			}
		}
	}

	private fun mountFallback() {
		host.elem.innerHTML = ""
		val area = document.createElement("textarea") as HTMLTextAreaElement
		area.className = "form-control cluster-template-body-fallback"
		area.rows = 18
		area.value = pendingValue
		host.elem.appendChild(area)
		fallback = area
	}

	fun refreshEditor() {
		editor?.let { cm ->
			cm.setSize("100%", "100%")
			cm.refresh()
		}
	}
}
