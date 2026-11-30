package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.formatSecondsDuration
import edu.duke.bartesaghi.micromon.services.WebsocketConnector
import io.kvision.html.*
import kotlinx.browser.window
import kotlin.js.Date
import kotlin.math.ceil


/**
 * The bar under the page header that says when the page lost its live connection to the server.
 *
 * Every [WebsocketControl] reports here. The bar shows one of:
 *   - reconnecting: the connection dropped and comes back by itself (with when, and a button to try now)
 *   - disconnected: the connection is gone until someone reconnects (with why, and a Reconnect button)
 *   - reconnected: a short note once everything is back
 * and nothing while every connection on the page is healthy.
 */
object ConnectionBanner {

	private var elem: Div? = null
	private val controls = ArrayList<WebsocketControl>()
	private var ticker: Int? = null
	private var hideRestoredTimer: Int? = null
	private var showingProblem = false

	/** What the bar shows now, so the once-a-second redraw only rebuilds it when that changes. */
	private var shownKey: String? = null
	private var statusElem: Span? = null
	private var buttonElem: Button? = null
	private var problems: List<Problem> = emptyList()

	private const val RESTORED_MS = 4000

	fun attach(elem: Div) {
		this.elem = elem
		elem.visible = false
		refresh()
	}

	fun register(control: WebsocketControl) {
		if (control !in controls) {
			controls.add(control)
		}
	}

	private enum class Kind { Reconnecting, Stopped }

	private class Problem(val control: WebsocketControl, val kind: Kind)

	private fun problemOf(control: WebsocketControl): Problem? {
		val connector = control.connector
		if (control.suppressDisconnectedIndicator || connector.closedByCaller) {
			return null
		}
		return when {
			connector.state == WebsocketConnector.State.Connected -> null
			connector.reconnecting -> Problem(control, Kind.Reconnecting)
			// after a Reconnect click: keep saying so until it is back
			connector.state == WebsocketConnector.State.Connecting && control.wasDown -> Problem(control, Kind.Reconnecting)
			connector.state == WebsocketConnector.State.Disconnected && control.wasDown -> Problem(control, Kind.Stopped)
			else -> null
		}
	}

	fun refresh() {

		// forget the controls of pages that are gone; they were closed with disconnect()
		controls.removeAll { it.connector.closedByCaller && !it.isOnPage() }

		val elem = elem ?: return
		val problems = controls
			.filter { it.isOnPage() }
			.mapNotNull { problemOf(it) }

		if (problems.isEmpty()) {
			stopTicker()
			// only say "reconnected" when a connection came back, not when its page was closed
			val cameBack = this.problems.any { it.control.connector.state == WebsocketConnector.State.Connected }
			this.problems = problems
			val wasShowingProblem = showingProblem
			showingProblem = false
			if (wasShowingProblem && cameBack) {
				showRestored(elem)
			} else if (wasShowingProblem || hideRestoredTimer == null) {
				hideRestoredTimer?.let { window.clearTimeout(it) }
				hideRestoredTimer = null
				elem.visible = false
				shownKey = null
			}
			return
		}

		this.problems = problems
		showingProblem = true
		hideRestoredTimer?.let { window.clearTimeout(it) }
		hideRestoredTimer = null

		val stopped = problems.filter { it.kind == Kind.Stopped }
		if (stopped.isNotEmpty()) {
			showStopped(elem, stopped)
		} else {
			showReconnecting(elem, problems)
		}
		elem.visible = true
		startTicker()
	}

	/** Rebuilds the bar when [key] differs from what it shows; returns false when it was left as is. */
	private fun Div.rebuild(state: String, key: String): Boolean {
		if (shownKey == key) {
			return false
		}
		shownKey = key
		removeAll()
		statusElem = null
		buttonElem = null
		for (c in listOf("reconnecting", "stopped", "restored")) {
			removeCssClass(c)
		}
		addCssClass(state)
		return true
	}

