package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import io.kvision.core.Component
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.html.*
import io.kvision.html.div
import io.kvision.modal.Modal
import js.ansicolor.addAnsiContent
import js.getHTMLElement
import kotlinx.browser.window
import kotlinx.coroutines.delay


/**
 * NOTE: to get the scrolling to work correctly in a popup/modal window,
 * you'll also need to set some styles on the `modal-body` part of the popup:
 *
 * display: flex;
 * flex-direction: column;
 * overflow-y: hidden;
 *
 * and also all html elements in the tree path between `modal-body` and this one
 * Isn't CSS fun?
 */
class LogView : Div(classes = setOf("log-view")) {

	companion object {

		const val maxNumFormattedLines = 1000

		private const val nowrapClassname = "nowrap"
		private const val showDebugClassname = "show-debug-info"
		private const val showTimestampClassname = "show-timestamp-info"

		fun fromText(text: String?) =
			LogView().apply {
				setLog(text)
			}

		fun showPopup(title: String, function: suspend () -> String) {

			val win = Modal(
				caption = title,
				escape = true,
				closeButton = true,
				classes = setOf("dashboard-popup", "max-height-dialog", "log-view-popup")
			)
			win.show()

			AppScope.launch {

				val loading = win.loading("Loading logs ...")
				val log = try {
					delayAtLeast(200) {
						function()
					}
				} catch (t: Throwable) {
					win.errorMessage(t)
					return@launch
				} finally {
					win.remove(loading)
				}

				val view = LogView()
				win.add(view)
				view.addMsg(log)
			}
		}

		/** Load a log into [container] inline (same content as [showPopup], without a modal). */
		suspend fun loadInto(container: Container, load: suspend () -> String) {
			container.removeAll()
			val loading = container.loading("Loading logs ...")
			try {
				val log = delayAtLeast(200) { load() }
				container.remove(loading)
				container.add(fromText(log))
			} catch (t: Throwable) {
				container.remove(loading)
				container.errorMessage(t)
			}
		}
	}


	var onScroll: ((Double, Double) -> Unit)? = null


	class LineElem(lineNum: Int?) : Tr(classes = setOf("log-line")) {

		val contentElem = Td()

		init {
			td {
				lineNum?.let { content = it.toString() }
			}
			add(contentElem)
		}
	}


	private val wrapPill = LogFilterPill(
		value = Storage.logWrapLines ?: true,
		label = "Wrap",
		title = "Wrap long lines",
	).apply {
		onChange = { value ->
			Storage.logWrapLines = value
			if (value) {
				this@LogView.lines.removeCssClass(nowrapClassname)
			} else {
				this@LogView.lines.addCssClass(nowrapClassname)
			}
		}
	}

	private val showDebugPill = LogFilterPill(
		value = Storage.logShowDebugInfo ?: false,
		label = "Debug",
		title = "Show debug info on each line",
	).apply {
		onChange = { value ->
			Storage.logShowDebugInfo = value
			if (value) {
				this@LogView.lines.addCssClass(showDebugClassname)
			} else {
				this@LogView.lines.removeCssClass(showDebugClassname)
			}
		}
	}

	private val showTimestampPill = LogFilterPill(
		value = Storage.logShowTimestampInfo ?: false,
		label = "Timestamps",
		title = "Show date/time on each line",
	).apply {
		onChange = { value ->
			Storage.logShowTimestampInfo = value
			if (value) {
				this@LogView.lines.addCssClass(showTimestampClassname)
			} else {
				this@LogView.lines.removeCssClass(showTimestampClassname)
			}
		}
	}

	private val fontSizeControl = LogFontSizeControl()

	private val lines = Table()
	private val scroller = Div(classes = setOf("log-scroller"))
	private val controlsElem = Div(classes = setOf("controls"))
	private val controlsSpacer = Span(classes = setOf("controls-spacer"))
	private val controlsTrail = Span(classes = setOf("controls-trail"))

	private var nextLineNum = 1
	private var explainedRest = false
	private var scrollBottomFrame: Int? = null

	/** Add a pill at the start of the controls row, eg Follow on the Stream tab. */
	fun addLeadingControl(control: Component) {
		controlsElem.addBefore(control, wrapPill)
	}

	/** Add an extra pill on the controls row (before the spacer), eg Failures. */
	fun addControl(control: Component) {
		controlsElem.addBefore(control, controlsSpacer)
	}

	/** Add a trailing control on the right of the controls row, eg websocket status or array job selector. */
	fun addTrailingControl(control: Component) {
		controlsTrail.add(control)
	}

	init {

		// the natural state (which comes from the CSS) is wrapping
		// so if we're starting with norwap, we need to change the css here
		if (!wrapPill.value) {
			lines.addCssClass(nowrapClassname)
		}
		if (showTimestampPill.value) {
			lines.addCssClass(showTimestampClassname)
		}
		if (showDebugPill.value) {
			lines.addCssClass(showDebugClassname)
		}

		// layout the elements
		controlsElem.apply {
			add(this@LogView.fontSizeControl)
			add(this@LogView.wrapPill)
			add(this@LogView.showTimestampPill)
			add(this@LogView.showDebugPill)
			add(this@LogView.controlsSpacer)
			add(this@LogView.controlsTrail)
		}
		add(controlsElem)
		add(scroller)
		scroller.add(lines)

		// bubble up the scroll event
		scroller.onEvent {
			scroll = e@{

				val elem = scroller.getHTMLElement() ?: return@e
				val maxScrollTop = (elem.scrollHeight - elem.clientHeight).toDouble()
				val scrollTop = elem.scrollTop

				onScroll?.invoke(scrollTop, maxScrollTop)
			}
		}
	}

