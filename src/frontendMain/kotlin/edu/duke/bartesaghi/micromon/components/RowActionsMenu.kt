package edu.duke.bartesaghi.micromon.components

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.EventListener
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.MouseEvent


/**
 * A single overflow ("kebab") menu of row actions for use inside table rows and cards.
 *
 * The trigger is a compact "⋮" icon button; clicking it opens a floating menu that is
 * appended to `<body>` and positioned with `position: fixed`. This is important because the
 * table body is a scroll container (`overflow: auto`): a normal Bootstrap dropdown rendered
 * inside a row would be clipped, whereas this menu floats above everything.
 *
 * The menu reuses Bootstrap's `.dropdown-menu` / `.dropdown-item` styles for a consistent look.
 * Items may nest children (flyout submenu) and may be disabled.
 */
object RowActionsMenu {

	/** One entry in the actions menu. */
	data class Item(
		val label: String,
		val iconClass: String,
		val enabled: Boolean = true,
		val children: List<Item> = emptyList(),
		val isHeader: Boolean = false,
		val isSeparator: Boolean = false,
		val onClick: () -> Unit = {},
	)

	/** The menu currently open, if any (only one can be open at a time). */
	private var openMenu: HTMLElement? = null
	private var openSubmenu: HTMLElement? = null
	private var cleanup: (() -> Unit)? = null

	/** Closes the currently open menu, if any. */
	fun closeOpen() {
		cleanup?.invoke()
		cleanup = null
		openSubmenu?.remove()
		openSubmenu = null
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

	private fun closeSubmenu() {
		openSubmenu?.remove()
		openSubmenu = null
	}

	private fun appendItems(menu: HTMLElement, items: List<Item>, closeOnLeafClick: Boolean) {
		for (item in items) {
			when {
				item.isSeparator -> {
					val sep = document.createElement("div") as HTMLElement
					sep.className = "dropdown-divider"
					menu.appendChild(sep)
				}
				item.isHeader -> {
					val header = document.createElement("h6") as HTMLElement
					header.className = "dropdown-header"
					header.textContent = item.label
					menu.appendChild(header)
				}
				item.children.isNotEmpty() -> {
					val link = document.createElement("button") as HTMLElement
					link.setAttribute("type", "button")
					link.className = "dropdown-item row-actions-submenu-trigger"
					if (!item.enabled) {
						link.classList.add("disabled")
						link.setAttribute("aria-disabled", "true")
					}
					link.innerHTML =
						"<span class=\"icon\"><i class=\"${item.iconClass}\"></i></span>" +
							"<span class=\"row-actions-label\">${item.label}</span>" +
							"<span class=\"row-actions-caret\"><i class=\"fas fa-caret-right\"></i></span>"
					if (item.enabled) {
						link.addEventListener("mouseenter", { e: Event ->
							e.stopPropagation()
							showSubmenu(link, item.children)
						})
						link.addEventListener("click", { e: Event ->
							e.stopPropagation()
							e.preventDefault()
							showSubmenu(link, item.children)
						})
					}
					menu.appendChild(link)
				}
				else -> {
					val link = document.createElement("button") as HTMLElement
					link.setAttribute("type", "button")
					link.className = "dropdown-item"
					if (!item.enabled) {
						link.classList.add("disabled")
						link.setAttribute("aria-disabled", "true")
						link.setAttribute("disabled", "true")
					}
					link.innerHTML =
						"<span class=\"icon\"><i class=\"${item.iconClass}\"></i></span>" +
							"<span>${item.label}</span>"
					if (item.enabled) {
						link.addEventListener("click", { e: Event ->
							e.stopPropagation()
							e.preventDefault()
							if (closeOnLeafClick) {
								closeOpen()
							}
							item.onClick()
						})
					} else {
						link.addEventListener("click", { e: Event ->
							e.stopPropagation()
							e.preventDefault()
						})
					}
					menu.appendChild(link)
				}
			}
		}
	}

	private fun showSubmenu(anchor: HTMLElement, children: List<Item>) {
		closeSubmenu()
		val submenu = document.createElement("div") as HTMLElement
		submenu.className = "dropdown-menu row-actions-menu row-actions-submenu show"
		appendItems(submenu, children, closeOnLeafClick = true)

		val body = document.body ?: return
		body.appendChild(submenu)
		openSubmenu = submenu

		val rect = anchor.getBoundingClientRect()
		val menuRect = submenu.getBoundingClientRect()
		var left = rect.right + 2.0
		if (left + menuRect.width > window.innerWidth - 4.0) {
			left = rect.left - menuRect.width - 2.0
		}
		if (left < 4.0) {
			left = 4.0
		}
		var top = rect.top
		if (top + menuRect.height > window.innerHeight - 4.0) {
			top = (window.innerHeight - menuRect.height - 4.0).coerceAtLeast(4.0)
		}
		submenu.style.position = "fixed"
		submenu.style.top = "${top}px"
		submenu.style.left = "${left}px"
		submenu.style.zIndex = "3001"
	}

	private fun open(anchor: HTMLElement, items: List<Item>) {

		closeOpen()

		val menu = document.createElement("div") as HTMLElement
		menu.className = "dropdown-menu row-actions-menu show"
		appendItems(menu, items, closeOnLeafClick = true)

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
		val onDocClick = EventListener { e ->
			val target = (e as? MouseEvent)?.target
			val el = target as? HTMLElement
			if (el != null && (menu.contains(el) || openSubmenu?.contains(el) == true)) {
				return@EventListener
			}
			closeOpen()
		}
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
