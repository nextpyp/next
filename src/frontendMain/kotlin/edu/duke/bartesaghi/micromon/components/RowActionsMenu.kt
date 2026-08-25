package edu.duke.bartesaghi.micromon.components

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.EventListener
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.MouseEvent
import kotlin.math.abs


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
 *
 * Use [toggleCheckMenu] for show/hide lists (columns, detail panels) that stay open while
 * toggling multiple checkboxes.
 */
object RowActionsMenu {

	/** One entry in the actions menu. */
	data class Item(
		val label: String,
		val iconClass: String = "",
		val enabled: Boolean = true,
		val children: List<Item> = emptyList(),
		val isHeader: Boolean = false,
		val isSeparator: Boolean = false,
		/** When non-null, rendered as a checkbox item (checked = true). */
		val checked: Boolean? = null,
		/** Extra classes on a checkbox item's label, eg to colour it. Ignored by the other item kinds. */
		val labelClass: String = "",
		val onClick: () -> Unit = {},
	)

	/**
	 * How far the anchor has to move for a scroll to count as having taken the menu with it.
	 *
	 * Anything smaller is subpixel layout noise rather than the anchor going anywhere.
	 */
	private const val anchorMovedPx = 0.5

	/** The menu currently open, if any (only one can be open at a time). */
	private var openMenu: HTMLElement? = null
	private var openSubmenu: HTMLElement? = null
	private var cleanup: (() -> Unit)? = null
	private var openAnchor: HTMLElement? = null
	private var rebuildItems: (() -> List<Item>)? = null
	private var checkMenuMode = false

	/**
	 * Where the anchor was when the menu was last positioned against it, in viewport coordinates.
	 *
	 * Scrolling is watched in the capture phase, so every scroll container on the page reports here,
	 * including the ones the anchor does not sit inside. A log streaming with Follow on scrolls itself
	 * to the bottom for each chunk that arrives, under a controls row that never moves, which was
	 * dismissing the menu again as fast as it could be opened. So a scroll only dismisses the menu
	 * when it actually moved the anchor out from under it.
	 */
	private var openAnchorTop: Double? = null
	private var openAnchorLeft: Double? = null

	/** Closes the currently open menu, if any. */
	fun closeOpen() {
		cleanup?.invoke()
		cleanup = null
		openSubmenu?.remove()
		openSubmenu = null
		openMenu?.remove()
		openMenu = null
		openAnchor = null
		openAnchorTop = null
		openAnchorLeft = null
		rebuildItems = null
		checkMenuMode = false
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
		open(anchor, items, checkMode = false, itemsBuilder = null)
	}

	/**
	 * Opens the actions menu at a viewport position, typically a right-click.
	 */
	fun toggleAt(clientX: Double, clientY: Double, items: List<Item>, anchor: HTMLElement) {
		if (openMenu != null) {
			closeOpen()
		}
		open(anchor, items, checkMode = false, itemsBuilder = null, atX = clientX, atY = clientY)
	}

	/**
	 * Toggles a checkbox-style menu. The menu stays open while toggling items; call
	 * [itemsBuilder] again after each click so checkbox state stays in sync.
	 */
	fun toggleCheckMenu(anchor: HTMLElement, itemsBuilder: () -> List<Item>) {
		if (openMenu != null && openAnchor === anchor && checkMenuMode) {
			closeOpen()
			return
		}
		if (openMenu != null) {
			closeOpen()
		}
		open(anchor, itemsBuilder(), checkMode = true, itemsBuilder = itemsBuilder)
	}

	private fun closeSubmenu() {
		openSubmenu?.remove()
		openSubmenu = null
	}