	fun setLog(log: String?) {
		lines.removeAll()
		nextLineNum = 1
		explainedRest = false
		when (log) {
			null -> setPlaceholder("This log is not available")
			"" -> setPlaceholder("The log exists, but is empty")
			else -> addMsg(log)
		}
	}

	private fun setPlaceholder(msg: String?) {
		content =
			if (msg != null) {
				// TODO: empty style?
				"($msg)"
			} else {
				null
			}
	}

	fun addMsg(msg: String) {
		batch {
			setPlaceholder(null)

			val lines = msg.collapseProgress().lineSequence().iterator()

			// show the first few lines in pretty formatting
			for (i in 0 until maxNumFormattedLines) {

				val text = lines
					.takeIf { it.hasNext() }
					?.next()
					?: break

				val line = LineElem(nextLineNum++)
				line.contentElem.addParsedLogLine(text)
				this.lines.add(line)
			}

			// for the rest, add a single "line" with the rest of the msg
			lines.asSequence().joinToString("\n")
				.takeIf { it.isNotEmpty() }
				?.let { addRest(it) }
		}
	}

	// NOTE: if you're calling this a lot, you probably want to do it in a batch {}
	fun addLine(block: (Container) -> Unit) {
		setPlaceholder(null)
		val line = LineElem(nextLineNum++)
		block(line.contentElem)
		lines.add(line)
	}

	fun addRest(text: String) {

		// show the explanation for the formatting changes, if needed
		if (!explainedRest) {
			val explanationLine = LineElem(null)
			explanationLine.contentElem.content =
				"(To save resources, only the first $maxNumFormattedLines lines of the log display with formatting.)"
			this.lines.add(explanationLine)
			explainedRest = true
		}

		val line = LineElem(nextLineNum++)
		line.contentElem.addAnsiContent(text, false)
		this.lines.add(line)
	}

	fun scrollToBottom() {
		val elem = scroller.getHTMLElement() ?: return
		fun apply() {
			val max = (elem.scrollHeight - elem.clientHeight).toDouble()
			elem.scrollTop = maxOf(0.0, max)
		}
		// Scroll immediately so streaming feels responsive; one rAF re-apply after layout (KVision / DOM).
		apply()
		if (scrollBottomFrame != null) {
			return
		}
		scrollBottomFrame = window.requestAnimationFrame {
			scrollBottomFrame = null
			apply()
		}
	}
}


/** Load a log when this tab is activated, at most once until the tab content is rebuilt. */
fun LazyTabPanel.LazyTab.loadLogOnActivate(load: suspend () -> String) {
	var loaded = false
	var inFlight = false
	onActivate = {
		if (!loaded && !inFlight) {
			inFlight = true
			AppScope.launch {
				try {
					LogView.loadInto(elem) { load() }
					loaded = true
				} finally {
					inFlight = false
				}
			}
		}
	}
}

/** Per-item log tab, aligned to the right of nested tab bars (Tilts / Alignment / … / Logs). */
fun LazyTabPanel.addLogTab(title: String, load: suspend () -> String): LazyTabPanel.LazyTab =
	addTab(title, "far fa-file-alt", alignRight = true) { lazyTab ->
		lazyTab.elem.addCssClass("log-tab-body")
		lazyTab.loadLogOnActivate(load)
	}


fun Container.addParsedLogLine(text: String) {

	val progressInfo = NativeProgressInfo.from(text)
	if (progressInfo != null) {
		val lineInfo = LineInfo.parse(text)
		if (lineInfo != null) {
			span(classes = setOf("timestamp")) {
				addAnsiContent(lineInfo.timestamp)
				textNode(" ")
			}
			span {
				addAnsiContent(lineInfo.prefix)
				textNode(" ")
			}
			span(classes = setOf("debug")) {
				addAnsiContent(lineInfo.debug)
				textNode(" ")
			}
		}
		add(LogProgressBar(progressInfo))
		return
	}

	// parse the line into columns
	val lineInfo = LineInfo.parse(text)
	if (lineInfo != null) {

		// show the line as columns
		span(classes = setOf("timestamp")) {
			addAnsiContent(lineInfo.timestamp)
			textNode(" ")
		}
		span {
			addAnsiContent(lineInfo.prefix)
			textNode(" ")
		}
		span(classes = setOf("debug")) {
			addAnsiContent(lineInfo.debug)
			textNode(" ")
		}
		span {
			addAnsiContent(lineInfo.suffix)
		}

	} else {

		// show the line without columns
		addAnsiContent(text)
	}
}


data class LineInfo(
	val timestamp: String,
	val prefix: String,
	val debug: String,
	val suffix: String
) {

	companion object {

		fun parse(line: String): LineInfo? {

			// lines look like: eg,
			// `2023-10-11 10:40:42 [INFO] pyp/inout/utils/core.py:17 | Retrieving TS_01.rawtlt`
			// `2023-10-11 10:40:42 [INFO] pyp/inout/utils/core.py:17 | Retrieving TS_01.order`
			// `2023-10-11 10:40:42 [INFO] pyp_main.py:57 | Loading results took: 00h 00m 00s`
			// but there are invisible ANSI character codes in there too

			val preBracket = line
				.indexOfFirst { it == '[' }
				.takeIf { it >= 0 }
				?: return null
			val posBracket = line
				.indexOfFirst { it == ']' }
				.takeIf { it >= 0 }
				?: return null
			val posPipe = line
				.indexOfFirst { it == '|' }
				.takeIf { it > posBracket }
				?: return null

			return LineInfo(
				timestamp = line.substring(0 .. preBracket - 1).trimEnd(),
				prefix = line.substring(preBracket - 1 until posBracket + 1).trimStart(),
				debug = line.substring(posBracket + 1 until posPipe + 1).trimStart(),
				suffix = line.substring(posPipe + 1).trimStart()
			)
		}
	}
}
