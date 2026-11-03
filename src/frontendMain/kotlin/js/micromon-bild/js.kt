package js.micromonbild

import org.w3c.dom.HTMLElement

@JsModule("micromon-bild")
@JsNonModule
external object MicromonBild {

	class Viewer {
		fun init(element: HTMLElement)
		fun load(text: String): Int
		fun resize(width: Int, height: Int)
		fun reset()
		fun dispose()
	}
}
