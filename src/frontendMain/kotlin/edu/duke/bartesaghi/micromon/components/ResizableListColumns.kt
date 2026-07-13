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
				handle.title = "Drag to resize column"
				cell.appendChild(handle)
			} else {
				// Clear previous listener by replacing the node when re-binding after re-render.
				val fresh = handle.cloneNode(false) as HTMLElement
				fresh.title = "Drag to resize column"
				handle.parentElement?.replaceChild(fresh, handle)
				handle = fresh
			}

			handle.onmousedown = { ev ->
				val me = ev as MouseEvent
				me.preventDefault()
				me.stopPropagation()
				startDrag(rootEl, columns, widths, index, me.clientX.toDouble(), saveWidths)
			}
		}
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
