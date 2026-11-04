package js.micromoniso

import org.w3c.dom.HTMLElement

@JsModule("micromon-iso")
@JsNonModule
external object MicromonIso {

	class IsoViewer {
		fun init(host: HTMLElement, controls: HTMLElement, size: Int)
		fun setCallbacks(onAddMap: () -> Unit, onCloseMap: (Int) -> Unit, onReorder: (Int, Int) -> Unit)
		fun ensureSlot(slot: Int)
		fun slotPicker(slot: Int): HTMLElement?
		fun setSlotLabel(slot: Int, label: String)
		fun setMap(slot: Int, data: Any?)
		fun clearMap(slot: Int)
		fun removeSlot(slot: Int)
		fun setLayoutSeparate(separate: Boolean)
		fun hasMap(slot: Int): Boolean
		fun resize(size: Int): Int
		fun dispose()
	}
}
