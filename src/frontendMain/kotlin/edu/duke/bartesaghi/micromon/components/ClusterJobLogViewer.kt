package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.pyp.toArgValues
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.core.onEvent
import io.kvision.html.*
import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
import io.kvision.modal.Modal
import io.kvision.panel.SimplePanel
import kotlin.js.Date
import js.destroyTouchSpins
import js.destroyOrphanedTouchSpins
import js.getHTMLElement
import kotlinx.browser.window
import kotlinx.html.dom.append
import kotlinx.html.option
import org.w3c.dom.Element


/**
 * Layout chrome for [ClusterJobLogViewer]. Each variant has its own header; the Launch and Output
 * tab bodies are shared.
 */
enum class ClusterJobLogChrome {
	/** Project diagram overlay: session-style tab row with pin/unpin/close (modal popup keeps plain tabs). */
	ProjectOverlay,
	/** Session bottom dock: segmented tabs, job label, and close on the tab row; no title header. */
	SessionDock,
}


class ClusterJobLogViewer private constructor(
	val clusterJobId: String,
	val name: String,
	val chrome: ClusterJobLogChrome,
	val panelBottom: Container? = null,
	/**
	 * When supplied with [ClusterJobLogChrome.ProjectOverlay], the logs fill this container
	 * (eg, the project main area) instead of a modal popup.
	 */
	val area: Container? = null,
	/** Block number/name shown in the project overlay tab-row label when known. */
	val blockLabel: String? = null,
	/** Epoch millis when the job started running; appended to the tab-row context label. */
	val startedAtMs: Long? = null,
) {

	private val usesTabBarChrome = usesPanes(chrome, area)

	private val usesSegmentedTabs = usesTabBarChrome

	/**
	 * Registry for the open logs and the panes showing them.
	 *
	 * The dock owns the layout, not the viewers: which logs are open, whether there are one or two
	 * panes, which log each pane shows, and whether the whole thing is tucked at the bottom or
	 * expanded over the main area. A viewer owns only its own body. That split is what lets two logs
	 * be open at once, where the old one-pinned-one-expanded pair of singletons could not.
	 */
	companion object {

		/** Panes a split shows, and so also the most logs that can be open at once. */
		private const val maxPanes = 2

		/**
		 * Open viewers, in the order they were opened.
		 *
		 * One per pane: each pane is titled with the log it holds and there is no switcher, so a log
		 * no pane is showing would be a websocket nobody can reach. Opening a log therefore replaces
		 * one rather than queueing behind it, which also bounds how much of a big array streams at
		 * the same time.
		 */
		private val openViewers = ArrayList<ClusterJobLogViewer>(maxPanes)

		/** Which open viewer each pane shows. Pane 0 is the left, or only, pane. Null means empty. */
		private val panes = arrayOfNulls<ClusterJobLogViewer>(maxPanes)

		/**
		 * The pane a newly opened log takes over, and the one the dock-wide controls act on.
		 * Follows the last pane clicked in.
		 */
		private var focusedPane = 0

		/**
		 * Logs fill the main area rather than the bottom dock. Dock-wide rather than per viewer,
		 * since the open logs share one dock and so cannot be in two places at once.
		 */
		private var expanded = false

		private var maximized = false

		/**
		 * The bottom dock itself, remembered so closing the last log can still tidy up the classes
		 * and height it left on the container.
		 */
		private var dockElem: Div? = null

		/** The main area the logs fill when expanded, remembered for the same reason as [dockElem]. */
		private var areaElem: SimplePanel? = null

		/** The popup viewer, used only where there is no dock to put logs in. Never part of [panes]. */
		private var currentModalViewer: ClusterJobLogViewer? = null

		/** Drag handle for the boundary between the panes. Mounted only while there are two. */
		private val splitHandleElem = dockedLogsSplitHandle { paneContainer() }

		/**
		 * Lands the division's slide, while one is running - opening a split or collapsing one.
		 *
		 * Kept here rather than inside [collapseSplitAnimated] because a collapse only takes its log
		 * down once the animation ends: anything else that touches the panes in the meantime has to be
		 * able to bring that ending forward rather than race it.
		 */
		private var landSplitSlide: (() -> Unit)? = null

		/**
		 * Where the panes are laid out: the bottom dock when tucked, the main area when filling the
		 * page. Both hold the same pane elements and the same split custom property; only the CSS that
		 * divides them differs.
		 */
		private fun paneContainer(): SimplePanel? =
			if (expanded) {
				areaElem
			} else {
				dockElem
			}

		/** Fills the second pane while only one log is open, so a split does not look broken. */
		private val emptyPaneElem =
			Div(classes = setOf("cluster-job-log-panel", "cluster-job-logs-pinned", "logs-pane-empty")).apply {
				div("Open another job's logs to show them here", classes = setOf("logs-pane-empty-message"))
			}

		private var split: Boolean
			get() = Storage.clusterJobLogsSplit == true
			set(value) {
				Storage.clusterJobLogsSplit = value
			}

		/** Panes on screen, in the dock and filling the page alike. */
		private val paneCount: Int
			get() = if (split) maxPanes else 1

		/**
		 * Whether logs opened like this land in a pane, or in a popup of their own.
		 *
		 * A popup is outside the pane system - it is not in [openViewers] and holds no pane - so it
		 * neither joins the panes nor disturbs them.
		 */
		private fun usesPanes(chrome: ClusterJobLogChrome, area: Container?): Boolean =
			chrome == ClusterJobLogChrome.SessionDock ||
				(chrome == ClusterJobLogChrome.ProjectOverlay && area != null)

		/** Called when logs are pinned to the block page logs dock. */
		var onPinnedToDock: (() -> Unit)? = null

		/** Called when pinned logs are unpinned or the dock opens/closes. */
		var onDockStateChange: (() -> Unit)? = null

		/**
		 * Show the logs for a cluster job.
		 *
		 * A log that is already open is brought forward rather than opened a second time - or, when it
		 * is already on screen and there are two panes, copied into the other one. Otherwise the new
		 * log fills an empty pane if the split left one, and takes over the focused pane if not -
		 * closing the log that was there, since a log with no pane has no way to be reached.
		 */
		fun open(
			clusterJobId: String,
			name: String,
			chrome: ClusterJobLogChrome,
			panelBottom: Container? = null,
			area: Container? = null,
			blockLabel: String? = null,
			startedAtMs: Long? = null,
		): ClusterJobLogViewer {

			// Opening the logs may leave a Parameters form mounted (eg, a session's Parameters tab or
			// the block page inline form). KVision doesn't run TouchSpin's teardown, so sweep away any
			// orphaned ▲/▼ button artifacts before the logs take over the view.
			destroyOrphanedTouchSpins()
			BlockArgsForm.closeOverlay()

			// The project diagram view and a block view each build a dock and a log area of their own,
			// so a log opened in the view being left is mounted in DOM that is no longer on the page:
			// still on a pane, still holding the split open and its stream alive, showing nothing. It
			// belongs to the view it was opened from, so let it go with it - which also means the next
			// log opened here starts as the only one, in a whole panel.
			if (usesPanes(chrome, area)) {
				for (stale in openViewers.toList()) {
					if (stale.panelBottom !== panelBottom || stale.area !== area) {
						forget(stale)
					}
				}
			} else {

				// A log opened with no dock and no area - a leftover popup path - has no panes
				// either. Every pane still held belongs to a view that is no longer on screen.
				for (stale in openViewers.toList()) {
					forget(stale)
				}
				collapseSplitIfUnderused()

				// The popup for this job is already up, though, and that is what the click is asking for
				currentModalViewer
					?.takeIf { it.clusterJobId == clusterJobId }
					?.let { alreadyOpen ->
						alreadyOpen.win?.show()
						alreadyOpen.logStreamer.start()
						return alreadyOpen
					}
			}

			// Already open somewhere: bring it to the focused pane rather than opening it twice.
			openViewers.find { it.clusterJobId == clusterJobId }?.let { alreadyOpen ->

				val shownIn = panes.indexOfFirst { it === alreadyOpen }
				val panesOnThisJob = panes.take(paneCount).count { it?.clusterJobId == clusterJobId }

				// Showing already, and with a second pane there is nothing that bringing it forward
				// could do - so the click reads as asking for a second view of it, in the other pane:
				// two elements of one array side by side, or a job's Launch beside its Output, since
				// each view carries its own tabs. Unless it fills every pane, when there is nothing
				// left to ask for.
				if (shownIn >= 0 && paneCount > 1 && panesOnThisJob < paneCount) {
					return openSecondView(alreadyOpen) ?: alreadyOpen
				}

				if (shownIn >= 0) {
					focusPane(shownIn)
				} else {
					show(alreadyOpen, focusedPane)
				}
				return alreadyOpen
			}

			val viewer = ClusterJobLogViewer(clusterJobId, name, chrome, panelBottom, area, blockLabel, startedAtMs)

			// nowhere to dock it, so it gets a popup of its own and stays outside the pane system
			val win = viewer.win
			if (win != null) {
				currentModalViewer?.takeIf { it !== viewer }?.let { closeLog(it) }
				currentModalViewer = viewer
				win.add(viewer.dockableElem)
				win.show()
				// Opened straight from here rather than left to the popup's own events. The stream is
				// otherwise started by the Output tab becoming active, which waits on the round trip
				// this viewer's constructor just sent, or by the element being inserted - and either
				// can be missed, which leaves the popup on screen with a pane that never fills.
				viewer.logStreamer.start()
				// the popup keeps anything the renderer left in it, same as a dock does - see
				// [sweepOrphanedPanels]
				viewer.dockableElem.getHTMLElement()
					?.let { sweepPanelElements(win, listOf(it)) }
				return viewer
			}

			(panelBottom as? Div)?.let { dockElem = it }
			(area as? SimplePanel)?.let { areaElem = it }
			expanded = viewer.opensExpanded()

			// With no pane holding a log there is no split to join, whatever the stored preference says
			// - it outlives the logs it was made for, being remembered across reloads, and a layout
			// rebuild can empty the panes without going through a close. Splitting anyway would open
			// the first log in half a panel beside a placeholder.
			if (panes.all { it == null }) {
				split = false
			}

			// An empty pane is there to be filled - the split was opened to make room for exactly this.
			// Otherwise the pane you were last looking at is the one to spend.
			val target = (0 until paneCount).firstOrNull { panes[it] == null }
				?: focusedPane
			panes[target]?.let { forget(it) }

			// nothing else can be holding a pane, but a log left parked by an earlier layout would be
			// unreachable now that panes carry their own titles
			for (parked in openViewers.toList()) {
				if (panes.none { it === parked }) {
					forget(parked)
				}
			}

			openViewers.add(viewer)
			panes[target] = viewer
			focusedPane = target
			render()
			if (!expanded) {
				onPinnedToDock?.invoke()
			}
			onDockStateChange?.invoke()
			return viewer
		}

		/** Close every open log and tidy up the dock. */
		fun closeAll() {
			for (viewer in openViewers.toList()) {
				forget(viewer)
			}
			currentModalViewer?.let { forget(it) }
			currentModalViewer = null
			collapseSplitIfUnderused()
			render()
			onDockStateChange?.invoke()
		}

		/**
		 * One log means one pane.
		 *
		 * The log that is left takes the full width rather than sitting beside a hole, and the next log
		 * opened after that starts single rather than inheriting a split from a session that is over.
		 */
		private fun collapseSplitIfUnderused() {
			if (split && openViewers.size < 2) {
				split = false
			}
		}

		/**
		 * Close the logs overlay filling the main area, if that is where the logs are.
		 * Logs tucked in the bottom dock are left alone.
		 */
		fun closeCurrentAreaViewer() {
			if (expanded || currentModalViewer != null) {
				closeAll()
			}
		}

		/**
		 * Drop viewers whose dock DOM was removed during a layout rebuild.
		 * Keeps the shared [panelBottom] widget alive for remounting into the new Logs tab.
		 */
		fun prepareDockForLayoutRebuild(panelBottom: Div) {
			for (viewer in openViewers.toList()) {
				if ((viewer.panelBottom as? Div) === panelBottom) {
					forget(viewer)
				}
			}
			maximized = false
			emptyPaneElem.parent?.remove(emptyPaneElem)
			splitHandleElem.parent?.remove(splitHandleElem)
			// no log is mounted here any more, so any panel still in this dock is one the renderer lost
			// track of on the way out (see [sweepOrphanedPanels])
			sweepPanelElements(panelBottom, emptyList())
			if (dockElem === panelBottom) {
				dockElem = null
			}
		}

		/**
		 * Open a second view of one log, in the pane the log is not already in.
		 *
		 * The copy is a viewer of its own rather than a second window onto the first, so it brings its
		 * own tabs and its own stream subscription: it starts where any view of that job starts - first
		 * element, default tab - and is then pointed at whatever the user wants beside the original,
		 * another array element or another tab of the same job. It goes in the other pane, rather than
		 * the focused one, because the original is already filling its own.
		 */
		private fun openSecondView(viewer: ClusterJobLogViewer): ClusterJobLogViewer? {

			// a copy needs somewhere of its own to go
			if (!viewer.usesTabBarChrome) {
				return null
			}
			val opening = !split
			split = true

			val target = if (panes.indexOfFirst { it === viewer } == 0) 1 else 0
			val copy = viewer.duplicate()

			// the target pane's log is being replaced by the copy
			panes[target]?.takeIf { it !== viewer }?.let { forget(it) }

			openViewers.add(copy)
			panes[target] = copy
			focusedPane = target
			render()
			onDockStateChange?.invoke()
			if (opening) {
				slideSplitOpen()
			}
			return copy
		}

		/** Show [viewer] in [pane], trading places when it is already showing in the other pane. */
		private fun show(viewer: ClusterJobLogViewer, pane: Int) {
			val from = panes.indexOfFirst { it === viewer }
			if (from != pane) {
				if (from >= 0) {
					panes[from] = panes[pane]
				}
				panes[pane] = viewer
			}
			focusedPane = pane
			render()
		}

		/** Mark [pane] as the one the next log opened lands in, and that the dock controls act on. */
		private fun focusPane(pane: Int) {
			if (focusedPane != pane) {
				focusedPane = pane
				for (viewer in openViewers) {
					viewer.refreshDockChrome()
				}
			}
		}

		/**
		 * Exchange the logs in the two panes.
		 *
		 * The panes are placed by CSS `order`, so this only re-labels which is which: no panel is
		 * reinserted, and neither log loses its scroll position or its element selection.
		 */
		private fun swapPanes() {
			if (paneCount < 2) {
				return
			}
			val first = panes[0]
			panes[0] = panes[1]
			panes[1] = first
			focusedPane = if (focusedPane == 0) 1 else 0
			render()
		}

		/**
		 * Close one open log. The dock closes along with the last one.
		 *
		 * Closing one of two panes collapses the split, so the log that is left takes the full width
		 * rather than sitting beside a hole.
		 */
		private fun closeLog(viewer: ClusterJobLogViewer) {
			if (viewer.usesProjectLogsDock()) {
				saveLayoutPreference(expanded)
			}
			if (viewer === currentModalViewer) {
				currentModalViewer = null
			}
			collapseSplitAnimated(viewer) {
				forget(viewer)
				collapseSplitIfUnderused()
				render()
				onDockStateChange?.invoke()
			}
		}

		/**
		 * Shrink the pane holding [closing] out of the way, then run [close].
		 *
		 * A pane closing and the other jumping to full width in the same frame reads as the log having
		 * moved, or as the panel having been replaced by a different one. Sliding the division there
		 * instead says what actually happened: one log left, and the one still open took the space.
		 *
		 * [close] is deferred rather than run first because a pane with nothing in it has nothing to
		 * shrink - the log stays live and mounted for the couple of hundred milliseconds it takes to
		 * leave the screen, and is only taken off the wire at the end.
		 */
		private fun collapseSplitAnimated(closing: ClusterJobLogViewer, close: () -> Unit) {

			landSplitSlide?.invoke()

			val container = paneContainer()
			val leaving = panes.indexOfFirst { it === closing }
			val staying = (0 until paneCount).firstOrNull { it != leaving && panes[it] != null }

			// with no second pane, or nothing left to grow into the space, there is no movement to show
			if (container == null || paneCount < 2 || leaving < 0 || staying == null) {
				close()
				return
			}

			closing.dockableElem.addCssClass("logs-pane-closing")
			container.addCssClass("logs-split-collapsing")

			// the division retreats to whichever edge the leaving pane is against
			landSplitSlide = animateDockedLogsSplit(
				container,
				dockedLogsSplitPercent().toDouble(),
				if (leaving == 0) 0.0 else 100.0,
			) {
				landSplitSlide = null
				closing.dockableElem.removeCssClass("logs-pane-closing")
				container.removeCssClass("logs-split-collapsing")
				close()
				// the next split opens on the divider the user left, not on the edge this landed at
				applyDockedLogsSplit(container)
			}
		}

		/**
		 * Slide the division out of the edge as a second pane opens: [collapseSplitAnimated] in
		 * reverse, and for the same reason. Two panes appearing at half width in one frame reads as the
		 * panel having been swapped for a different one, where a boundary travelling out from the side
		 * reads as a pane opening beside the log that was already there.
		 *
		 * Called after [render] has laid the panes out at their settled division: this pulls them back
		 * to the edge before that frame is painted, and the tween returns them to it. The pane that
		 * opens is always the second one, so the edge is always the far side.
		 *
		 * Nothing fades, unlike a collapse, where the fade covers a log rewrapping its way into a pane
		 * that is about to be discarded. Here the arriving pane is the point.
		 */
		private fun slideSplitOpen() {
			val container = paneContainer()
				?: return
			if (paneCount < 2 || openViewers.isEmpty()) {
				return
			}
			landSplitSlide?.invoke()
			landSplitSlide = animateDockedLogsSplit(container, 100.0, dockedLogsSplitPercent().toDouble()) {
				landSplitSlide = null
			}
		}

		/** Take a viewer out of the open set, out of the DOM, and off the wire. */
		private fun forget(viewer: ClusterJobLogViewer) {
			openViewers.remove(viewer)
			for (i in panes.indices) {
				if (panes[i] === viewer) {
					panes[i] = null
				}
			}
			viewer.unmount()
			viewer.close()
		}

		/** Move the logs between the bottom dock and the main area. */
		private fun setExpanded(value: Boolean) {
			expanded = value
			saveLayoutPreference(value)
			render()
			if (!value) {
				onPinnedToDock?.invoke()
			}
			onDockStateChange?.invoke()
		}

		/**
		 * Open or close the second pane.
		 *
		 * Collapsing closes whatever the second pane held: with each pane titled by its own log and no
		 * switcher between them, a log left without a pane would be a stream nobody could reach.
		 */
		private fun setSplit(value: Boolean) {

			// closing the second pane by the control animates like closing it by its own button
			val leaving = (1 until maxPanes).mapNotNull { panes[it] }.firstOrNull()
			if (!value && leaving != null) {
				collapseSplitAnimated(leaving) { applySplit(false) }
				return
			}

			applySplit(value)
		}

		private fun applySplit(value: Boolean) {
			val opening = value && !split
			split = value
			if (!value) {
				for (i in 1 until maxPanes) {
					panes[i]?.let { forget(it) }
				}
			}
			render()
			onDockStateChange?.invoke()
			// last, so a listener that lays the dock out again cannot land the slide before it starts
			if (opening) {
				slideSplitOpen()
			}
		}

		private fun setMaximized(value: Boolean) {
			maximized = value
			render()
		}

		private fun saveLayoutPreference(expanded: Boolean) {
			if (openViewers.any { it.usesProjectLogsDock() }) {
				Storage.clusterJobLogsExpanded = expanded
			}
		}

		/**
		 * Reconcile the panes with the open set and mount what belongs on screen.
		 *
		 * Idempotent, and deliberately the only place that touches the dock's DOM, so every state
		 * change is just a mutation followed by a call here. Mounting checks whether a panel is
		 * already in the right place, so a re-render costs nothing and does not disturb scroll
		 * position or the tab bar of a log the user is reading.
		 */
		private fun render() {

			// Any other change to the panes lands a division that is still sliding, rather than laying
			// out around a pane that is on its way in or out. Safe to call from here, and worth it as
			// the one place that catches every caller: a collapse clears the field before it closes its
			// log, so the render that ends up making sees no animation left to land.
			landSplitSlide?.invoke()

			// drop assignments that no longer hold, then fill empty panes from logs that are parked
			for (i in panes.indices) {
				val viewer = panes[i]
				if (i >= paneCount || viewer == null || viewer !in openViewers) {
					panes[i] = null
				}
			}
			for (i in 0 until paneCount) {
				if (panes[i] == null) {
					panes[i] = openViewers.firstOrNull { open -> panes.none { it === open } }
				}
			}
			if (panes.getOrNull(focusedPane) == null) {
				focusedPane = (0 until paneCount).firstOrNull { panes[it] != null } ?: 0
			}

			for (viewer in openViewers) {
				if (panes.none { it === viewer }) {
					viewer.unmount()
				}
			}

			val dock = dockElem
			if (expanded || openViewers.isEmpty()) {
				dock?.let { closeDock(it) }
			}
			if (expanded) {
				for (i in 0 until paneCount) {
					panes[i]?.mountExpanded(i)
				}
			} else if (dock != null && openViewers.isNotEmpty()) {
				openDock(dock)
				for (i in 0 until paneCount) {
					panes[i]?.mountPinned(i)
				}
			}
			// The split class rides on whichever container is laying the panes out, so the one that is
			// not - the dock while the logs fill the page, or the area once they are tucked back - has
			// to lose it. The handle and the placeholder move themselves.
			val container = paneContainer()
			for (candidate in listOfNotNull(dockElem, areaElem)) {
				val active = candidate === container && paneCount > 1 && openViewers.isNotEmpty()
				candidate.setCssClass("docked-logs-split", active)
			}
			if (container != null) {
				mountEmptyPane(container)
				mountSplitHandle(container)
			} else {
				emptyPaneElem.parent?.remove(emptyPaneElem)
				splitHandleElem.parent?.remove(splitHandleElem)
			}

			for (viewer in openViewers) {
				viewer.refreshDockChrome()
			}

			sweepOrphanedPanels()

			// KVision leaves TouchSpin's ▲/▼ artifacts behind when a parked log's panel is unmounted
			destroyOrphanedTouchSpins()
		}

		/**
		 * Take out panels that are on screen without belonging to a pane.
		 *
		 * KVision only ever removes an element it still knows about, and it can lose track of one: a
		 * panel is rebuilt as a new element whenever it moves - between the panes, between the dock and
		 * the page - and a render that goes astray, because something else on the page moved DOM the
		 * renderer thinks it placed, leaves the element that was there orphaned in the container
		 * instead. Nothing reaches it after that. It is frozen at whatever it looked like when it was
		 * abandoned, closing the log it belonged to does not take it down, and every log opened after
		 * that stacks another one below it - which is the dock filling up with empty copies of itself.
		 *
		 * The panes know which elements are theirs, so they are also what tells the rest apart. Cheap
		 * enough to do on every render: a container has two panels in it, or three with the
		 * placeholder.
		 */
		private fun sweepOrphanedPanels() {

			// What the panes are entitled to. A pane whose panel has no element yet is one KVision has
			// still to build, and nothing here can tell which of the panels on screen was meant to be
			// it - so leave them all rather than sweep the wrong one.
			val kept = ArrayList<Element>()
			for (i in 0 until paneCount) {
				val viewer = panes[i]
					?: continue
				kept.add(viewer.dockableElem.getHTMLElement() ?: return)
			}
			// the placeholder counts as a panel, but only while it is one this render mounted
			emptyPaneElem
				.takeIf { it.parent != null }
				?.getHTMLElement()
				?.let { kept.add(it) }

			// Both containers, not only the one laying the panes out: the other one is exactly where a
			// panel left behind by the move between them would be.
			for (container in listOfNotNull<Widget>(dockElem, areaElem)) {
				sweepPanelElements(container, kept)
			}
		}

		/** Removes every log panel in [container] but the elements in [kept]. */
		private fun sweepPanelElements(container: Widget, kept: List<Element>) {
			val containerElem = container.getHTMLElement()
				?: return
			// anywhere inside, not just directly in it: a popup keeps its panel a few elements down
			val panels = containerElem.querySelectorAll(".cluster-job-log-panel")
			for (i in panels.length - 1 downTo 0) {
				val panel = panels.item(i) as? Element
					?: continue
				if (kept.none { it === panel }) {
					panel.remove()
				}
			}
		}

		/** The handle only exists while there are two panes to divide. */
		private fun mountSplitHandle(container: SimplePanel) {
			if (paneCount <= 1 || openViewers.isEmpty()) {
				splitHandleElem.parent?.remove(splitHandleElem)
				return
			}
			applyDockedLogsSplit(container)
			if (splitHandleElem.parent !== container) {
				splitHandleElem.parent?.remove(splitHandleElem)
				container.add(splitHandleElem)
			}
		}

		/** The placeholder only appears in a split whose second pane has no log to show. */
		private fun mountEmptyPane(container: SimplePanel) {
			val wanted = paneCount > 1 && openViewers.isNotEmpty() && panes.take(paneCount).any { it == null }
			if (!wanted) {
				emptyPaneElem.parent?.remove(emptyPaneElem)
				return
			}
			val pane = (0 until paneCount).first { panes[it] == null }
			for (i in 0 until maxPanes) {
				emptyPaneElem.removeCssClass(paneClass(i))
			}
			emptyPaneElem.addCssClass(paneClass(pane))
			// a card tucked in the dock and a card filling half the page are styled by different rules,
			// and the placeholder has to follow whichever the real panes are using
			emptyPaneElem.setCssClass("cluster-job-logs-pinned", !expanded)
			emptyPaneElem.setCssClass("cluster-job-logs-chrome-project", expanded)
			if (emptyPaneElem.parent !== container) {
				emptyPaneElem.parent?.remove(emptyPaneElem)
				container.add(emptyPaneElem)
			}
		}

		private fun openDock(dock: Div) {
			if (maximized) {
				dock.addCssClass("docked-logs-maximized")
			} else {
				dock.removeCssClass("docked-logs-maximized")
				ensureDockedLogsPanelHeight(dock)
			}
			dock.addCssClass("docked-logs-open")
		}

		private fun closeDock(dock: Div) {
			dock.removeCssClass("docked-logs-open")
			dock.removeCssClass("docked-logs-maximized")
			dock.removeCssClass("docked-logs-split")
			emptyPaneElem.parent?.remove(emptyPaneElem)
			splitHandleElem.parent?.remove(splitHandleElem)
			maximized = false
		}

		private fun paneClass(pane: Int): String =
			"logs-pane-$pane"
	}

	private val title =
		if (blockLabel != null) {
			"Logs for: $blockLabel · $name"
		} else {
			"Logs for: $name"
		}

	private val panelCssClasses: Set<String> = buildSet {
		add("cluster-job-logs")
		add("cluster-job-log-panel")
		when (chrome) {
			ClusterJobLogChrome.SessionDock -> {
				add("cluster-job-logs-chrome-dock")
				add("cluster-job-logs-chrome-session-dock")
				add("cluster-job-logs-segmented")
			}
			ClusterJobLogChrome.ProjectOverlay -> {
				add("cluster-job-logs-chrome-project")
				if (area != null) {
					add("cluster-job-logs-chrome-dock")
					add("cluster-job-logs-segmented")
				} else {
					add("cluster-job-log-modal")
				}
			}
		}
	}

	// show the logs either as a modal popup window, or as a panel filling the project area
	private val win: Modal? =
		if (chrome == ClusterJobLogChrome.ProjectOverlay && area == null) {
			Modal(
				caption = title,
				escape = true,
				closeButton = true,
				classes = setOf("dashboard-popup", "cluster-job-logs", "cluster-job-logs-popup", "max-height-dialog")
			)
		} else {
			null
		}

	private val panel: Div? =
		if (chrome == ClusterJobLogChrome.ProjectOverlay && area != null) {
			Div(classes = panelCssClasses)
		} else {
			null
		}

	/** Modal body content, or the in-area panel — the whole logs UI that can be pinned to the bottom bar. */
	private val dockableElem: Div = panel ?: Div(classes = panelCssClasses)

	// where loading/error indicators get added
	private val contentElem: Container = win ?: dockableElem

	private val tabs = LazyTabPanel(classes = setOf("tabs"))
	private val logsTabBar = Div(classes = setOf("cluster-job-logs-tab-bar"))
	/**
	 * Launch/Output bodies live here, not inside KVision's TabPanel.
	 *
	 * TabPanelContent keeps every pane in the layout (no `.active` on the pane), so both toolbars
	 * stacked whenever the bodies were children of the tabs.
	 */
	private val logBodiesElem = Div(classes = setOf("cluster-job-log-bodies"))

	/** Full description of this log, too long for a chip but the right thing for its tooltip. */
	private val dockLabel = logsDockLabel(chrome, blockLabel, name, startedAtMs)

	/** Array element this view is showing, for telling two views of one array job apart. */
	private var streamElement: Int? = null

	/** First cell of this pane's tab row: which log the pane is showing. */
	private val titleElem = Div(classes = setOf("cluster-job-logs-title"))

	/** The pane showing this viewer, or null while it is open but parked behind a chip. */
	private var mountedPane: Int? = null
	private val launchContentElem = Div(classes = setOf("launch-content"))

	/**
	 * Wrap toggle for everything in the Launch tab.
	 *
	 * The tab shows several text views at once - console output, the representative command, the
	 * launch script - and each brings a controls row of its own. Those rows are hidden in favour of
	 * this one toolbar, so the tab reads like the Output tab rather than like a stack of panels, which
	 * means this pill has to drive their wrapping as well as the tab's own text blocks.
	 */
	private val launchWrapPill = LogFilterPill(
		value = Storage.logWrapLines ?: true,
		label = "Wrap",
		title = "Wrap long lines",
	).apply {
		onChange = { value ->
			Storage.logWrapLines = value
			applyLaunchWrap(value)
		}
	}

	/** Wrap setters for the text views in the Launch tab, collected as they are built. */
	private val launchWrapAppliers = ArrayList<(Boolean) -> Unit>()

	private val launchControlsElem = Div(classes = setOf("controls")).apply {
		add(LogFontSizeControl())
		add(launchWrapPill)
	}

	/**
	 * Carries `log-view` for its controls row: that class is what the toolbar styling is scoped to,
	 * and [ScriptView] already leans on it the same way, so the row lands identical to the Output
	 * tab's without a second copy of it in the stylesheet.
	 */
	private val launchElem = Div(classes = setOfNotNull(
		"launch",
		"log-tab-body",
		"log-view",
		"nowrap".takeIf { !launchWrapPill.value },
	)).apply {
		add(launchControlsElem)
		add(launchContentElem)
	}
	private val outputElem = Div(classes = setOf("output", "log-tab-body"))

	private val logStreamer = LogStreamer(clusterJobId)
		.apply {
			outputElem.add(this)
		}

	private val pinButton: Button? =
		if (chrome == ClusterJobLogChrome.ProjectOverlay && panelBottom != null) {
			Button("", icon = "fas fa-chevron-down", classes = setOf("pin-button", "btn-primary-chip")).apply {
				title = "Tuck the logs panel to the bottom to keep it visible while working elsewhere."
				onClick {
					setExpanded(false)
				}
			}
		} else {
			null
		}

	private val unpinButton =
		Button("", icon = "fas fa-chevron-up", classes = setOf("unpin-button", "btn-primary-chip")).apply {
			visible = false
			title = "Untuck the logs panel back to the project area."
			onClick {
				setExpanded(true)
			}
		}

	/** Close control on the classic project-area header; hidden in modals until pinned to the bottom bar. */
	private val dockedCloseButton: Button =
		Button("", icon = "fas fa-times", classes = setOf("close-button", "btn-primary-chip")).apply {
			visible = panel != null
			title = "Close these logs"
			onClick {
				closeLog(this@ClusterJobLogViewer)
			}
		}

	/**
	 * Open a second view of *this* log in the other pane: two elements of one array side by side, or
	 * two tabs of any other job. Unlike the controls around it this one acts on a single log, so every
	 * pane carries it.
	 */
	private val compareButton: Button? =
		if (usesTabBarChrome) {
			Button("", icon = "fas fa-clone", classes = setOf("compare-button", "btn-primary-chip")).apply {
				title = "Open a second view of this log beside it, to read two parts of it at once."
				onClick {
					openSecondView(this@ClusterJobLogViewer)
				}
			}
		} else {
			null
		}

	/**
	 * Exchange the two panes' logs. Lives on the first pane, in the slot the split control gives up
	 * once there is a second log to swap with.
	 */
	private val swapButton: Button? =
		if (usesTabBarChrome) {
			Button("", icon = "fas fa-exchange-alt", classes = setOf("swap-button", "btn-primary-chip")).apply {
				title = "Swap the two logs between panels."
				onClick {
					swapPanes()
				}
			}
		} else {
			null
		}

	/**
	 * Show a second log beside this one, or collapse an empty second pane back. Only the first pane
	 * carries it, so a split does not offer the same control twice, and only until the second pane has
	 * a log of its own: from there, closing either pane is what collapses the split.
	 */
	private val splitButton: Button? =
		if (usesTabBarChrome) {
			Button("", icon = "fas fa-columns", classes = setOf("split-button", "btn-primary-chip")).apply {
				onClick {
					setSplit(!split)
				}
			}
		} else {
			null
		}

	/**
	 * Maximize / restore controls for the bottom logs dock. Only meaningful for the always-pinned
	 * session dock, where they toggle the dock between its normal height and the full available height.
	 * Mirrors the pin/unpin control pattern: two chevron chips that swap visibility.
	 */
	private val maximizeButton: Button? =
		if (chrome == ClusterJobLogChrome.SessionDock) {
			Button("", icon = "fas fa-chevron-up", classes = setOf("maximize-button", "btn-primary-chip")).apply {
				title = "Maximize the logs panel to fill the available space."
				onClick {
					setMaximized(true)
				}
			}
		} else {
			null
		}
	private val restoreButton: Button? =
		if (chrome == ClusterJobLogChrome.SessionDock) {
			Button("", icon = "fas fa-chevron-down", classes = setOf("restore-button", "btn-primary-chip")).apply {
				visible = false
				title = "Restore the logs panel to its docked size."
				onClick {
					setMaximized(false)
				}
			}
		} else {
			null
		}

	/** Close control on the tab row (session dock and project in-area overlay). */
	private val tabRowCloseButton: Button? =
		if (chrome == ClusterJobLogChrome.SessionDock || (chrome == ClusterJobLogChrome.ProjectOverlay && area != null)) {
			Button("", icon = "fas fa-times", classes = setOf("close-button", "btn-primary-chip", "cluster-job-logs-close")).apply {
				title = "Close these logs"
				onClick {
					closeLog(this@ClusterJobLogViewer)
				}
			}
		} else {
			null
		}

	private val dockTabRowEnd = Div(classes = setOf("cluster-job-logs-dock-row-end")).apply {
		div(classes = setOf("cluster-job-logs-dock-actions")) {
			compareButton?.let { add(it) }
			splitButton?.let { add(it) }
			swapButton?.let { add(it) }
			if (chrome == ClusterJobLogChrome.ProjectOverlay && area != null) {
				pinButton?.let { add(it) }
				add(unpinButton)
			}
			maximizeButton?.let { add(it) }
			restoreButton?.let { add(it) }
			tabRowCloseButton?.let { add(it) }
		}
	}

	private var clusterJobLog: ClusterJobLog? = null
	private var pinned = false

	init {

		(panelBottom as? Div)?.let { makeDockedLogsPanelResizable(it) }

		val logTabs = buildSharedTabs()
		val launchTab = logTabs.launch
		val outputTab = logTabs.output

		mountChrome()

		if (win != null) {

			// hide.bs.modal can fire while the dialog is being shown (and unmount() also calls
			// hide()). Tear the stream down only after the popup has actually left the screen.
			var modalWasShown = false
			win.onEvent {

				shownBsModal = {
					modalWasShown = true
					logStreamer.start()
				}
				hiddenBsModal = {
					if (modalWasShown && !pinned) {
						// Only once the dialog really has gone. Bootstrap also reports a hide for a
						// dialog that is still up, when a render rebuilds the element it was shown on,
						// and closing the log on that takes the panel out of a popup the reader is
						// looking at and drops its stream: a window with an empty pane in it that
						// nothing will ever fill.
						window.requestAnimationFrame {
							if (!win.isOnScreen()) {
								closeLog(this@ClusterJobLogViewer)
							}
						}
					}
				}
			}

		}

		// clicking anywhere in a pane focuses it, so the next log opened lands where you were looking
		dockableElem.onEvent {
			click = {
				mountedPane?.let { pane ->
					focusPane(pane)
				}
			}
		}

		AppScope.launch {
			clusterJobLog = load()
			val log = clusterJobLog
			if (log != null) {
				val showLaunchTab = updateLaunch(log)
				val savedTab =
					if (usesSegmentedTabs) {
						Storage.clusterJobLogTabIndex?.let { id: Int ->
							listOf(launchTab, outputTab).find { it.id == id }
						}
					} else {
						null
					}
				// the output tab covers a job in any state now, so it is only skipped when the job never
				// got far enough to produce output
				val defaultTab = if (showLaunchTab) {
					launchTab
				} else {
					outputTab
				}
				tabs.initWithDefaultTab(savedTab ?: defaultTab, sync = true)
			} else {
				tabs.initWithDefaultTab(sync = true)
			}
		}
	}

	/** Where this viewer opens: over the main area, or tucked into the bottom dock. */
	private fun opensExpanded(): Boolean =
		when (chrome) {
			ClusterJobLogChrome.SessionDock -> false
			// with no dock to tuck into, over the area is the only option
			ClusterJobLogChrome.ProjectOverlay -> panelBottom == null || Storage.clusterJobLogsExpanded == true
		}

	/**
	 * A second, independent view of the same log.
	 *
	 * A whole viewer rather than a shared body: each one holds its own stream subscription, and that
	 * is what lets the two sit on different elements of the same array.
	 */
	private fun duplicate(): ClusterJobLogViewer =
		ClusterJobLogViewer(clusterJobId, name, chrome, panelBottom, area, blockLabel, startedAtMs)

	/** Put this viewer's panel in [pane] of the bottom dock. */
	private fun mountPinned(pane: Int) {

		val dock = panelBottom as? Div
			?: return

		val moved = dockableElem.parent !== dock
		pinned = true
		win?.hide()

		if (moved) {
			dockableElem.parent?.remove(dockableElem)
			dockableElem.addCssClass("cluster-job-logs-pinned")
			dock.add(dockableElem)
		}

		if (mountedPane != pane) {
			for (i in 0 until maxPanes) {
				dockableElem.removeCssClass(paneClass(i))
			}
			dockableElem.addCssClass(paneClass(pane))
			mountedPane = pane
		}

		if (moved) {
			tabs.reapplyTabLinkClasses()
			if (logStreamer.autoScroll.value) {
				logStreamer.scrollToBottom()
			}
		}
	}

	/** Put this viewer's panel over the main area, or in its popup when there is no area. */
	private fun mountExpanded(pane: Int) {

		pinned = false
		dockableElem.removeCssClass("cluster-job-logs-pinned")
		for (i in 0 until maxPanes) {
			dockableElem.setCssClass(paneClass(i), i == pane)
		}
		mountedPane = pane

		if (win != null) {
			if (dockableElem.parent !== win) {
				dockableElem.parent?.remove(dockableElem)
				win.add(dockableElem)
			}
			win.show()
			return
		}

		val area = area
			?: return
		if (dockableElem.parent !== area) {
			dockableElem.parent?.remove(dockableElem)
			area.destroyTouchSpins()
			area.add(dockableElem)
			tabs.reapplyTabLinkClasses()
			if (logStreamer.autoScroll.value) {
				logStreamer.scrollToBottom()
			}
		}
	}

	/** Take the panel off screen. */
	private fun unmount() {
		win?.hide()
		// Taken off the widget tree and then, if that left it on the page, off the page as well. KVision
		// only removes an element it still knows about, and a panel it has lost track of would otherwise
		// stay in the dock for good - see [sweepOrphanedPanels], which is what catches the ones this
		// cannot, the elements no widget points at any more.
		val elem = dockableElem.getHTMLElement()
		dockableElem.parent?.remove(dockableElem)
		elem
			?.takeIf { it.parentElement != null }
			?.remove()
		dockableElem.removeCssClass("cluster-job-logs-pinned")
		for (i in 0 until maxPanes) {
			dockableElem.removeCssClass(paneClass(i))
		}
		mountedPane = null
		pinned = false
	}

	/**
	 * Rebuild this pane's title and its share of the dock controls.
	 *
	 * Each pane is titled with the log it is showing. The controls that act on the dock as a whole are
	 * split between the panes rather than repeated in both, since at half width the row has no space
	 * to say the same thing twice: what arranges the panes belongs to the first pane, and what grows
	 * the whole thing to the last, so each control keeps one home wherever the split stands.
	 */
	private fun refreshDockChrome() {

		if (!usesTabBarChrome) {
			return
		}

		val pane = mountedPane
		val label = paneTitle()
		titleElem.removeAll()
		// The panel names itself with the same document icon as the Jobs panel button that opens it,
		// rather than with words: it says the same thing in every pane, so the title beside it is left
		// to the part that differs - which is what has to survive the ellipsis at half width. Titled
		// for the tooltip, and for anything reading the row out.
		titleElem.add(Span(classes = setOf("cluster-job-logs-kind")).apply {
			iconStyled("far fa-file-alt")
			title = "Logs"
		})
		titleElem.add(Span(label, classes = setOf("cluster-job-logs-dock-label")).apply {
			// half a dock is not much room for a title, and this one ellipsizes
			title = label
		})

		dockableElem.setCssClass("logs-pane-focused", paneCount > 1 && pane == focusedPane)

		compareButton?.visible = pane != null

		val first = pane == 0
		val last = pane != null && pane == paneCount - 1

		// Two logs side by side is what the first pane's slot is for once they are both there: swapping
		// them, rather than a split control with nothing left to offer. The split control keeps the slot
		// while the second pane is still empty, where it is the only way back from a split nobody wanted.
		val bothPanes = paneCount > 1 && panes.take(paneCount).all { it != null }
		splitButton?.let {
			it.visible = first && !bothPanes
			it.title =
				if (split) {
					"Close the second panel and give this log the full width."
				} else {
					"Show a second log beside this one."
				}
			it.setCssClass("active", split)
		}
		swapButton?.visible = first && bothPanes
		pinButton?.visible = last && expanded
		unpinButton.visible = last && !expanded
		maximizeButton?.visible = last && !maximized
		restoreButton?.visible = last && maximized
	}

	/**
	 * Title for this pane: the same full description the row carried before there were two of them.
	 *
	 * Two views of one array job would otherwise be titled identically, so those name the element they
	 * are showing - which is the whole point of opening a log twice. Two views of any other job get the
	 * same title in both panes, and are told apart by the tab each one has open, which its own tab bar
	 * is already showing directly under the title.
	 */
	private fun paneTitle(): String {
		val sharesJob = openViewers.any { it !== this && it.clusterJobId == clusterJobId }
		val element = streamElement
		return if (sharesJob && element != null) {
			"$dockLabel · #$element"
		} else {
			dockLabel
		}
	}

	private suspend fun load(): ClusterJobLog? {

		// load initial info from the server
		val loading = contentElem.loading("Loading logs ...")
		try {
			return Services.clusterJobs.log(clusterJobId)
		} catch (t: Throwable) {
			contentElem.errorMessage(t)
			return null
		} finally {
			contentElem.remove(loading)
		}
	}

	private fun updateLaunch(clusterJobLog: ClusterJobLog): Boolean {

		// show the launch tab by default, since that's where the launch errors will be
		var showLaunchTab = true

		launchContentElem.removeAll()

		// show the launch info
		if (clusterJobLog.submitFailure != null) {

			launchContentElem.h2("Success:")
			launchContentElem.div(classes = setOf("section")) {
				content = "No"
			}
			launchContentElem.h2("Reason:")
			launchContentElem.div(classes = setOf("section")) {
				tag(TAG.PRE) {
					content = clusterJobLog.submitFailure
				}
			}

		} else if (clusterJobLog.launchResult != null) {

			launchContentElem.h2("Success:")
			launchContentElem.div(classes = setOf("section")) {
				content =
					if (clusterJobLog.launchResult.success) {
						// launch worked! show something else instead
						showLaunchTab = false
						"Yes"
					} else {
						"No"
					}
			}
			launchContentElem.h2("Command")
			launchContentElem.div(classes = setOf("commands", "section")) {
				content = clusterJobLog.launchResult.command ?: "(no launch command)"
			}
			launchContentElem.h2("Console Output")
			launchContentElem.div(classes = setOf("commands", "section")) {
				val log = clusterJobLog.launchResult.out
					.takeIf { it.isNotBlank() }
				if (log != null) {
					add(this@ClusterJobLogViewer.launchLogView(log))
				} else {
					span("(none)", classes = setOf("empty"))
				}
			}

		}
		
		// show waiting info, if any
		// NOTE: Always show waiting info, even if the job has launched (from the website),
		//       because the job could still be waiting inside the job scheduler (eg, SLURM).
		launchContentElem.h1("Waiting")
		val elem = launchContentElem.div()
		val loading = elem.loading("Checking ...")
		AppScope.launch {

			val reason = try {
				Services.clusterJobs.waitingReason(clusterJobId)
			} catch (t: Throwable) {
				launchContentElem.errorMessage(t)
				return@launch
			} finally {
				elem.remove(loading)
			}

			elem.content = reason
		}

		// show the commands
		launchContentElem.h1("Representative command").apply {
			title = "Cluster jobs may have many different commands. Shown here is one such command, as an example."
		}
		launchContentElem.div(classes = setOf("commands")) {
			content = clusterJobLog.representativeCommand
		}

		// show the params, if any
		launchContentElem.h1("Parameters")
		launchContentElem.div(classes = setOf("params")) {
			val params = clusterJobLog.commandParams
				?.takeIf { it.isNotBlank() }
			if (params != null) {

				// load the args for this job
				val paramsLoading = loading()
				AppScope.launch {
					val args = try {
						Args.fromJson(Services.jobs.getAllArgs())
					} finally {
						remove(paramsLoading)
					}

					// render the arg values
					table {
						for ((arg, value) in params.toArgValues(args).entries) {
							if (value == null) {
								continue
							}
							tr {
								td(arg.fullId, classes = setOf("name"))
								td(":")
								td(value.toString(), classes = setOf("value"))
							}
						}
					}
				}
			} else {
				content = "(none)"
			}
		}

		// show the full launch script
		launchContentElem.h1("Script")
		launchContentElem.div(classes = setOf("script")) {

			// show the chosen template, if any
			div("Template: ${clusterJobLog.template ?: "(none)"}")

			// show the launch script
			if (clusterJobLog.launchScript != null) {
				add(this@ClusterJobLogViewer.launchScriptView(clusterJobLog.launchScript))
			} else {
				content = "(none)"
			}
		}

		return showLaunchTab
	}

	private fun close() {
		logStreamer.close()
	}

	private fun applyLaunchWrap(wrap: Boolean) {
		launchElem.setCssClass("nowrap", !wrap)
		for (applyWrap in launchWrapAppliers) {
			applyWrap(wrap)
		}
	}

	/** A log view for the Launch tab: no controls row of its own, wrapping driven by the tab toolbar. */
	private fun launchLogView(text: String): LogView =
		LogView.fromText(text).apply {
			hideControls()
			setWrap(launchWrapPill.value)
			launchWrapAppliers.add(this::setWrap)
		}

	/** As [launchLogView], for the launch script. */
	private fun launchScriptView(text: String): ScriptView =
		ScriptView.fromText(text).apply {
			setWrap(launchWrapPill.value)
			launchWrapAppliers.add(this::setWrap)
		}

	/** True for the project/block logs whose layout choice is worth remembering between opens. */
	private fun usesProjectLogsDock(): Boolean =
		chrome == ClusterJobLogChrome.ProjectOverlay && panelBottom != null && area != null

	private data class LogTabHandles(
		val launch: LazyTabPanel.LazyTab,
		val output: LazyTabPanel.LazyTab,
	)

	/** Shared Launch / Output tabs; only chrome and tab styling differ. */
	private fun buildSharedTabs(): LogTabHandles {
		val launchTab =
			tabs.addTab(
				"Launch",
				icon = "fas fa-rocket".takeIf { usesSegmentedTabs },
			) { }
		val outputTab =
			tabs.addTab(
				"Output",
				icon = "fas fa-file-alt".takeIf { usesSegmentedTabs },
			) { }
		logStreamer.onStreamLiveChange = { live ->
			AppScope.launch {
				tabs.setTabLinkClass(outputTab.id, "stream-tab-live", live)
			}
		}
		logStreamer.onElementChange = { arrayId ->
			streamElement = arrayId
			// both panes' titles change when two views of one job are showing, since that is what tells
			// them apart, and the clone control appears only once a job is known to be an array
			AppScope.launch {
				for (viewer in openViewers) {
					viewer.refreshDockChrome()
				}
			}
		}
		fun showOnly(active: LazyTabPanel.LazyTab) {
			val showLaunch = active === launchTab
			launchElem.visible = showLaunch
			outputElem.visible = !showLaunch
			launchElem.setCssClass("cluster-job-log-tab-hidden", !showLaunch)
			outputElem.setCssClass("cluster-job-log-tab-hidden", showLaunch)
			dockableElem.setCssClass("cluster-job-logs-show-launch", showLaunch)
			dockableElem.setCssClass("cluster-job-logs-show-output", !showLaunch)
			tabs.setCssClass("cluster-job-logs-show-launch", showLaunch)
			tabs.setCssClass("cluster-job-logs-show-output", !showLaunch)
			win?.setCssClass("cluster-job-logs-show-launch", showLaunch)
			win?.setCssClass("cluster-job-logs-show-output", !showLaunch)
		}
		launchTab.onActivate = {
			showOnly(launchTab)
		}
		outputTab.onActivate = {
			showOnly(outputTab)
			logStreamer.start()
		}
		if (usesSegmentedTabs) {
			tabs.persistence = Storage::clusterJobLogTabIndex
			Storage.clusterJobLogTabIndex?.let { id ->
				tabs.presetActiveTab(id)
			}
		}
		return LogTabHandles(launchTab, outputTab)
	}

	private fun mountChrome() {
		when {
			usesTabBarChrome -> mountTabBarChrome()
			chrome == ClusterJobLogChrome.ProjectOverlay -> mountModalChrome()
		}
	}

	/** Segmented tab row: chips on the left, tabs and trailing actions on the right. */
	private fun mountTabBarChrome() {
		logsTabBar.add(titleElem)
		logsTabBar.add(tabs)
		logsTabBar.add(dockTabRowEnd)
		dockableElem.add(logsTabBar)
		mountLogBodies()
	}

	/** Modal popup: caption carries the title; pin/unpin in a compact header when tucking is available. */
	private fun mountModalChrome() {
		if (panelBottom != null) {
			dockableElem.div(classes = setOf("header")) {
				span(classes = setOf("title"))
				span(classes = setOf("header-actions")) {
					pinButton?.let { add(it) }
					add(unpinButton)
					add(dockedCloseButton)
				}
			}
		}
		dockableElem.add(tabs)
		mountLogBodies()
	}

	/** One Launch/Output host for popup and dock, outside the TabPanel. */
	private fun mountLogBodies() {
		logBodiesElem.add(launchElem)
		logBodiesElem.add(outputElem)
		dockableElem.add(logBodiesElem)
		// Output from the first frame: which tab to show is only known once the log's info has been
		// fetched, and until then both bodies are mounted. The popup's own rules are written against
		// the dialog, so it is told as well as the panel - otherwise the Launch body shares the pane
		// with the Output one for the length of that round trip.
		dockableElem.addCssClass("cluster-job-logs-show-output")
		win?.addCssClass("cluster-job-logs-show-output")
	}

}

