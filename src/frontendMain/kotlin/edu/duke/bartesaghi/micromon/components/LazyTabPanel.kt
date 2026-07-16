package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.html.Div
import io.kvision.panel.TabPanel
import js.awaitHTMLElement
import js.getHTMLElement
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import kotlin.reflect.KMutableProperty0


/**
 * A tab panel that only creates tab content when the tab is first shown.
 * (The KVision tab panel creates all tab content at startup)
 * Useful for tabs that are expensive to create the first time, but may never be seen.
 */
class LazyTabPanel(
	classes: Set<String> = setOf("tabs")
) : Div(classes = classes) {

	inner class LazyTab(val id: Int, val init: (LazyTab) -> Unit) {

		val elem = Div()

		private var needsInit = true
		var onActivate: () -> Unit = { }

		fun activate() {
			if (needsInit) {
				needsInit = false
				init(this)
			}
			onActivate()
			// Nested Micrograph/Tilt-series panels attach status pills to nav links.
			// KVision rebuilds those links when this parent tab is hidden/shown, so
			// re-apply accessories whenever we become visible again.
			scheduleReapplyNestedTabChrome(elem)
		}

		fun show() {
			showTab(id)
		}
	}

	var persistence: KMutableProperty0<Int?>? = null

	private val tabs = ArrayList<LazyTab>()
	private val panel = TabPanel()
	private var initialized = false
	private var suppressTabChangeActivation = false
	private val tabLinkClasses = mutableMapOf<Int, MutableSet<String>>()
	private val rightAlignedTabs = mutableSetOf<Int>()
	private val tabLinkAccessories = mutableMapOf<Int, (HTMLElement) -> Unit>()

	init {

		addCssClass("lazy-tabs-pending-init")
		add(panel)

		// activate new tab after a tab change, if needed
		panel.onEvent {
			tabChange = tabChange@{ e ->
				val id = e.detail.data as? Int ?: return@tabChange

				// sometimes we get tab change events too early
				// only respond to them after initialization
				if (initialized && !suppressTabChangeActivation) {
					persistence?.set(id)
					tabs[id].activate()
				}

				// KVision re-renders tab links on change; restore right-aligned log tabs
				// and any custom accessories (e.g. Live include/exclude status pill).
				if (initialized && rightAlignedTabs.isNotEmpty()) {
					scheduleReapplyTabAlignRight()
				}
				if (initialized && tabLinkAccessories.isNotEmpty()) {
					scheduleReapplyTabLinkAccessories()
				}
			}
		}
	}

	fun addTab(title: String, icon: String? = null, alignRight: Boolean = false, init: (LazyTab) -> Unit): LazyTab {

		val index = tabs.size
		val tab = LazyTab(index, init)
		tabs.add(tab)

		// also add to the underlying tabs panel
		panel.addTab(title, tab.elem, icon)

		if (alignRight) {
			rightAlignedTabs.add(index)
			scheduleTabAlignRight(index)
		}

		return tab
	}

	private fun defaultTab(): LazyTab? =
		// get the last saved tab, if any, or the first tab
		persistence
			?.get()
			?.let { tabs.getOrNull(it) }
			?: tabs.firstOrNull()

	/** Set the visible tab before the panel is shown (avoids flashing the first tab). */
	fun presetActiveTab(tabId: Int) {
		if (tabId in tabs.indices) {
			panel.activeIndex = tabId
		}
	}

	fun initWithDefaultTab(tab: LazyTab? = defaultTab(), sync: Boolean = false) {

		tab ?: return

		initialized = true

		val activate = {
			suppressTabChangeActivation = true
			try {
				panel.activeIndex = tab.id
				tabs.getOrNull(tab.id)?.activate()
				removeCssClass("lazy-tabs-pending-init")
				for (tabId in rightAlignedTabs) {
					applyTabAlignRight(tabId)
				}
			} finally {
				suppressTabChangeActivation = false
			}
		}

		// activate the tab, but defer unless [sync] — see comment in the async branch
		if (sync) {
			activate()
		} else {
			// Wait until this panel is in the real DOM. Opening a block on Parameters first
			// leaves View hidden (display:none); activating Plots there used to throw from
			// PreprocessingPlots.load() because child widgets had no DOM nodes yet.
			AppScope.launch {
				awaitHTMLElement()
				activate()
			}
		}
	}

	/** Re-run activation for the visible tab (eg, after a hidden parent pane becomes visible). */
	fun refreshActiveTab() {
		if (!initialized) {
			return
		}
		tabs.getOrNull(panel.activeIndex)?.activate()
		reapplyTabAlignRight()
		scheduleReapplyTabLinkAccessories()
	}

	fun activeTabIndex(): Int =
		panel.activeIndex

	fun showTab(tabId: Int): Boolean {

		// make sure the tab exists
		val tab = tabs.getOrNull(tabId)
			?: return false

		// if the tab is already active, still restore chrome that may have been wiped
		if (panel.activeIndex == tab.id) {
			scheduleReapplyTabAlignRight()
			scheduleReapplyTabLinkAccessories()
			scheduleReapplyNestedTabChrome(tab.elem)
			return false
		}

		// otherwise, activate the tab
		// NOTE: KVision tab panel will fire the change event even if the tab index dosen't actually change
		panel.activeIndex = tab.id
		scheduleReapplyTabAlignRight()
		scheduleReapplyTabLinkAccessories()

		return true
	}

	fun setTabLinkClass(tabId: Int, cssClass: String, enabled: Boolean) {
		val classes = tabLinkClasses.getOrPut(tabId) { mutableSetOf() }
		if (enabled) {
			classes.add(cssClass)
		} else {
			classes.remove(cssClass)
		}
		applyTabLinkClass(tabId, cssClass, enabled)
	}

	/** Attach custom DOM to a tab link; reapplied after KVision re-renders nav links. */
	fun setTabLinkAccessory(tabId: Int, apply: (HTMLElement) -> Unit) {
		tabLinkAccessories[tabId] = apply
		scheduleReapplyTabLinkAccessories()
	}

	fun reapplyTabLinkAccessories() {
		scheduleReapplyTabLinkAccessories()
	}

	/** Synchronously re-apply one tab’s accessory (avoids deferred rAF for status-pill flips). */
	fun applyTabLinkAccessoryNow(tabId: Int) {
		val apply = tabLinkAccessories[tabId] ?: return
		val link = tabLinkElement(tabId) ?: return
		apply(link)
	}

	/** Re-apply tab link classes after the panel is moved in the DOM (eg, docking logs). */
	fun reapplyTabLinkClasses() {
		AppScope.launch {
			for ((tabId, classes) in tabLinkClasses) {
				val link = tabLinkElement(tabId) ?: continue
				for (cssClass in classes) {
					link.classList.add(cssClass)
				}
			}
			for (tabId in rightAlignedTabs) {
				applyTabAlignRight(tabId)
			}
			reapplyTabLinkAccessoriesNow()
		}
	}

	private fun reapplyTabAlignRight() {
		for (tabId in rightAlignedTabs) {
			applyTabAlignRight(tabId)
		}
	}

	private fun scheduleTabAlignRight(tabId: Int) {
		applyTabAlignRight(tabId)
	}

	private fun scheduleReapplyTabAlignRight() {
		window.requestAnimationFrame {
			reapplyTabAlignRight()
			window.requestAnimationFrame {
				reapplyTabAlignRight()
			}
		}
	}

	private fun scheduleReapplyTabLinkAccessories(attempt: Int = 0) {
		window.requestAnimationFrame {
			reapplyTabLinkAccessoriesNow()
			val missing = tabLinkAccessories.isNotEmpty() &&
				tabLinkAccessories.keys.any { tabLinkElement(it) == null }
			if (missing && attempt < 10) {
				scheduleReapplyTabLinkAccessories(attempt + 1)
			} else if (attempt == 0) {
				// Second pass after KVision finishes link DOM updates.
				window.requestAnimationFrame {
					reapplyTabLinkAccessoriesNow()
				}
			}
		}
	}

	private fun reapplyTabLinkAccessoriesNow() {
		for ((tabId, apply) in tabLinkAccessories) {
			val link = tabLinkElement(tabId) ?: continue
			apply(link)
		}
	}

	/** Restore accessories/classes on this panel (e.g. after becoming visible again). */
	fun reapplyChrome() {
		if (rightAlignedTabs.isNotEmpty()) {
			scheduleReapplyTabAlignRight()
		}
		if (tabLinkAccessories.isNotEmpty() || tabLinkClasses.isNotEmpty()) {
			reapplyTabLinkClasses()
			scheduleReapplyTabLinkAccessories()
		}
	}

	/** Visit each tab's content container (for nested panel discovery). */
	fun forEachTabContent(block: (Container) -> Unit) {
		for (tab in tabs) {
			block(tab.elem)
		}
	}

	private fun tabNavItemElement(tabId: Int): org.w3c.dom.HTMLElement? {
		val root = getHTMLElement() ?: return null
		return root.querySelector("ul.nav-tabs > li:nth-child(${tabId + 1})")
			as? org.w3c.dom.HTMLElement
	}

	private fun applyTabAlignRight(tabId: Int, attempt: Int = 0) {
		val item = tabNavItemElement(tabId)
		if (item != null) {
			item.classList.add("tab-align-right")
			return
		}
		if (attempt >= 8) {
			return
		}
		window.requestAnimationFrame {
			applyTabAlignRight(tabId, attempt + 1)
		}
	}

	private fun tabLinkElement(tabId: Int): org.w3c.dom.HTMLElement? {
		val root = getHTMLElement() ?: return null
		return root.querySelector("ul.nav-tabs > li:nth-child(${tabId + 1}) a.nav-link")
			as? org.w3c.dom.HTMLElement
	}

	private fun applyTabLinkClass(tabId: Int, cssClass: String, enabled: Boolean) {
		val link = tabLinkElement(tabId) ?: return
		if (enabled) {
			link.classList.add(cssClass)
		} else {
			link.classList.remove(cssClass)
		}
	}
}

