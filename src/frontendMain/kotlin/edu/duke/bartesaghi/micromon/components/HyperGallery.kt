package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.ImageSizes
import edu.duke.bartesaghi.micromon.divideUp
import edu.duke.bartesaghi.micromon.ifNonExistentUsePlaceholder
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.Div
import io.kvision.html.div
import js.ResizeObserver
import js.getHTMLElement
import js.hyperlist.hyperList
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.html.*
import kotlinx.html.dom.append
import kotlinx.html.dom.create
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLImageElement
import kotlin.math.min


/**
 * An image gallery that can efficiently handle a large number of images.
 * Based on the HyperList js library
 */
class HyperGallery<T:HasID>(
	val data: List<T>,
	/** a fallback to use when the true image size isn't known */
	val defaultImageSizes: ImageSizes = ImageSizes(128, 128),
	/** Shares measured thumbnail sizes across galleries of the same kind. */
	private val layoutCacheKey: String = DEFAULT_LAYOUT_CACHE_KEY
) : Div(classes = setOf("hyper-gallery")) {

	companion object {

		private var nextGalleryId = 1

		/**
		 * Last decoded thumbnail pixel size, keyed so later galleries in the same
		 * session can reserve the box before the first image loads.
		 */
		private val cachedImageSizes = HashMap<String, ImageSizes>()

		private const val DEFAULT_LAYOUT_CACHE_KEY = "thumb"

		private fun rememberedImageSizes(key: String): ImageSizes? =
			cachedImageSizes[key]

		private fun rememberImageSizes(key: String, sizes: ImageSizes) {
			if (sizes.width > 0 && sizes.height > 0) {
				cachedImageSizes[key] = sizes
			}
		}

		/**
		 * Remove fixed gallery DOM that escaped its host after a tab switch
		 * (shows up as leftover ID text at the bottom of the page).
		 *
		 * Only scrub truly orphaned lists (no host / host not in the document).
		 * A gallery whose tab is merely hidden still has a connected zero-size host —
		 * do not tear that list down or switching back to Gallery stays blank until refresh.
		 */
		fun scrubOrphanedDom() {
			val lists = document.querySelectorAll(".thumbnails-hyperlist")
			for (i in 0 until lists.length) {
				val el = lists.item(i) as? HTMLElement ?: continue
				val host = el.closest(".hyper-gallery") as? HTMLElement
				if (host == null || !host.isConnected) {
					el.remove()
				}
			}
			// Only scan likely orphan parents — a document-wide `a.thumbnail`
			// query is expensive on pages that already have large DOMs.
			val orphanRoots = arrayOf("body", ".dock-page")
			for (rootSel in orphanRoots) {
				val root = document.querySelector(rootSel) ?: continue
				val kids = root.children
				for (i in 0 until kids.length) {
					val el = kids.item(i) as? HTMLElement ?: continue
					if (el.classList.contains("thumbnail") && el.tagName.equals("A", ignoreCase = true)) {
						el.remove()
					}
				}
			}
		}
	}

	private val galleryId = nextGalleryId++
	private var itemsPerRow: Int = 1

	var html: (T) -> HTMLElement? = { null }
	/** If non-null, the returned string is shown as an overlay on the thumbnail (e.g. "3 ignored"). */
	var overlayLabel: (T) -> String? = { null }
	/** If non-null, shown as a status chip overlay (e.g. Included / Excluded). */
	var statusOverlay: (T) -> String? = { null }
	/** When set, status chips are clickable and invoke this (e.g. toggle include/exclude). */
	var onStatusToggle: ((T) -> Unit)? = null
	/** When false, the item is omitted from the gallery. */
	var itemVisible: (T) -> Boolean = { true }
	/**
	 * Optional Table display order (IDs). When set, thumbnails follow this order
	 * (with any new items appended). When null, shows newest-first.
	 */
	var displayOrderIds: List<String>? = null
		set(value) {
			field = value
			lastDataSize = -1
			update()
		}
	var linker: (T, Int) -> Unit = { _, _ -> }

	var imageSizes: ImageSizes? = null
		set(value) {
			if (field == value) return
			val prev = layoutImageSizes()
			field = value
			if (value != null) {
				rememberImageSizes(layoutCacheKey, value)
			}
			if (prev != layoutImageSizes()) {
				update()
			}
		}

	/** Pixel size used for HyperList geometry and reserved thumbnail boxes. */
	private fun layoutImageSizes(): ImageSizes =
		imageSizes
			?: sizesFromData()
			?: rememberedImageSizes(layoutCacheKey)
			?: defaultImageSizes

	private fun sizesFromData(): ImageSizes? {
		val dims = (data.firstOrNull() as? PreprocessingData)?.imageDims
			?: return null
		if (dims.width.v <= 0 || dims.height.v <= 0) return null
		return ImageSizes.matchingAspect(defaultImageSizes.width, dims)
	}

	var itemPadding: Int = 20
		set(value) {
			field = value
			update()
		}

	private var emptyMessage = div("(No items to show yet)", classes = setOf("empty", "spaced"))

	/**
	 * Newest-first visible items. When null and [visibleCountCached] == [data].size,
	 * the generator indexes [data] directly (fast path: nothing filtered out).
	 */
	private var visibleNewestFirst: Array<IndexedValue<T>>? = null
	private var visibleCountCached: Int = 0
	/** [data].size as of the last cache rebuild or incremental patch. */
	private var lastDataSize: Int = -1

	private fun rebuildVisibleCache() {
		if (data.isEmpty()) {
			visibleNewestFirst = null
			visibleCountCached = 0
			return
		}

		val orderIds = displayOrderIds
		if (orderIds != null) {
			val indexById = HashMap<String, Int>(data.size)
			for (i in data.indices) {
				indexById[data[i].id] = i
			}
			val filtered = ArrayList<IndexedValue<T>>(data.size)
			val seen = HashSet<String>()
			for (id in orderIds) {
				val index = indexById[id] ?: continue
				val item = data[index]
				if (!itemVisible(item)) continue
				filtered.add(IndexedValue(index, item))
				seen.add(id)
			}
			// New items not in the saved/table order — append in source order.
			for (i in data.indices) {
				val item = data[i]
				if (item.id in seen) continue
				if (!itemVisible(item)) continue
				filtered.add(IndexedValue(i, item))
			}
			visibleCountCached = filtered.size
			visibleNewestFirst = filtered.toTypedArray()
			return
		}

		// Count first so the common "everything visible" case does not allocate
		// a full ArrayList/array of IndexedValue (very costly with thousands of images).
		var count = 0
		for (i in data.indices) {
			if (itemVisible(data[i])) count++
		}
		visibleCountCached = count
		if (count == data.size) {
			visibleNewestFirst = null
			return
		}
		val filtered = ArrayList<IndexedValue<T>>(count)
		for (i in data.indices) {
			val item = data[i]
			if (itemVisible(item)) {
				filtered.add(IndexedValue(i, item))
			}
		}
		filtered.reverse()
		visibleNewestFirst = filtered.toTypedArray()
	}

	/**
	 * Live acquisition appends one item (or replaces in place). Avoid scanning tens of
	 * thousands of thumbnails on every websocket event; [rebuildVisibleCache] still runs
	 * when filters, order, or a multi-item jump change membership.
	 */
	private fun tryApplyIncrementalCache(): Boolean {
		if (lastDataSize < 0) {
			return false
		}
		val prev = lastDataSize
		val size = data.size
		if (size == prev) {
			return true
		}
		if (size != prev + 1) {
			return false
		}
		val index = data.lastIndex
		val item = data[index]
		if (!itemVisible(item)) {
			// Fast path indexes [data] directly; a hidden tail item means we must filter.
			return visibleNewestFirst != null || visibleCountCached != prev
		}
		val orderIds = displayOrderIds
		if (orderIds != null) {
			val cached = visibleNewestFirst ?: return false
			visibleNewestFirst = cached + IndexedValue(index, item)
			visibleCountCached += 1
			return true
		}
		if (visibleNewestFirst == null && visibleCountCached == prev) {
			visibleCountCached = size
			return true
		}
		val cached = visibleNewestFirst ?: return false
		visibleNewestFirst = arrayOf(IndexedValue(index, item)) + cached
		visibleCountCached += 1
		return true
	}

	private fun visibleAt(displayIndex: Int): IndexedValue<T> {
		val cached = visibleNewestFirst
		return if (cached != null) {
			// read the datum from [data]: an in-place replacement (eg, a reprocessed item) keeps the cache but not its value
			val index = cached[displayIndex].index
			IndexedValue(index, data[index])
		} else {
			val index = data.lastIndex - displayIndex
			IndexedValue(index, data[index])
		}
	}

	// make a hyperlist, but put multiple items on a single row
	private var hyperlist = hyperList(classes = setOf("thumbnails-hyperlist")) { row ->

		val startIndex = itemsPerRow * row
		val stopIndex = min(startIndex + itemsPerRow, visibleCountCached)

		// create the HTML content for thumbnail images
		// NOTE: don't use KVision's shadow DOM here, use raw DOM nodes,
		// since we're dealing with hyperlist's generator function
		val rowElem = document.create.div()

		for (i in startIndex until stopIndex) {
			val visibleEntry = visibleAt(i)
			val index = visibleEntry.index
			val datum = visibleEntry.value

			rowElem.append(document.create.a("/#", classes = "thumbnail").apply {

				// generate a globally unique id for the element
				id = entryId(index)
				setAttribute("data-datum-id", datum.id)

				// Reserve the thumbnail box before the image decodes so rows
				// don't collapse-then-grow. Sizes are stable within a dataset.
				val thumbSize = layoutImageSizes()
				style.width = "${thumbSize.width}px"
				style.height = "${thumbSize.height}px"

				// get the item HTML from the caller
				html(datum)
					?.let { append(it) }

				// draw a label over the top of it
				append.span(classes = "label") {
					+datum.id
				}

				// include/exclude status chip (top-left)
				statusOverlay(datum)?.let { text ->
					val excluded = text.equals("Excluded", ignoreCase = true)
					val clickable = onStatusToggle != null
					val classes = buildString {
						append("thumbnail-status-overlay ")
						append(if (excluded) "excluded" else "included")
						if (clickable) append(" clickable")
					}
					append(document.create.span(classes = classes).apply {
						this.textContent = text
						if (clickable) {
							this.title = if (excluded) "Click to include" else "Click to exclude"
							onclick = { event ->
								event.preventDefault()
								event.stopPropagation()
								onStatusToggle?.invoke(datum)
							}
						}
					})
				}

				// optional overlay (e.g. ignored views count) — top-right
				overlayLabel(datum)?.let { text ->
					append(document.create.span(classes = "thumbnail-overlay").apply {
						this.textContent = text
					})
				}

				// wire up events
				onclick = { event ->
					linker(datum, index)
					event.preventDefault()
				}
			})
		}

		rowElem
	}

	init {
		// Observe the gallery host (not only the hyperlist). Tab hide/show changes the
		// host size; the hyperlist is often detached while hidden, so observing it alone
		// never remounts when returning to Gallery.
		var lastW = -1.0
		var lastH = -1.0
		val observer = ResizeObserver e@{ entries ->
			val rect = entries.firstOrNull()?.contentRect ?: return@e
			if (rect.width == lastW && rect.height == lastH) return@e
			lastW = rect.width
			lastH = rect.height
			update()
		}
		addAfterInsertHook {
			getHTMLElement()?.let { host ->
				observer.observe(host)
			}
			window.requestAnimationFrame {
				update()
			}
		}
	}

	/**
	 * Returns an HTML image element that sets the imageSizes of the gallery
	 * on the first image load
	 */
	fun listenToImageSize(img: HTMLImageElement): HTMLImageElement {

		img.ifNonExistentUsePlaceholder(ImageSize.Small)

		// Size the img to the reserved box immediately (attributes also help
		// the browser skip intrinsic-size layout once the file arrives).
		val thumbSize = layoutImageSizes()
		img.width = thumbSize.width
		img.height = thumbSize.height

		// Measure once so a non-square dataset can correct the reserved box.
		if (imageSizes == null) {
			img.onload = {

				if (imageSizes == null) {
					val w = img.naturalWidth
					val h = img.naturalHeight
					if (w > 0 && h > 0) {
						// leave this one in, might make debugging easier someday, and it won't generate much log spam
						console.log("HyperGallery: img load", img.src, w, h)
						imageSizes = ImageSizes(w, h)
					}
				}
			}
		}

		return img
	}

	/**
	 * Call after changing the data list to refresh the hyper list
	 */
	fun update() {

		if (!tryApplyIncrementalCache()) {
			rebuildVisibleCache()
		}
		lastDataSize = data.size

		// update the empty message
		emptyMessage.visible = visibleCountCached == 0
		emptyMessage.content = when {
			data.isEmpty() -> "(No items to show yet)"
			else -> "(No items match visibility filters)"
		}

		val imageSizes = layoutImageSizes()

		// get the new client area, if any
		val elem = getHTMLElement()
		val hostHidden = elem == null || !elem.isConnected || (elem.clientWidth == 0 && elem.clientHeight == 0)
		if (hostHidden) {
			// Detach the fixed hyperlist while the gallery tab isn't showing.
			detachHyperlist()
			return
		}
		val host = elem!!
		hyperlist.elem.style.visibility = ""
		hyperlist.elem.style.display = ""
		if (hyperlist.elem.parentElement != host) {
			host.appendChild(hyperlist.elem)
		}

		// our CSS puts a `fixed` position on hyperlist (ie, window-relative), so the scrolling works correctly,
		// so move the top to be just below the tabs, so it looks like was actually positioned using the usual 'static' rules
		val bbox = host.getBoundingClientRect()
		val topPx = bbox.top.toInt().coerceAtLeast(0)
		val leftPx = bbox.left.toInt().coerceAtLeast(0)
		val rightPx = (window.innerWidth - bbox.right).toInt().coerceAtLeast(0)
		hyperlist.elem.style.top = "${topPx}px"
		hyperlist.elem.style.left = "${leftPx}px"
		hyperlist.elem.style.right = "${rightPx}px"
		hyperlist.elem.style.bottom = "0px"

		// Tell HyperList the real viewport height so virtualization stays correct
		// even if CSS height computation is ambiguous during layout.
		val viewportHeight = (window.innerHeight - topPx).coerceAtLeast(100)
		hyperlist.config.height = viewportHeight

		// also update the number of items per row based on the client width
		// NOTE: add a fudge factor to err on the side of putting fewer items on a single row,
		//       rather than have the browser try to wrap lines on us, or clip off the ends
		val fudge = 10
		val widthPx = bbox.width.toInt().takeIf { it > 0 }
			?: host.clientWidth.takeIf { it > 0 }
			?: (window.innerWidth - leftPx - rightPx).coerceAtLeast(100)
		itemsPerRow = maxOf(1, widthPx / (imageSizes.width + itemPadding + fudge))

		// update hyperlist config
		hyperlist.config.total = visibleCountCached.divideUp(itemsPerRow).coerceAtLeast(1)
		hyperlist.config.itemHeight = imageSizes.height + itemPadding

		hyperlist.refreshHyperList()
	}

	private fun entryId(index: Int): String =
		"hyper-gallery-entry-$galleryId-$index"

	private fun indexFromEntryId(id: String): Int? {
		val prefix = "hyper-gallery-entry-$galleryId-"
		if (!id.startsWith(prefix)) return null
		return id.removePrefix(prefix).toIntOrNull()
	}

	fun elem(index: Int): HTMLElement? =
		document.getElementById(entryId(index))
			as? HTMLElement

	/**
	 * Fast path after include/exclude toggles: patch on-screen status chips in place
	 * when the visible set is unchanged; only rebuild HyperList when items appear/disappear.
	 *
	 * @param membershipMayChange false when both Included and Excluded are shown (a status
	 *   flip cannot hide/show items) — skips O(n) visibility scans entirely.
	 * @param changedId when set and membership is unchanged, patch only that chip.
	 */
	fun refreshAfterInclusionChange(membershipMayChange: Boolean = true, changedId: String? = null) {
		val elem = getHTMLElement()
		val hostHidden = elem == null || !elem.isConnected || (elem.clientWidth == 0 && elem.clientHeight == 0)
		if (hostHidden) {
			// Keep caches in sync while the Gallery tab is hidden; remount happens via
			// the host ResizeObserver when the tab is shown again.
		if (membershipMayChange) {
			rebuildVisibleCache()
			lastDataSize = data.size
				emptyMessage.visible = visibleCountCached == 0
				emptyMessage.content = when {
					data.isEmpty() -> "(No items to show yet)"
					else -> "(No items match visibility filters)"
				}
			}
			detachHyperlist()
			return
		}

		// List was detached while we were on another tab — full remount.
		if (hyperlist.elem.parentElement != elem) {
			update()
			return
		}

		if (!membershipMayChange) {
			emptyMessage.visible = data.isEmpty()
			patchStatusOverlays(changedId)
			return
		}

		val prevCount = visibleCountCached
		rebuildVisibleCache()
		lastDataSize = data.size

		emptyMessage.visible = visibleCountCached == 0
		emptyMessage.content = when {
			data.isEmpty() -> "(No items to show yet)"
			else -> "(No items match visibility filters)"
		}

		if (visibleCountCached == prevCount) {
			// Same membership — only labels flipped; avoid recreating images.
			patchStatusOverlays(changedId)
			return
		}

		// An item was shown/hidden — refresh list content (keep current layout geometry).
		val imageSizes = layoutImageSizes()
		hyperlist.config.total = visibleCountCached.divideUp(itemsPerRow).coerceAtLeast(1)
		hyperlist.config.itemHeight = imageSizes.height + itemPadding
		hyperlist.refreshHyperList()
	}

	private fun detachHyperlist() {
		hyperlist.elem.style.visibility = "hidden"
		hyperlist.elem.style.display = "none"
		hyperlist.elem.remove()
	}

	private fun patchStatusOverlays(changedId: String?) {
		if (changedId != null) {
			val thumb = findThumbnailByDatumId(changedId) ?: return
			patchStatusOverlayOnThumb(thumb)
			return
		}
		val thumbs = hyperlist.elem.querySelectorAll("a.thumbnail")
		for (i in 0 until thumbs.length) {
			val thumb = thumbs.item(i) as? HTMLElement ?: continue
			patchStatusOverlayOnThumb(thumb)
		}
	}

	private fun findThumbnailByDatumId(datumId: String): HTMLElement? {
		val thumbs = hyperlist.elem.querySelectorAll("a.thumbnail")
		for (i in 0 until thumbs.length) {
			val thumb = thumbs.item(i) as? HTMLElement ?: continue
			if (thumb.getAttribute("data-datum-id") == datumId) {
				return thumb
			}
		}
		return null
	}

	private fun patchStatusOverlayOnThumb(thumb: HTMLElement) {
		val index = indexFromEntryId(thumb.id) ?: return
		val datum = data.getOrNull(index) ?: return
		val text = statusOverlay(datum) ?: return
		val excluded = text.equals("Excluded", ignoreCase = true)
		val clickable = onStatusToggle != null
		val chip = thumb.querySelector(".thumbnail-status-overlay") as? HTMLElement
			?: return
		chip.textContent = text
		chip.classList.remove("included", "excluded", "clickable")
		chip.classList.add(if (excluded) "excluded" else "included")
		if (clickable) {
			chip.classList.add("clickable")
			chip.title = if (excluded) "Click to include" else "Click to exclude"
		} else {
			chip.title = ""
		}
	}
}