	private fun Div.message(title: String, text: String) {
		div(classes = setOf("connection-banner-message")) {
			span(title, classes = setOf("connection-banner-title"))
			span(" $text")
		}
	}

	private fun connectionsNote(count: Int): String =
		if (count > 1) " ($count connections)" else ""

	private fun reconnectAll() {
		for (p in problems) {
			p.control.connector.connect()
		}
		refresh()
	}

	private fun showReconnecting(elem: Div, problems: List<Problem>) {

		val connectors = problems.map { it.control.connector }
		val connecting = connectors.any { it.state == WebsocketConnector.State.Connecting }
		val status = when {
			connecting -> "Reconnecting…"
			else -> connectors.mapNotNull { it.nextAttemptAt }.minOrNull()?.let { at ->
				val seconds = ceil((at - Date.now())/1000.0).toInt()
				if (seconds <= 0) "Reconnecting…" else "Trying again in $seconds s"
			} ?: "Will reconnect when you return to this tab"
		}

		if (elem.rebuild("reconnecting", "reconnecting:${problems.size}")) {
			elem.icon("fas fa-sync-alt fa-spin connection-banner-icon")
			elem.message(
				"Connection to the server lost.",
				"Live updates on this page are paused${connectionsNote(problems.size)}."
			)
			statusElem = elem.span(classes = setOf("connection-banner-status"))
			buttonElem = elem.button("Reconnect now", style = ButtonStyle.OUTLINEPRIMARY) {
				addCssClass("btn-sm")
				addCssClass("connection-banner-button")
				onClick {
					reconnectAll()
				}
			}
		}

		statusElem?.content = status
		buttonElem?.disabled = connectors.all { it.state == WebsocketConnector.State.Connecting }
	}

	private fun showStopped(elem: Div, stopped: List<Problem>) {

		// say why, when we know
		val connector = stopped.first().control.connector
		val error = stopped.firstNotNullOfOrNull { it.control.lastError }
		val reason = when {
			error != null -> {
				val type = error::class.simpleName ?: "Error"
				"$type: ${error.message ?: "(no error message)"}"
			}
			connector.closedForIdle -> connector.finalIdleReport?.let { idle ->
				"Closed after ${idle.idleSeconds.formatSecondsDuration()} without activity in a background tab."
			} ?: "Closed after a long time without activity in a background tab."
			else -> connector.finalIdleReport?.let { idle ->
				"The connection was open for ${idle.openSeconds.formatSecondsDuration()}."
			}
		}

		if (elem.rebuild("stopped", "stopped:${stopped.size}:$reason")) {
			elem.icon("fas fa-exclamation-triangle connection-banner-icon")
			elem.message(
				"Disconnected from the server.",
				"This page is not receiving live updates${connectionsNote(stopped.size)}, so job status and logs may be out of date."
			)
			if (reason != null) {
				elem.span(reason, classes = setOf("connection-banner-status")).apply {
					title = reason
				}
			}
			elem.button("Reconnect", style = ButtonStyle.PRIMARY) {
				addCssClass("btn-sm")
				addCssClass("connection-banner-button")
				onClick {
					reconnectAll()
				}
			}
		}
	}

	private fun showRestored(elem: Div) {
		elem.rebuild("restored", "restored")
		elem.icon("fas fa-check-circle connection-banner-icon")
		elem.message("Reconnected.", "Live updates have resumed.")
		elem.visible = true
		hideRestoredTimer?.let { window.clearTimeout(it) }
		hideRestoredTimer = window.setTimeout({
			hideRestoredTimer = null
			if (!showingProblem) {
				elem.visible = false
				shownKey = null
			}
		}, RESTORED_MS)
	}

	/** Redraws every second while there is a problem: the countdown, and pages that were closed. */
	private fun startTicker() {
		if (ticker != null) {
			return
		}
		ticker = window.setInterval({ refresh() }, 1000)
	}

	private fun stopTicker() {
		ticker?.let { window.clearInterval(it) }
		ticker = null
	}
}
