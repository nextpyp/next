package js.micromonbild

import org.w3c.dom.HTMLElement

external interface BildOccupancyRange {
	/** Share of particles in the least occupied drawn orientation. */
	val min: Double
	/** Share of particles in the most occupied drawn orientation. */
	val max: Double
}

@JsModule("micromon-bild")
@JsNonModule
external object MicromonBild {

	class Viewer {
		fun init(element: HTMLElement)
		fun load(text: String): Int
		fun resize(width: Int, height: Int)
		fun reset()
		fun setAxesVisible(visible: Boolean)
		/** Null until a distribution has been loaded. */
		fun occupancyRange(): BildOccupancyRange?
		fun dispose()
	}
}
