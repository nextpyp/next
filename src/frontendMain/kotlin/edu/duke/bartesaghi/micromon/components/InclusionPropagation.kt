package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.onClick
import edu.duke.bartesaghi.micromon.services.HasID
import io.kvision.core.Container
import io.kvision.html.Div
import io.kvision.html.Span
import kotlinx.browser.document
import org.w3c.dom.HTMLElement


/** What changed in [InclusionPropagation] — drives Gallery/Live refresh strategy. */
enum class InclusionChangeKind {
	/** Include/exclude of a datum (status pill). */
	ExcludedIds,
	/** Show included / Show excluded visibility filters. */
	VisibilityFilters,
	/** Table display order (sort) changed. */
	DisplayOrder
}


/**
 * Propagates FilterTable include/exclude status to Gallery overlays and Live pills,
 * and provides show/hide toggles for included vs excluded items.
 *
 * @param orderOwnerId job/session id used to persist Table display order in localStorage
 */
class InclusionPropagation(
	private val orderOwnerId: String? = null
) {

	/** Shared mutable set (often FilterTable's own) — mutated in place; never copied on toggle. */
	private var excludedIds: MutableSet<String> = HashSet()
	/** Last single-item toggle id, for Gallery to patch one chip without scanning. */
	private var lastChangedDatumId: String? = null
	private var filterTable: FilterTable<*>? = null
	private val listeners = ArrayList<(InclusionChangeKind) -> Unit>()
	private var datumTabListener: ((InclusionChangeKind) -> Unit)? = null
	private var displayOrderIds: List<String>? =
		orderOwnerId
			?.let { Storage.filterTableDisplayOrder(it) }
			?.takeIf { it.isNotEmpty() }

	var showIncluded: Boolean
		get() = Storage.inclusionShowIncluded != false
		set(value) {
			if (value == showIncluded) return
			Storage.inclusionShowIncluded = value
			notifyListeners(InclusionChangeKind.VisibilityFilters)
		}

	var showExcluded: Boolean
		get() = Storage.inclusionShowExcluded != false
		set(value) {
			if (value == showExcluded) return
			Storage.inclusionShowExcluded = value
			notifyListeners(InclusionChangeKind.VisibilityFilters)
		}

	fun displayOrderIds(): List<String>? =
		displayOrderIds

	fun setDisplayOrder(ids: List<String>) {
		if (ids == displayOrderIds) return
		displayOrderIds = ids.takeIf { it.isNotEmpty() }
		orderOwnerId?.let { owner ->
			Storage.setFilterTableDisplayOrder(owner, ids)
		}
		notifyListeners(InclusionChangeKind.DisplayOrder)
	}

	fun isExcluded(id: String): Boolean =
		id in excludedIds

	fun isVisible(id: String): Boolean {
		val excluded = id in excludedIds
		return if (excluded) showExcluded else showIncluded
	}

	fun statusLabel(id: String): String =
		if (id in excludedIds) "Excluded" else "Included"

	/**
	 * O(1) Included/Excluded counts for the visibility bar.
	 * Uses [excludedIds].size (same approach as FilterTable's live line).
	 */
	fun counts(totalItems: Int): Pair<Int, Int> {
		val excluded = excludedIds.size.coerceIn(0, totalItems)
		return (totalItems - excluded) to excluded
	}

	fun canToggle(): Boolean =
		filterTable?.writable ?: true

	/** Toggle include/exclude via the attached FilterTable (keeps Table/Gallery/Live in sync). */
	fun toggleExcluded(id: String): Boolean {
		val table = filterTable
		if (table != null) {
			return table.toggleExcluded(id)
		}
		// Table tab not opened yet — mutate the local set in place (no full-set copies).
		if (id in excludedIds) {
			excludedIds.remove(id)
		} else {
			excludedIds.add(id)
		}
		lastChangedDatumId = id
		notifyListeners(InclusionChangeKind.ExcludedIds)
		return true
	}

	fun onChange(listener: (InclusionChangeKind) -> Unit) {
		listeners.add(listener)
	}

	/**
	 * Sync excluded ids from FilterTable. Prefer keeping the table's set by reference so
	 * single toggles mutate in place with no O(n) copies or set equality checks.
	 */
	fun setExcludedIds(ids: Set<String>, changedId: String? = null) {
		lastChangedDatumId = changedId
		if (ids === excludedIds) {
			notifyListeners(InclusionChangeKind.ExcludedIds)
			return
		}
		@Suppress("UNCHECKED_CAST")
		excludedIds = if (ids is MutableSet<*>) {
			ids as MutableSet<String>
		} else {
			HashSet(ids)
		}
		notifyListeners(InclusionChangeKind.ExcludedIds)
	}

	fun attachFilterTable(table: FilterTable<*>) {
		filterTable = table
		table.preferredDisplayOrder = displayOrderIds
		table.onExcludedChanged = { ids, changedId -> setExcludedIds(ids, changedId) }
		table.onDisplayOrderChanged = { setDisplayOrder(it) }
		setExcludedIds(table.excludedIds())
		// load() has not published rows yet, so this is the only full catalog build
		// and it already includes a saved display order.
		table.update()
		// Refresh clickable state now that we know writable
		lastChangedDatumId = null
		notifyListeners(InclusionChangeKind.ExcludedIds)
	}

	fun <T : HasID> installGallery(parent: Container, gallery: HyperGallery<T>) {
		HyperGallery.scrubOrphanedDom()
		parent.add(InclusionFilterBar(this, countProvider = {
			counts(gallery.data.size)
		}))
		parent.add(gallery)
		gallery.itemVisible = { isVisible(it.id) }
		gallery.statusOverlay = { statusLabel(it.id) }
		gallery.displayOrderIds = displayOrderIds
		gallery.onStatusToggle = if (canToggle()) {
			{ toggleExcluded(it.id) }
		} else {
			null
		}
		onChange { kind ->
			// Re-bind only if writability may have changed (table attached).
			gallery.onStatusToggle = if (canToggle()) {
				{ toggleExcluded(it.id) }
			} else {
				null
			}
			when (kind) {
				InclusionChangeKind.DisplayOrder -> {
					// Setter rebuilds visible cache / hyperlist order.
					gallery.displayOrderIds = displayOrderIds
				}
				InclusionChangeKind.VisibilityFilters -> {
					gallery.refreshAfterInclusionChange(membershipMayChange = true)
				}
				InclusionChangeKind.ExcludedIds -> {
					// Status flips with both filters on cannot show/hide items — patch chips only.
					gallery.refreshAfterInclusionChange(
						membershipMayChange = !showIncluded || !showExcluded,
						changedId = lastChangedDatumId
					)
				}
			}
		}
		// Defer so the host has layout after the tab content is inserted.
		gallery.update()
		kotlinx.browser.window.requestAnimationFrame {
			gallery.update()
		}
	}

	/**
	 * Install Live nav + visibility filters. Returns a [LiveCurrentItemHeader] that is
	 * wired to navigation but not added to [parent] — place it in the nested tab title
	 * via [wireDatumStatusTab], or add it above nested tabs when there is no datum tab.
	 */
	fun installLive(
		parent: Container,
		listNav: BigListNav,
		items: List<HasID>,
		datumLabel: String
	): LiveCurrentItemHeader {
		HyperGallery.scrubOrphanedDom()
		val bar = InclusionFilterBar(this, countProvider = {
			counts(items.size)
		})
		val current = LiveCurrentItemHeader(this, datumLabel)
		// Keep Show included/excluded in the same flex row as Follow so they share alignment.
		parent.add(listNav)
		listNav.add(bar)

		listNav.isItemVisible = { index ->
			items.getOrNull(index)?.let { isVisible(it.id) } ?: false
		}
		applyDisplayOrderToNav(listNav, items)

		val previousOnShow = listNav.onShow
		listNav.onShow = { index ->
			current.setCurrentId(items.getOrNull(index)?.id)
			previousOnShow(index)
		}

		onChange { kind ->
			when (kind) {
				InclusionChangeKind.DisplayOrder -> {
					applyDisplayOrderToNav(listNav, items)
					if (!listNav.live) {
						listNav.revalidateVisibility()
					}
				}
				InclusionChangeKind.VisibilityFilters -> listNav.revalidateVisibility()
				InclusionChangeKind.ExcludedIds -> {
					// Status flips only change membership when a visibility filter is off.
					if (!showIncluded || !showExcluded) {
						listNav.revalidateVisibility()
					}
				}
			}
			current.setCurrentId(listNav.currentIndex?.let { items.getOrNull(it)?.id })
		}

		return current
	}

	private fun applyDisplayOrderToNav(listNav: BigListNav, items: List<HasID>) {
		val ids = displayOrderIds
		if (ids == null) {
			listNav.displayOrderIndices = null
			return
		}
		val indexById = HashMap<String, Int>(items.size)
		for (i in items.indices) {
			indexById[items[i].id] = i
		}
		listNav.displayOrderIndices = ids.mapNotNull { indexById[it] }
	}

	/**
	 * Put the Included/Excluded status pill on a nested tab link (next to the datum title).
	 * Re-applies after KVision re-renders tab links.
	 */
	fun wireDatumStatusTab(panel: LazyTabPanel, tabId: Int, datumId: String) {
		panel.setTabLinkAccessory(tabId) { link ->
			applyStatusPillToTabLink(link, datumId)
		}
		datumTabListener?.let { listeners.remove(it) }
		val listener: (InclusionChangeKind) -> Unit = { kind ->
			when (kind) {
				// Single-status flips: update the pill immediately (no deferred rAF reapply).
				InclusionChangeKind.ExcludedIds -> panel.applyTabLinkAccessoryNow(tabId)
				else -> panel.reapplyTabLinkAccessories()
			}
		}
		datumTabListener = listener
		listeners.add(listener)
		panel.reapplyTabLinkAccessories()
	}

	private fun applyStatusPillToTabLink(link: HTMLElement, datumId: String) {
		link.classList.add("live-datum-tab-link")
		var pill = link.querySelector(".live-tab-status-pill") as? HTMLElement
		if (pill == null) {
			pill = document.createElement("span") as HTMLElement
			pill.className = "status-chip inclusion-status-pill live-tab-status-pill"
			link.appendChild(pill)
			pill.addEventListener("click", { event ->
				event.preventDefault()
				event.stopPropagation()
				if (canToggle()) {
					toggleExcluded(datumId)
				}
			})
		} else if (pill.parentElement != link) {
			link.appendChild(pill)
		}
		val excluded = isExcluded(datumId)
		pill.textContent = statusLabel(datumId)
		pill.classList.remove("included", "excluded", "clickable")
		pill.classList.add(if (excluded) "excluded" else "included")
		if (canToggle()) {
			pill.classList.add("clickable")
			pill.title = if (excluded) "Click to include" else "Click to exclude"
		} else {
			pill.title = ""
		}
	}

	private fun notifyListeners(kind: InclusionChangeKind) {
		for (listener in listeners.toList()) {
			listener(kind)
		}
	}
}


