package edu.duke.bartesaghi.micromon

import kotlinx.browser.document
import kotlinx.browser.localStorage
import kotlinx.browser.window
import org.w3c.dom.Element
import kotlin.js.json


/** The browser's PerformanceObserver, which Kotlin's DOM bindings don't cover. */
external class PerformanceObserver(callback: (dynamic) -> Unit) {
	fun observe(options: dynamic)
}


/**
 * Measures how busy the page is, to put numbers on "the site feels stuck".
 *
 * Off unless the browser's local storage has a `perfProbe` entry:
 * run `localStorage.perfProbe = 1` in the console and reload. To turn it off again,
 * run `localStorage.removeItem("perfProbe")` and reload.
 *
 * While on, it prints one console line every few seconds in which something happened:
 *   - the realtime messages received, by type
 *   - the long tasks: stretches over 50 ms in which the page could not react to anything
 *   - the slow clicks: how long a click waited before its handler ran
 *   - the clicks that landed on a bare log-area overlay, which covers its whole pane
 *
 * `perfProbeTotals()` in the console prints the same counts added up since it was last called,
 * so calling it before and after an action measures that action.
 */
object PerfProbe {

	private const val STORAGE_KEY = "perfProbe"
	private const val REPORT_MS = 5000
	private const val SLOW_CLICK_MS = 100

	/** Panes that cover everything under them and take the clicks whenever they have a child. */
	private val OVERLAY_CLASSES = listOf("block-view-log-area", "project-log-area")

	/** The message's class name, from the type the JSON starts with. */
	private val MESSAGE_TYPE = Regex("^\\{\"type\":\"[^\"]*[.$]([A-Za-z0-9_]+)\"")

	private class Counts {

		var messages = 0
		val messagesByType = HashMap<String,Int>()
		var longTasks = 0
		var longTaskMs = 0.0
		var longestTaskMs = 0.0
		var slowClicks = 0
		var worstClickWaitMs = 0.0
		var overlayClicks = 0

		fun isEmpty(): Boolean =
			messages == 0 && longTasks == 0 && slowClicks == 0 && overlayClicks == 0

		fun clear() {
			messages = 0
			messagesByType.clear()
			longTasks = 0
			longTaskMs = 0.0
			longestTaskMs = 0.0
			slowClicks = 0
			worstClickWaitMs = 0.0
			overlayClicks = 0
		}

		fun describe(): String {
			val parts = ArrayList<String>()
			if (messages > 0) {
				val types = messagesByType.entries
					.sortedByDescending { it.value }
					.take(5)
					.joinToString(", ") { "${it.key} ${it.value}" }
				parts.add("$messages realtime messages ($types)")
			}
			parts.add("$longTasks long tasks, ${longTaskMs.toInt()} ms in total, longest ${longestTaskMs.toInt()} ms")
			if (slowClicks > 0) {
				parts.add("$slowClicks slow clicks, longest wait ${worstClickWaitMs.toInt()} ms")
			}
			if (overlayClicks > 0) {
				parts.add("$overlayClicks clicks on a bare overlay")
			}
			return parts.joinToString("; ")
		}
	}

	/** Since the last periodic line. */
	private val recent = Counts()
	/** Since the last call to perfProbeTotals(). */
	private val totals = Counts()

	var enabled = false
		private set

	private inline fun record(block: (Counts) -> Unit) {
		block(recent)
		block(totals)
	}

	fun start() {

		enabled = try {
			localStorage.getItem(STORAGE_KEY) != null
		} catch (t: Throwable) {
			// no local storage, no probe
			false
		}
		if (!enabled) {
			return
		}

		val observerClass: dynamic = window.asDynamic().PerformanceObserver
		val entryTypes: Array<String> =
			if (observerClass != null && observerClass.supportedEntryTypes != null) {
				observerClass.supportedEntryTypes.unsafeCast<Array<String>>()
			} else {
				emptyArray()
			}

		if ("longtask" in entryTypes) {
			PerformanceObserver { list ->
				for (entry in list.getEntries().unsafeCast<Array<dynamic>>()) {
					val ms = entry.duration.unsafeCast<Double>()
					record {
						it.longTasks++
						it.longTaskMs += ms
						if (ms > it.longestTaskMs) {
							it.longestTaskMs = ms
						}
					}
				}
			}.observe(json("type" to "longtask"))
		}

		if ("event" in entryTypes) {
			PerformanceObserver { list ->
				for (entry in list.getEntries().unsafeCast<Array<dynamic>>()) {
					// one click also reports its pointer and mouse events, so count only the click itself
					if (entry.name != "click") {
						continue
					}
					val waitMs = entry.processingStart.unsafeCast<Double>() - entry.startTime.unsafeCast<Double>()
					if (waitMs < SLOW_CLICK_MS) {
						continue
					}
					record {
						it.slowClicks++
						if (waitMs > it.worstClickWaitMs) {
							it.worstClickWaitMs = waitMs
						}
					}
				}
			}.observe(json("type" to "event", "durationThreshold" to SLOW_CLICK_MS))
		}

		document.addEventListener("click", { event ->
			val target = event.target as? Element
			if (target != null && OVERLAY_CLASSES.any { target.classList.contains(it) }) {
				record { it.overlayClicks++ }
				console.log("[perf] a click landed on the bare overlay \"${target.className}\""
					+ " (${target.childElementCount} children), so nothing under it received the click")
			}
		}, true)

		window.setInterval({
			if (!recent.isEmpty()) {
				console.log("[perf] last ${REPORT_MS/1000} s: ${recent.describe()}")
				recent.clear()
			}
		}, REPORT_MS)

		window.asDynamic().perfProbeTotals = {
			console.log("[perf] since the last perfProbeTotals(): ${totals.describe()}")
			totals.clear()
		}

		val missing = listOf("longtask" to "long tasks", "event" to "slow clicks")
			.filter { (type, _) -> type !in entryTypes }
			.map { (_, name) -> name }
		console.log("[perf] probe on. perfProbeTotals() prints the totals and starts them over."
			+ if (missing.isEmpty()) "" else " This browser can't measure: ${missing.joinToString(", ")}.")
	}

	/** Counts one message received on any realtime connection. */
	fun message(text: String) {
		if (!enabled) {
			return
		}
		val type = MESSAGE_TYPE.find(text)?.groupValues?.get(1) ?: "other"
		// the keep-alive answers say nothing about what the page has to do
		if (type == "Pong") {
			return
		}
		record {
			it.messages++
			it.messagesByType[type] = (it.messagesByType[type] ?: 0) + 1
		}
	}
}
