package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.components.forms.refreshArgsFormResourcesTabAlignment
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.html.*


/** Primary sections of the unified session page. */
enum class SessionPageTab(val title: String, val icon: String) {
	View("View", "fas fa-eye"),
	Parameters("Parameters", "fas fa-sliders-h"),
	Resources("Resources", "fas fa-cogs"),
	;

	val id: Int get() = ordinal
}


/**
 * Session page shell: data views, inline parameters, and resources.
 * When [barLeft] is set, tab controls live in the status bar and [metaHost] sits to their right.
 */
class SessionPage(
	contentParent: Container,
	barLeft: Div,
	private val initialTab: SessionPageTab? = null,
) : Div(classes = setOf("block-page", "session-page")) {

	val viewContent = Div(classes = setOf("block-page-pane", "block-page-view"))
	val parametersContent = Div(classes = setOf("block-page-pane", "block-page-parameters"))
	val resourcesContent = Div(classes = setOf("block-page-pane", "block-page-resources"))

	/** Host for session metadata in the status bar (after the accent divider). */
	val metaHost = Div(classes = setOf("block-page-meta-host"))

	private val tabButtons = mutableMapOf<SessionPageTab, Button>()
	private var activeTab = SessionPageTab.View

	init {
		val page = this@SessionPage
		barLeft.addCssClass("block-page-bar-left")
		barLeft.div(classes = setOf("block-page-tabs")) {
			val tabButtonsRow = div(classes = setOf("block-page-tab-buttons"))
			for (tab in SessionPageTab.values()) {
				// Status-bar Resources matches View/Parameters: text chip only, no separator or extra spacing.
				val tabLink = tabButtonsRow.button(
					tab.title,
					icon = if (tab == SessionPageTab.Resources) null else tab.icon,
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
			?: SessionPageTab.values().getOrElse(Storage.sessionPageTabIndex ?: 0) { SessionPageTab.View }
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
			SessionPageTab.Resources -> Unit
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
