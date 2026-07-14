package edu.duke.bartesaghi.micromon.components

import io.kvision.core.Widget
import io.kvision.html.Div
import kotlinx.browser.document
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.MouseEvent


/**
 * Makes CSS-grid list columns resizable via drag handles on the header row.
 * Widths are stored as CSS variables `--list-col-0` … on [listRoot] and persisted
 * through [loadWidths] / [saveWidths].
 */
object ResizableListColumns {

	data class Column(
		val defaultPx: Int,
		val minPx: Int = 56,
		val maxPx: Int = 720,
		val resizable: Boolean = true,
	)

	// Double-click tracking kept at object scope so it is immune to list re-renders that
	// replace the handle DOM elements between the two clicks (e.g. dashboard/sessions lists
	// rebuild the whole list when sorting or when async stats arrive).
	private const val doubleClickMs = 450.0
	private var lastDownIndex = -1
	private var lastDownTimeMs = 0.0
	private var lastDownWasDrag = false

	fun cssVars(columnCount: Int): String =
		(0 until columnCount).joinToString(" ") { "var(--list-col-$it)" }

	fun apply(
		listRoot: Widget,
		header: Widget,
		columns: List<Column>,
		loadWidths: () -> List<Int>?,
		saveWidths: (List<Int>) -> Unit,
		retryMs: Int = 0,
	) {
		val rootEl = listRoot.getElement() as? HTMLElement
		val headerEl = header.getElement() as? HTMLElement
		if (rootEl == null || headerEl == null) {
			// List may be constructed before it is inserted into the DOM (e.g. BlocksTable init).
			if (retryMs < 500) {
				kotlinx.browser.window.setTimeout({
					apply(listRoot, header, columns, loadWidths, saveWidths, retryMs + 50)
				}, 50)
			}
			return
		}
		val widths = resolveWidths(columns, loadWidths())
		writeWidths(rootEl, widths)
		installHandles(rootEl, headerEl, columns, widths, saveWidths)
	}

	/** Convenience when [header] is the first child of a [Div] list root. */
	fun applyToList(
		listRoot: Div,
		columns: List<Column>,
		loadWidths: () -> List<Int>?,
		saveWidths: (List<Int>) -> Unit,
	) {
		val header = listRoot.getChildren().firstOrNull() as? Widget ?: return
		apply(listRoot, header, columns, loadWidths, saveWidths)
	}

	fun parseStored(raw: String?): List<Int>? {
		if (raw.isNullOrBlank()) return null
		val values = raw.split(',').mapNotNull { it.trim().toIntOrNull() }
		return values.takeIf { it.isNotEmpty() }
	}

	fun formatStored(widths: List<Int>): String =
		widths.joinToString(",")

	private fun resolveWidths(columns: List<Column>, stored: List<Int>?): MutableList<Int> {
		val defaults = columns.map { it.defaultPx }.toMutableList()
		if (stored == null || stored.size != columns.size) {
			return defaults
		}
		return columns.mapIndexed { i, col ->
			stored[i].coerceIn(col.minPx, col.maxPx)
		}.toMutableList()
	}

	private fun writeWidths(rootEl: HTMLElement, widths: List<Int>) {
		widths.forEachIndexed { i, px ->
			rootEl.style.setProperty("--list-col-$i", "${px}px")
		}
	}

	private fun installHandles(
		rootEl: HTMLElement,
		headerEl: HTMLElement,
		columns: List<Column>,
		widths: MutableList<Int>,
		saveWidths: (List<Int>) -> Unit,
	) {
		val cells = headerChildren(headerEl)
		if (cells.size < columns.size) return

		columns.forEachIndexed { index, col ->
			val cell = cells[index]
			cell.classList.add("resizable-col")
			if (!col.resizable) {
				cell.querySelector(".col-resize-handle")?.let { node ->
					node.parentElement?.removeChild(node)
				}
				return@forEachIndexed
			}

			var handle = cell.querySelector(".col-resize-handle") as? HTMLElement
			if (handle == null) {
				handle = document.createElement("div") as HTMLElement
				handle.className = "col-resize-handle"
				handle.title = "Drag to resize column (double-click to fit contents)"
				cell.appendChild(handle)
			} else {
				// Clear previous listener by replacing the node when re-binding after re-render.
				val fresh = handle.cloneNode(false) as HTMLElement
				fresh.title = "Drag to resize column (double-click to fit contents)"
				handle.parentElement?.replaceChild(fresh, handle)
				handle = fresh
			}

			handle.onmousedown = { ev ->
				val me = ev as MouseEvent
				me.preventDefault()
				me.stopPropagation()
				val now = kotlin.js.Date().getTime()
				// Detect a double-click via timestamps kept at object scope (not on the DOM),
				// so it survives list re-renders that replace the handle between the two clicks.
				// Requires the prior click to not have been a drag.
				val isDouble = index == lastDownIndex &&
					(now - lastDownTimeMs) < doubleClickMs &&
					!lastDownWasDrag
				if (isDouble) {
					lastDownIndex = -1
					lastDownTimeMs = 0.0
					// Auto-fit resizes the column now, which shifts the handle out from under
					// the pointer; the resulting click then lands on the header cell and would
					// trigger its sort handler. Swallow that one click in the capture phase.
					suppressNextClickOnce()
					autoFitColumn(rootEl, headerEl, columns, widths, index, saveWidths)
				} else {
					lastDownIndex = index
					lastDownTimeMs = now
					lastDownWasDrag = false
					startDrag(rootEl, columns, widths, index, me.clientX.toDouble(), saveWidths)
				}
			}
			// Swallow clicks so they don't bubble to the header's sort handler (which would
			// re-render the list) when the user is interacting with the resize divider.
			handle.onclick = { ev ->
				val me = ev as MouseEvent
				me.preventDefault()
				me.stopPropagation()
			}
		}
	}

