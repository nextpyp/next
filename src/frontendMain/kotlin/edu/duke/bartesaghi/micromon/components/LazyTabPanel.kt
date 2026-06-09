package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.html.Div
import io.kvision.panel.TabPanel
import js.getHTMLElement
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
		}

		fun show() {
			showTab(id)
		}
	}

	var persistence: KMutableProperty0<Int?>? = null

	private val tabs = ArrayList<LazyTab>()
	private val panel = TabPanel()
	private var initialized = false
	private val tabLinkClasses = mutableMapOf<Int, MutableSet<String>>()

	init {

		add(panel)

		// activate new tab after a tab change, if needed
		panel.onEvent {
			tabChange = tabChange@{ e ->
				val id = e.detail.data as? Int ?: return@tabChange

				// sometimes we get tab change events too early
				// only respond to them after initialization
				if (initialized) {
					persistence?.set(id)
					tabs[id].activate()
				}
			}
		}
	}

	fun addTab(title: String, icon: String? = null, init: (LazyTab) -> Unit): LazyTab {

		val index = tabs.size
		val tab = LazyTab(index, init)
		tabs.add(tab)

		// also add to the underlying tabs panel
		panel.addTab(title, tab.elem, icon)

		return tab
	}

	private fun defaultTab(): LazyTab? =
		// get the last saved tab, if any, or the first tab
		persistence
			?.get()
			?.let { tabs.getOrNull(it) }
			?: tabs.firstOrNull()

	fun initWithDefaultTab(tab: LazyTab? = defaultTab()) {

		tab ?: return

		initialized = true

		// activate the tab, but do it at the end of the event queue
		// otherwise, tabChange events can get lost in certain cases,
		// no idea why and I don't want to waste any more time debugging this
		// might be triggered when more DOM events get dispatched inside of a DOM event handler?
		// probably a bug in snabbdom? shadow DOM libraries all need to burn ...
		AppScope.launch {
			panel.activeIndex = tab.id
		}
	}

	fun showTab(tabId: Int): Boolean {

		// make sure the tab exists
		val tab = tabs.getOrNull(tabId)
			?: return false

		// if the tab is already active, do nothing
		if (panel.activeIndex == tab.id) {
			return false
		}

		// otherwise, activate the tab
		// NOTE: KVision tab panel will fire the change event even if the tab index dosen't actually change
		panel.activeIndex = tab.id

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

	/** Re-apply tab link classes after the panel is moved in the DOM (eg, docking logs). */
	fun reapplyTabLinkClasses() {
		AppScope.launch {
			for ((tabId, classes) in tabLinkClasses) {
				val link = tabLinkElement(tabId) ?: continue
				for (cssClass in classes) {
					link.classList.add(cssClass)
				}
			}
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
	return panel
}

/** Secondary tab panel nested inside a primary tab (underline style). */
fun Container.nestedLazyTabPanel(block: LazyTabPanel.() -> Unit): LazyTabPanel {
	val panel = LazyTabPanel(classes = setOf("tabs", "tabs-nested"))
	add(panel)
	block(panel)
	panel.initWithDefaultTab()
	return panel
}

fun Container.flatLazyTabPanel(block: LazyTabPanel.() -> Unit): LazyTabPanel =
	nestedLazyTabPanel(block)


/**
 * Some components can only be activated if they're in the real DOM,
 * but elements in tabs aren't in the real DOM when they're not showing,
 * so defer load events until the tab is actually showing
 */
class TabDataLoader<T> {

	var onData: ((T) -> Unit)? = null

	private var lazyTab: LazyTabPanel.LazyTab? = null
	private var data: T? = null
	private var loaded = false

	/** True after [onData] has run (tab was activated and had data). */
	val hasLoaded: Boolean get() = loaded

	fun init(lazyTab: LazyTabPanel.LazyTab) {
		this.lazyTab = lazyTab
		lazyTab.onActivate = {
			loadIfPossible()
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
