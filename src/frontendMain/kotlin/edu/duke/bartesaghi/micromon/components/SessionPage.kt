package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.components.forms.refreshArgsFormResourcesTabAlignment
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.html.*
import kotlinx.browser.window
import org.w3c.dom.events.Event


/** Primary sections of the unified session page. */
enum class SessionPageTab(val title: String, val icon: String) {
	Parameters("Parameters", "fas fa-sliders-h"),
	View("View", "fas fa-eye"),
	Resources("Data I/O", "fas fa-exchange-alt"),
	;

	val id: Int get() = ordinal
}


/**
 * Session page shell: data views, inline parameters, and data I/O.
 * When [barLeft] is set, tab controls live in the status bar and [metaHost] sits to their right.
 * When [barRight] is set, the Start/Cancel chip host is added after the action buttons.
 */
class SessionPage(
	contentParent: Container,
	barLeft: Div,
	barRight: Div? = null,
	private val initialTab: SessionPageTab? = null,
) : Div(classes = setOf("block-page", "session-page")) {

	val viewContent = Div(classes = setOf("block-page-pane", "block-page-view"))
	val parametersContent = Div(classes = setOf("block-page-pane", "block-page-parameters"))
	val resourcesContent = Div(classes = setOf("block-page-pane", "block-page-resources"))

	/** Host for session metadata in the status bar (after the accent divider). */
	val metaHost = Div(classes = setOf("block-page-meta-host"))

	/** Host for the Start/Cancel control in the session status bar. */
	val runButtonHost: Div? =
		if (barRight != null) {
			Div(classes = setOf("block-page-run-button-host")).also {
				it.visible = false
				barRight.add(it)
			}
		} else {
			null
		}

	private val tabButtons = mutableMapOf<SessionPageTab, Button>()
	private var activeTab = SessionPageTab.View

	init {
		val page = this@SessionPage
		barLeft.addCssClass("block-page-bar-left")
		barLeft.div(classes = setOf("block-page-tabs")) {
			val tabButtonsRow = div(classes = setOf("block-page-tab-buttons"))
			for (tab in SessionPageTab.values()) {
				val tabLink = tabButtonsRow.button(
					tab.title,
					icon = tab.icon,
					classes = setOf("btn-primary-chip"),
				).apply {
					onEvent { mousedown = { it.stopPropagation() } }
					onClick {
						it.stopPropagation()
						page.showTab(tab)
					}
				}
				page.tabButtons[tab] = tabLink
			}
		}
		barLeft.add(metaHost)

		add(viewContent)
		add(parametersContent)
		add(resourcesContent)
		val tab = initialTab
			?: SessionPageTab.values().getOrElse(Storage.sessionPageTabIndex ?: SessionPageTab.View.id) {
				SessionPageTab.View
			}
		showTab(tab)

		contentParent.add(this)
	}

	fun showTab(tab: SessionPageTab) {
		activeTab = tab
		Storage.sessionPageTabIndex = tab.id

		for (entry in tabButtons) {
			if (entry.key == tab) {
				entry.value.addCssClass("active")
			} else {
				entry.value.removeCssClass("active")
			}
		}

		setPaneVisible(viewContent, tab == SessionPageTab.View)
		setPaneVisible(parametersContent, tab == SessionPageTab.Parameters)
		setPaneVisible(resourcesContent, tab == SessionPageTab.Resources)

		when (tab) {
			SessionPageTab.View -> activateViewTab()
			SessionPageTab.Parameters -> parametersContent.refreshArgsFormResourcesTabAlignment()
			SessionPageTab.Resources -> activateResourcesTab()
		}
	}

	fun currentTab(): SessionPageTab = activeTab

	private fun setPaneVisible(pane: Div, visible: Boolean) {
		pane.visible = visible
		if (visible) {
			pane.removeCssClass("block-page-pane-hidden")
		} else {
			pane.addCssClass("block-page-pane-hidden")
		}
	}

	private fun activateViewTab() {
		AppScope.launch {
			refreshLazyTabPanels(viewContent)
			viewContent.revalidateDynamicImages()
		}
	}

	/**
	 * Re-create Plotly charts on the Data I/O tab once the pane is visible and laid out.
	 */
	private fun activateResourcesTab() {
		window.requestAnimationFrame {
			window.requestAnimationFrame {
				refreshSpeedsMonitors(resourcesContent)
				window.dispatchEvent(Event("resize"))
			}
		}
	}

	private fun refreshSpeedsMonitors(container: Container) {
		for (child in container.getChildren()) {
			if (child is SessionSpeedsMonitor) {
				child.refreshPlot()
			}
			if (child is Container) {
				refreshSpeedsMonitors(child)
			}
		}
	}

	private fun refreshLazyTabPanels(container: Container) {
		for (child in container.getChildren()) {
			if (child is LazyTabPanel) {
				child.refreshActiveTab()
			}
			if (child is Container) {
				refreshLazyTabPanels(child)
			}
		}
	}
}
