package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Disclosure
import edu.duke.bartesaghi.micromon.iconStyled
import io.kvision.core.onEvent
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.html.span


/**
 * Base for the collapsible, resizable right-hand "currently running" sidebars used on the
 * dashboard and sessions pages.
 *
 * Provides the panel chrome (header, collapse/expand strip, scrollable body, empty state)
 * styled to mirror the project Jobs/Run panel ([JobsMonitor]). Subclasses populate [listElem]
 * and drive [setStats]/[showEmpty].
 */
open class RunningSidebarPanel(
	titleText: String,
	private val emptyText: String,
	private val emptyIcon: String,
	private val loadOpen: () -> Boolean?,
	private val saveOpen: (Boolean) -> Unit,
) : Div(classes = setOf("jobs-monitor", "running-panel")) {

	/** Scrollable body; subclasses add their row widgets here. */
	protected val listElem = Div(classes = setOf("jobs-panel-scroll", "running-items"))
	protected val statsElem = Div(classes = setOf("job-stats", "running-panel-stats"))

	private val emptyElem = Div(classes = setOf("empty", "jobs-empty-state"))
	private val contentElem = Div(classes = setOf("jobs-panel-content"))
	private val headerElem = Div(classes = setOf("jobs-panel-header"))

	/** whether the panel is currently expanded */
	private var panelOpen = true

	private val panelDisclosure = Disclosure(
		label = { add(this@RunningSidebarPanel.headerElem) },
		disclosed = { add(this@RunningSidebarPanel.contentElem) },
		classes = setOf("jobs-panel-disclosure")
	)

	/** Full-height strip shown when the panel is collapsed; click to expand. */
	private val collapsedTab = Div(classes = setOf("jobs-collapsed-tab"))

	init {

		// header: title styled as a single tab (matching the Daemons panel) + collapse hint
		headerElem.div(classes = setOf("jobs-panel-tab-bar")) {
			div(classes = setOf("jobs-panel-title", "jobs-panel-tab", "active", "running-panel-title")) {
				span(titleText, classes = setOf("title-text"))
			}
		}
		headerElem.iconStyled("fas fa-chevron-right", classes = setOf("jobs-panel-collapse-hint"))

		// empty-state placeholder
		emptyElem.iconStyled(emptyIcon)
		emptyElem.span(emptyText)

		// content
		contentElem.add(listElem)
		contentElem.add(statsElem)
		statsElem.visible = false

		// collapsed strip
		collapsedTab.title = "Show panel"
		collapsedTab.iconStyled("fas fa-chevron-left", classes = setOf("jobs-collapsed-icon"))

		add(collapsedTab)
		add(panelDisclosure)

		// show the empty state until populated
		listElem.add(emptyElem)

		// the collapsed strip re-expands the panel
		collapsedTab.onEvent {
			click = { setPanelOpen(true) }
		}

		// the header toggles the panel; stop the click from reaching the disclosure's own handler
		headerElem.onEvent {
			click = { e ->
				e.stopPropagation()
				setPanelOpen(!panelOpen)
			}
		}

		// restore persisted collapsed state without animating on first paint
		loadOpen()?.let { setPanelOpen(it, animate = false) }
	}

	/** Keep [widget] at the bottom of the body, under the scrolling list. */
	protected fun pinBelowList(widget: Div) {
		contentElem.add(widget)
	}

	/** Expand a collapsed panel. Later progress updates do not call this. */
	protected fun revealPanel() {
		if (!panelOpen) {
			setPanelOpen(true)
		}
	}

	/** Clear the list and show the empty-state placeholder. */
	protected fun showEmpty() {
		listElem.removeAll()
		listElem.add(emptyElem)
		statsElem.visible = false
	}

	/** Clear the list in preparation for adding rows. */
	protected fun clearList() {
		listElem.removeAll()
	}

	/** Set the footer stats text; hides the footer when blank. */
	protected fun setStats(text: String) {
		statsElem.content = text
		statsElem.visible = text.isNotEmpty()
	}

	/** Expand or collapse the whole panel. */
	private fun setPanelOpen(open: Boolean, animate: Boolean = true) {
		panelOpen = open
		if (open) {
			removeCssClass("collapsed")
			syncJobsPanelRightCollapsed(this, collapsed = false, animate = animate)
		} else if (animate) {
			syncJobsPanelRightCollapsed(this, collapsed = true, animate = true) {
				if (!panelOpen) {
					addCssClass("collapsed")
				}
			}
		} else {
			addCssClass("collapsed")
			syncJobsPanelRightCollapsed(this, collapsed = true, animate = false)
		}
		saveOpen(open)
	}

	/** Release any resources held by shown rows. Subclasses override as needed. */
	open fun close() {}
}
