package edu.duke.bartesaghi.micromon.components

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.EventListener
import org.w3c.dom.events.KeyboardEvent


/**
 * A single overflow ("kebab") menu of row actions for use inside table rows.
 *
 * The trigger is a compact "⋮" icon button; clicking it opens a floating menu that is
 * appended to `<body>` and positioned with `position: fixed`. This is important because the
 * table body is a scroll container (`overflow: auto`): a normal Bootstrap dropdown rendered
 * inside a row would be clipped, whereas this menu floats above everything.
 *
 * The menu reuses Bootstrap's `.dropdown-menu` / `.dropdown-item` styles for a consistent look.
 */
object RowActionsMenu {

	/** One entry in the actions menu. */
	data class Item(
		val label: String,
		val iconClass: String,
		val onClick: () -> Unit
	)

	/** The menu currently open, if any (only one can be open at a time). */
	private var openMenu: HTMLElement? = null
	private var cleanup: (() -> Unit)? = null

	/** Closes the currently open menu, if any. */
	fun closeOpen() {
		cleanup?.invoke()
		cleanup = null
		openMenu?.remove()
		openMenu = null
	}

	/**
	 * Toggles the actions menu anchored to [anchor]. If a menu is already open it is closed
	 * (so clicking the same trigger again dismisses it).
	 */
	fun toggle(anchor: HTMLElement, items: List<Item>) {
		if (openMenu != null) {
			closeOpen()
			return
		}
		open(anchor, items)
	}

	private fun open(anchor: HTMLElement, items: List<Item>) {

		closeOpen()

		val menu = document.createElement("div") as HTMLElement
		menu.className = "dropdown-menu row-actions-menu show"

		for (item in items) {
			val link = document.createElement("button") as HTMLElement
			link.setAttribute("type", "button")
			link.className = "dropdown-item"
			link.innerHTML = "<span class=\"icon\"><i class=\"${item.iconClass}\"></i></span><span>${item.label}</span>"
			link.addEventListener("click", { e: Event ->
				e.stopPropagation()
				e.preventDefault()
				closeOpen()
				item.onClick()
			})
			menu.appendChild(link)
		}

		val body = document.body ?: return
		body.appendChild(menu)
		openMenu = menu

		// position below the anchor, right-aligned; flip above if it would overflow the viewport
		val rect = anchor.getBoundingClientRect()
		val menuRect = menu.getBoundingClientRect()
		var top = rect.bottom + 2.0
		if (top + menuRect.height > window.innerHeight && rect.top - menuRect.height - 2.0 > 0.0) {
			top = rect.top - menuRect.height - 2.0
		}
		var left = rect.right - menuRect.width
		if (left < 4.0) {
			left = 4.0
		}
		menu.style.position = "fixed"
		menu.style.top = "${top}px"
		menu.style.left = "${left}px"
		menu.style.zIndex = "3000"

		// dismiss handlers
		val onDocClick = EventListener { closeOpen() }
		val onKey = EventListener { e -> if ((e as KeyboardEvent).key == "Escape") closeOpen() }
		// any scroll (e.g. of the table body) would leave the fixed menu mispositioned, so just close it
		val onScrollOrResize = EventListener { closeOpen() }

		// defer registering the document click so the click that opened the menu doesn't immediately close it
		window.setTimeout({
			document.addEventListener("click", onDocClick)
		}, 0)
		document.addEventListener("keydown", onKey)
		window.addEventListener("resize", onScrollOrResize, true)
		window.addEventListener("scroll", onScrollOrResize, true)

		cleanup = {
			document.removeEventListener("click", onDocClick)
			document.removeEventListener("keydown", onKey)
			window.removeEventListener("resize", onScrollOrResize, true)
			window.removeEventListener("scroll", onScrollOrResize, true)
		}
	}
}