/** Add or remove a class by flag, for the state classes that get flipped as panes come and go. */
private fun Widget.setCssClass(name: String, on: Boolean) {
	if (on) {
		addCssClass(name)
	} else {
		removeCssClass(name)
	}
}

/** True while this widget has a box on the page, ie there is something there to be looked at. */
private fun Widget.isOnScreen(): Boolean {
	val rect = getHTMLElement()
		?.getBoundingClientRect()
		?: return false
	return rect.width > 0.0 && rect.height > 0.0
}

/** What the pane's title says, the "Logs" pill beside it having said which panel this is. */
private fun jobAndStartLabel(jobName: String, startedAtMs: Long?): String {
	val timestamp = startedAtMs?.let { Date(it).toLocaleString() }
	return if (timestamp != null) {
		"$jobName · $timestamp"
	} else {
		jobName
	}
}

private fun logsDockLabel(
	chrome: ClusterJobLogChrome,
	blockLabel: String?,
	clusterJobName: String,
	startedAtMs: Long? = null,
): String =
	when (chrome) {
		ClusterJobLogChrome.SessionDock -> jobAndStartLabel(clusterJobName, startedAtMs)
		ClusterJobLogChrome.ProjectOverlay -> {
			val jobName =
				if (blockLabel != null) {
					"$blockLabel - $clusterJobName"
				} else {
					clusterJobName
				}
			jobAndStartLabel(jobName, startedAtMs)
		}
	}

internal fun clusterJobResultGlyph(
	resultType: ClusterJobResultType?,
	exitCode: Int?,
): Span =
	Span(classes = setOf("array-log-result")).also {
		updateClusterJobResultGlyph(it, resultType, exitCode)
	}

internal fun updateClusterJobResultGlyph(
	glyph: Span,
	resultType: ClusterJobResultType?,
	exitCode: Int?,
) {
	glyph.removeAll()
	val icon = when (resultType) {
		ClusterJobResultType.Success -> "fas fa-check-circle"
		ClusterJobResultType.Failure -> "fas fa-exclamation-triangle"
		ClusterJobResultType.Canceled -> "fas fa-ban"
		null -> null
	}
	if (icon != null) {
		glyph.iconStyled(icon, classes = setOf("icon"))
		glyph.title = buildString {
			append(resultType?.name ?: "Unknown")
			exitCode?.let { append(" (exit $it)") }
		}
	}
}