	/**
	 * Resize a column to fit its widest entry (header + all rows), clamped to the column's
	 * min/max. The header and each row are independent grids that all reference the same
	 * `--list-col-N` var, so setting it to `max-content` makes every grid size that track to
	 * its own content; we then take the widest cell across all of them.
	 */
	private fun autoFitColumn(
		rootEl: HTMLElement,
		headerEl: HTMLElement,
		columns: List<Column>,
		widths: MutableList<Int>,
		index: Int,
		saveWidths: (List<Int>) -> Unit,
	) {
		val col = columns[index]

		val previous = rootEl.style.getPropertyValue("--list-col-$index")
		rootEl.style.setProperty("--list-col-$index", "max-content")

		// Reading offsetWidth forces a synchronous reflow, so all measurements below reflect
		// the `max-content` sizing. Measure the index-th cell of every grid row (+ header).
		var measured = 0
		val rows = rootEl.children
		for (i in 0 until rows.length) {
			val rowEl = rows.item(i) as? HTMLElement ?: continue
			if (rowEl.childElementCount <= index) continue
			val cell = rowEl.children.item(index) as? HTMLElement ?: continue
			if (cell.offsetWidth > measured) {
				measured = cell.offsetWidth
			}
		}

		if (previous.isNotEmpty()) {
			rootEl.style.setProperty("--list-col-$index", previous)
		}
		if (measured <= 0) return

		// Small buffer so ellipsis doesn't kick in from sub-pixel rounding.
		val next = (measured + 2).coerceIn(col.minPx, col.maxPx)
		widths[index] = next
		writeWidths(rootEl, widths)
		saveWidths(widths.toList())
	}

	/**
	 * Swallows the next `click` event (capture phase, before it reaches any header sort
	 * handler), then removes itself. Falls back to auto-removing after a short delay in case
	 * no click follows. Used so double-click auto-fit doesn't also sort the column.
	 */
	private fun suppressNextClickOnce() {
		var timeoutId = 0
		var listener: ((Event) -> Unit)? = null
		val remove = {
			listener?.let { document.removeEventListener("click", it, true) }
			if (timeoutId != 0) {
				kotlinx.browser.window.clearTimeout(timeoutId)
				timeoutId = 0
			}
		}
		val l: (Event) -> Unit = { e ->
			e.stopPropagation()
			e.preventDefault()
			remove()
		}
		listener = l
		document.addEventListener("click", l, true)
		timeoutId = kotlinx.browser.window.setTimeout({ remove() }, 400)
	}

	private fun headerChildren(headerEl: HTMLElement): List<HTMLElement> {
		val out = mutableListOf<HTMLElement>()
		val children = headerEl.children
		for (i in 0 until children.length) {
			val el = children.item(i) as? HTMLElement ?: continue
			out.add(el)
		}
		return out
	}

	private fun startDrag(
		rootEl: HTMLElement,
		columns: List<Column>,
		widths: MutableList<Int>,
		index: Int,
		startX: Double,
		saveWidths: (List<Int>) -> Unit,
	) {
		val col = columns[index]
		val startWidth = widths[index]
		rootEl.classList.add("list-columns-resizing")
		document.body?.style?.setProperty("cursor", "col-resize")
		document.body?.style?.setProperty("user-select", "none")

		lateinit var onMove: (Event) -> Unit
		lateinit var onUp: (Event) -> Unit

		onMove = onMove@{ ev ->
			val me = ev as MouseEvent
			val dx = me.clientX - startX
			// Mark as a real drag once the pointer moves, so a following quick click isn't
			// misread as a double-click auto-fit.
			if (kotlin.math.abs(dx) > 2) {
				lastDownWasDrag = true
			}
			val next = (startWidth + dx).toInt().coerceIn(col.minPx, col.maxPx)
			widths[index] = next
			writeWidths(rootEl, widths)
		}

		onUp = onUp@{ _ ->
			document.removeEventListener("mousemove", onMove)
			document.removeEventListener("mouseup", onUp)
			rootEl.classList.remove("list-columns-resizing")
			document.body?.style?.removeProperty("cursor")
			document.body?.style?.removeProperty("user-select")
			saveWidths(widths.toList())
		}

		document.addEventListener("mousemove", onMove)
		document.addEventListener("mouseup", onUp)
	}
}