/** Current micrograph / tilt-series name with Included/Excluded status. */
class LiveCurrentItemHeader(
	private val propagation: InclusionPropagation,
	private val datumLabel: String
) : Div(classes = setOf("live-current-item")) {

	private var currentId: String? = null

	private val name = Span(classes = setOf("live-current-item-name"))
	private val statusPill = Span(classes = setOf("status-chip", "inclusion-status-pill")).apply {
		visible = false
	}

	init {
		visible = false
		add(name)
		add(statusPill)

		statusPill.onClick {
			val id = currentId ?: return@onClick
			if (!this@LiveCurrentItemHeader.propagation.canToggle()) return@onClick
			this@LiveCurrentItemHeader.propagation.toggleExcluded(id)
		}

		propagation.onChange {
			currentId?.let { setCurrentId(it) }
		}
	}

	fun setCurrentId(id: String?) {
		currentId = id
		if (id == null) {
			visible = false
			statusPill.visible = false
			name.content = null
			statusPill.removeCssClass("clickable")
			return
		}
		name.content = id
		val excluded = propagation.isExcluded(id)
		statusPill.content = propagation.statusLabel(id)
		statusPill.removeCssClass("included")
		statusPill.removeCssClass("excluded")
		statusPill.addCssClass(if (excluded) "excluded" else "included")
		if (propagation.canToggle()) {
			statusPill.addCssClass("clickable")
			statusPill.title = if (excluded) "Click to include" else "Click to exclude"
		} else {
			statusPill.removeCssClass("clickable")
			statusPill.title = ""
		}
		statusPill.visible = true
		visible = true
	}
}