fun Container.lazyTabPanel(block: LazyTabPanel.() -> Unit): LazyTabPanel {
	val panel = LazyTabPanel()
	add(panel)
	block(panel)
	panel.initWithDefaultTab()
	panel.reapplyTabLinkClasses()
	return panel
}

/** Secondary tab panel nested inside a primary tab (underline style). */
fun Container.nestedLazyTabPanel(block: LazyTabPanel.() -> Unit): LazyTabPanel {
	val panel = LazyTabPanel(classes = setOf("tabs", "tabs-nested"))
	add(panel)
	block(panel)
	panel.initWithDefaultTab()
	panel.reapplyTabLinkClasses()
	return panel
}

fun Container.flatLazyTabPanel(block: LazyTabPanel.() -> Unit): LazyTabPanel =
	nestedLazyTabPanel(block)

/** Re-apply right-aligned log tabs after this container (and nested panels) enter the DOM. */
fun Container.reapplyLogTabAlignment() {
	for (child in getChildren()) {
		when (child) {
			is LazyTabPanel -> child.reapplyTabLinkClasses()
			is Container -> child.reapplyLogTabAlignment()
		}
	}
}

/** Re-apply nested tab link accessories/classes after a parent tab becomes visible again. */
fun scheduleReapplyNestedTabChrome(container: Container) {
	fun pass() {
		for (panel in collectLazyTabPanels(container)) {
			panel.reapplyChrome()
		}
	}
	window.requestAnimationFrame {
		pass()
		window.requestAnimationFrame {
			pass()
			// KVision sometimes replaces nav links after layout; one delayed pass restores the pill.
			window.setTimeout({
				pass()
			}, 50)
		}
	}
}