	private fun checkboxHtml(checked: Boolean): String {
		val stateClass = if (checked) "checked" else "unchecked"
		val mark = if (checked) "<i class=\"fas fa-check\" aria-hidden=\"true\"></i>" else ""
		return "<span class=\"ft-check $stateClass\" aria-hidden=\"true\">$mark</span>"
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
				item.checked != null -> {
					val link = document.createElement("button") as HTMLElement
					link.setAttribute("type", "button")
					link.className = "dropdown-item ft-check-item"
					link.setAttribute("role", "menuitemcheckbox")
					link.setAttribute("aria-checked", item.checked.toString())
					if (!item.enabled) {
						link.classList.add("disabled")
						link.setAttribute("aria-disabled", "true")
						link.setAttribute("disabled", "true")
					}
					val labelClasses = "ft-check-label ${item.labelClass}".trimEnd()
					link.innerHTML = checkboxHtml(item.checked) + "<span class=\"$labelClasses\">${item.label}</span>"
					if (item.enabled) {
						link.addEventListener("click", { e: Event ->
							e.stopPropagation()
							e.preventDefault()
							item.onClick()
							if (closeOnLeafClick) {
								closeOpen()
							} else {
								rebuildCheckMenu()
							}
						})
					} else {
						link.addEventListener("click", { e: Event ->
							e.stopPropagation()
							e.preventDefault()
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
					val iconHtml = if (item.iconClass.isNotBlank()) {
						"<span class=\"icon\"><i class=\"${item.iconClass}\"></i></span>"
					} else {
						""
					}
					link.innerHTML = iconHtml + "<span>${item.label}</span>"
					if (item.enabled) {
						link.addEventListener("click", { e: Event ->
							e.stopPropagation()
							e.preventDefault()
							closeOpen()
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

	private fun rebuildCheckMenu() {
		val menu = openMenu ?: return
		val builder = rebuildItems ?: return
		val anchor = openAnchor ?: return
		while (menu.firstChild != null) {
			menu.removeChild(menu.firstChild!!)
		}
		appendItems(menu, builder(), closeOnLeafClick = false)
		positionMenu(menu, anchor, alignStart = true)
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

	private fun positionMenu(menu: HTMLElement, anchor: HTMLElement, alignStart: Boolean) {
		val rect = anchor.getBoundingClientRect()
		noteAnchorPosition(anchor)
		val menuRect = menu.getBoundingClientRect()
		var top = rect.bottom + 4.0
		if (top + menuRect.height > window.innerHeight && rect.top - menuRect.height - 4.0 > 0.0) {
			top = rect.top - menuRect.height - 4.0
		}
		var left = if (alignStart) {
			rect.left
		} else {
			rect.right - menuRect.width
		}
		if (left + menuRect.width > window.innerWidth - 4.0) {
			left = (window.innerWidth - menuRect.width - 4.0).coerceAtLeast(4.0)
		}
		if (left < 4.0) {
			left = 4.0
		}
		menu.style.position = "fixed"
		menu.style.top = "${top}px"
		menu.style.left = "${left}px"
		menu.style.zIndex = "3000"
	}

	private fun noteAnchorPosition(anchor: HTMLElement) {
		val rect = anchor.getBoundingClientRect()
		openAnchorTop = rect.top
		openAnchorLeft = rect.left
	}

	/** Whether [anchor] has moved since the menu was positioned against it, eg by a scroll. */
	private fun anchorMoved(anchor: HTMLElement): Boolean {
		val top = openAnchorTop
			?: return true
		val left = openAnchorLeft
			?: return true
		val rect = anchor.getBoundingClientRect()
		return abs(rect.top - top) > anchorMovedPx || abs(rect.left - left) > anchorMovedPx
	}

	private fun positionMenuAt(menu: HTMLElement, clientX: Double, clientY: Double) {
		val menuRect = menu.getBoundingClientRect()
		var left = clientX
		var top = clientY
		if (left + menuRect.width > window.innerWidth - 4.0) {
			left = (clientX - menuRect.width).coerceAtLeast(4.0)
		}
		if (top + menuRect.height > window.innerHeight - 4.0) {
			top = (clientY - menuRect.height).coerceAtLeast(4.0)
		}
		if (left < 4.0) {
			left = 4.0
		}
		if (top < 4.0) {
			top = 4.0
		}
		menu.style.position = "fixed"
		menu.style.top = "${top}px"
		menu.style.left = "${left}px"
		menu.style.zIndex = "3000"
	}

	private fun open(
		anchor: HTMLElement,
		items: List<Item>,
		checkMode: Boolean,
		itemsBuilder: (() -> List<Item>)?,
		atX: Double? = null,
		atY: Double? = null
	) {
		closeOpen()

		val menu = document.createElement("div") as HTMLElement
		menu.className = if (checkMode) {
			"dropdown-menu row-actions-menu ft-check-menu show"
		} else {
			"dropdown-menu row-actions-menu show"
		}
		menu.setAttribute("role", "menu")
		appendItems(menu, items, closeOnLeafClick = !checkMode)

		val body = document.body ?: return
		body.appendChild(menu)
		openMenu = menu
		openAnchor = anchor
		rebuildItems = itemsBuilder
		checkMenuMode = checkMode

		if (atX != null && atY != null) {
			positionMenuAt(menu, atX, atY)
			// the menu is placed at the pointer rather than against the anchor, but it is still the
			// anchor moving that takes it away from what it belongs to
			noteAnchorPosition(anchor)
		} else {
			positionMenu(menu, anchor, alignStart = checkMode)
		}

		val onDocClick = EventListener { e ->
			val target = (e as? MouseEvent)?.target
			val el = target as? HTMLElement
			if (el != null && (menu.contains(el) || openSubmenu?.contains(el) == true || anchor.contains(el))) {
				return@EventListener
			}
			closeOpen()
		}
		val onKey = EventListener { e -> if ((e as KeyboardEvent).key == "Escape") closeOpen() }
		val onResize = EventListener { closeOpen() }
		val onScroll = EventListener {
			if (anchorMoved(anchor)) {
				closeOpen()
			}
		}

		window.setTimeout({
			document.addEventListener("click", onDocClick)
		}, 0)
		document.addEventListener("keydown", onKey)
		window.addEventListener("resize", onResize, true)
		window.addEventListener("scroll", onScroll, true)

		cleanup = {
			document.removeEventListener("click", onDocClick)
			document.removeEventListener("keydown", onKey)
			window.removeEventListener("resize", onResize, true)
			window.removeEventListener("scroll", onScroll, true)
		}
	}
}