/**
 * Toolbar with Included / Excluded visibility toggles.
 *
 * Uses the same "two in one" pill control as the sessions dashboard: each pill toggles
 * visibility of that category and shows its hit count inline (e.g. "Included · 42").
 *
 * @param countProvider when set, returns (includedCount, excludedCount) to show in the pills.
 */
class InclusionFilterBar(
	private val propagation: InclusionPropagation,
	private val countProvider: (() -> Pair<Int, Int>)? = null
) : Div(classes = setOf("inclusion-filter-bar")) {

	private val includedToggle = TogglePill(
		value = propagation.showIncluded,
		label = "Included",
		title = "Show included items",
		classes = setOf("toggle-pill", "inclusion-visibility-pill", "inclusion-visibility-included")
	).apply {
		onChange = { this@InclusionFilterBar.propagation.showIncluded = it }
	}

	private val excludedToggle = TogglePill(
		value = propagation.showExcluded,
		label = "Excluded",
		title = "Show excluded items",
		classes = setOf("toggle-pill", "inclusion-visibility-pill", "inclusion-visibility-excluded")
	).apply {
		onChange = { this@InclusionFilterBar.propagation.showExcluded = it }
	}

	init {
		add(includedToggle)
		add(excludedToggle)
		refreshCount()

		propagation.onChange {
			if (includedToggle.value != propagation.showIncluded) {
				includedToggle.value = propagation.showIncluded
			}
			if (excludedToggle.value != propagation.showExcluded) {
				excludedToggle.value = propagation.showExcluded
			}
			refreshCount()
		}
	}

	/** Recompute the hit counts shown inside each pill. */
	fun refreshCount() {
		val provider = countProvider
		if (provider == null) {
			includedToggle.content = "Included"
			excludedToggle.content = "Excluded"
			return
		}
		val (included, excluded) = provider()
		includedToggle.content = "Included · $included"
		excludedToggle.content = "Excluded · $excluded"
	}
}