private fun collectLazyTabPanels(
	container: Container,
	out: MutableList<LazyTabPanel> = mutableListOf()
): List<LazyTabPanel> {
	for (child in container.getChildren()) {
		when (child) {
			is LazyTabPanel -> {
				out.add(child)
				child.forEachTabContent { content ->
					collectLazyTabPanels(content, out)
				}
			}
			is Container -> collectLazyTabPanels(child, out)
		}
	}
	return out
}


/**
 * Some components can only be activated if they're in the real DOM,
 * but elements in tabs aren't in the real DOM when they're not showing,
 * so defer load events until the tab is actually showing
 */
class TabDataLoader<T> {

	var onData: ((T) -> Unit)? = null

	/** Runs whenever the tab is activated (shown), after any pending data load. */
	var onActivate: (() -> Unit)? = null

	private var lazyTab: LazyTabPanel.LazyTab? = null
	private var data: T? = null
	private var loaded = false

	/** True after [onData] has run (tab was activated and had data). */
	val hasLoaded: Boolean get() = loaded

	/** True when the tab's content is currently attached to the real DOM (ie, the tab is showing). */
	val isInDom: Boolean get() = lazyTab?.elem?.getHTMLElement() != null

	fun init(lazyTab: LazyTabPanel.LazyTab) {
		this.lazyTab = lazyTab
		lazyTab.onActivate = {
			loadIfPossible()
			onActivate?.invoke()
		}
	}

	fun setData(data: T) {
		this.data = data
		loadIfPossible()
	}

	/** Updates stored data and re-runs [onData] if this tab was already materialized (e.g. after a session clear). */
	fun replaceData(data: T) {
		this.data = data
		if (!loaded) {
			loadIfPossible()
			return
		}
		// Always refresh logical/UI state when already loaded. The tab may be off-screen so
		// [getHTMLElement] is null even though widgets still exist — skipping [onData] left stale data.
		onData?.invoke(data)
	}

	private fun loadIfPossible() {
		val data = data
		val elem = lazyTab?.elem?.getHTMLElement()
		if (!loaded && data != null && elem != null) {
			loaded = true
			onData?.invoke(data)
		}
	}
}
