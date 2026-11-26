package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.copyTextToClipboard
import io.kvision.core.Component
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.html.*
import io.kvision.html.div
import io.kvision.modal.Modal
import io.kvision.toast.Toast
import js.IntersectionObserver
import js.ResizeObserver
import js.ansicolor.addAnsiContent
import js.ansicolor.appendAnsiContent
import js.getHTMLElement
import kotlinext.js.jsObject
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.delay
import org.w3c.dom.DOMRect
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.Node
import org.w3c.dom.events.Event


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
class LogView(
	/**
	 * Whether the levels this log turned out to have survive [clearLog].
	 *
	 * A view that is emptied and refilled for one log has to keep them: the streamer empties its view
	 * for every array element the reader steps to, and again when a finished element's output file
	 * replaces the stream it was showing. Learning the levels over again each time takes the level
	 * filter out of the controls row and puts it back a moment later, which reflows a row that wraps -
	 * so the arrows being pressed to step through the array moved out from under them.
	 *
	 * The cost is that the levels then accumulate over the elements of one array job, so an element
	 * with nothing but ordinary output can be offered a level that reveals none of it. Worth paying:
	 * the elements of an array job run the same code at the same verbosity, so what one of them has to
	 * say the rest of them do too.
	 *
	 * A view reused for the logs of different jobs has to relearn them, since a level with no records
	 * behind it is a menu entry that does nothing.
	 */
	private val keepLevelsWhenCleared: Boolean = false,
) : Div(classes = setOf("log-view")) {

	companion object {

		/**
		 * How much of a log is given the full treatment - columns, colours, a line number of its own -
		 * before anyone has looked at it.
		 *
		 * Not a limit on how much of a log can be formatted. The lines past it are lumped into blocks
		 * that format themselves when they are scrolled to (see [RestBlock]), so all this decides is
		 * how much is ready in advance, which is why it can stay near what it always was: the reader
		 * is a few screens into a log before it makes any difference to them at all.
		 *
		 * Worth keeping close, too, because the streamed view charges for it more than once. A finished
		 * log is one render of however many lines this allows, but a stream replays its history in
		 * chunks, and KVision renders the whole page for each of them - so the formatted lines on the
		 * page are diffed again per chunk, and a long log has hundreds of chunks. Raising this much
		 * further wants those chunks coalesced first.
		 */
		const val maxNumFormattedLines = 2000

		/**
		 * Lines per lumped block, ie how much of a log is formatted at a time by scrolling to it.
		 *
		 * Small enough that a reader who stops for a moment is not waiting on lines they cannot see,
		 * and that a log is never held as fewer rows than the strip and the line numbers can say
		 * anything useful about. The rows themselves are nearly free: even a log of a million lines is
		 * a few thousand of them.
		 */
		private const val restBlockLines = 200

		/**
		 * A ceiling on the lines scrolling can format, since nothing gives those elements back.
		 *
		 * Reading a long log formats it as it goes, and without a ceiling reading all of one would end
		 * up with the whole thing formatted, which is the state the cutoff exists to avoid. Past this
		 * the blocks stay as they are, which is what the log looked like before any of this existed.
		 */
		private const val maxNumRestLinesFormatted = 20_000

		/** How far outside the scroller a block starts formatting, so it is ready when it arrives. */
		private const val restFormatMarginPx = 400

		/** Ties an element the observer reports back to the block that owns it. */
		private const val restBlockAttr = "data-log-block"

		/**
		 * What an element reads as when the log is copied, for one that is drawn rather than written -
		 * a progress bar has no characters of its own to copy.
		 */
		const val copyTextAttr = "data-log-copy-text"

		private const val nowrapClassname = "nowrap"
		private const val showPathClassname = "show-path-to-source"
		private const val showDebugLinesClassname = "show-debug-lines"
		private const val showTraceLinesClassname = "show-trace-lines"
		private const val showTimestampClassname = "show-timestamp-info"
		private const val hasProblemStripClassname = "has-problem-strip"

		/** A one-line problem still has to be visible and clickable, however tall the log is. */
		private const val minTickHeightPx = 3.0

		/** Ticks closer together than this read as one smudge anyway, so they merge into one. */
		private const val tickMergeGapPx = 2.0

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

		var severity: LogSeverity = LogSeverity.Normal
			private set

		/** The level whose rows this one is hidden and shown with, or Other for a row no level hides. */
		var recordLevel: LogRecordLevel = LogRecordLevel.Other
			private set

		/**
		 * How many log lines this row stands for. Zero for a note that is not part of the log, so a tail
		 * trim can tell the two apart without a side table.
		 */
		var logLineWeight: Int = 0

		init {
			td {
				lineNum?.let { content = it.toString() }
			}
			add(contentElem)
		}

		/**
		 * Called after the content is rendered, since classifying a raw line is a side effect of
		 * parsing it into columns.
		 */
		fun setSeverity(severity: LogSeverity) {
			this.severity = severity
			when (severity) {
				LogSeverity.Error -> addCssClass("log-line-error")
				LogSeverity.Warning -> addCssClass("log-line-warning")
				LogSeverity.Normal -> Unit
			}
		}

		/**
		 * Tag a DEBUG or TRACE record so the level filter can hide it.
		 *
		 * Problems stay visible even when they were logged at DEBUG or TRACE, so this is a no-op
		 * unless the line is ordinary output.
		 */
		fun setRecordLevel(level: LogRecordLevel) {
			if (severity != LogSeverity.Normal) {
				return
			}
			recordLevel = level
			when (level) {
				LogRecordLevel.Debug -> addCssClass("log-line-debug")
				LogRecordLevel.Trace -> addCssClass("log-line-trace")
				LogRecordLevel.Other -> Unit
			}
		}
	}


	private val wrapPill = LogFilterPill(
		value = Storage.logWrapLines ?: true,
		label = "Wrap",
		title = "Wrap long lines",
	).apply {
		onChange = { value ->
			Storage.logWrapLines = value
			this@LogView.setWrap(value)
		}
	}

	private val timestampsOption = LogDetailsControl.Option(
		label = "Timestamps",
		value = Storage.logShowTimestampInfo ?: false,
	) { value ->
		Storage.logShowTimestampInfo = value
		applyLineDetail(showTimestampClassname, value)
		refreshRestBlocks()
	}

	private val pathOption = LogDetailsControl.Option(
		label = "Path to source",
		value = Storage.logShowPathToSource ?: false,
	) { value ->
		Storage.logShowPathToSource = value
		applyLineDetail(showPathClassname, value)
		refreshRestBlocks()
	}

	/** Per-line columns, behind one control. */
	private val detailsControl = LogDetailsControl(listOf(
		timestampsOption,
		pathOption,
	))

	/**
	 * How chatty the log is: ordinary output, or DEBUG or TRACE as well.
	 *
	 * The stored value is what the reader asked for, not what is on screen: a log with no DEBUG records
	 * to show must not turn a standing request for them into a request for INFO the next time a log
	 * that has them is opened. So only [LogLevelControl.onPick] writes it back.
	 */
	private val levelControl = LogLevelControl(
		preference = Storage.logLevelFilter ?: LogLevelFilter.default,
	).apply {
		onPick = { level ->
			Storage.logLevelFilter = level
		}
		onChange = { level ->
			this@LogView.applyLevelFilter(level)
		}
	}

	/**
	 * A counter and its own pair of arrows for one severity.
	 *
	 * Errors and warnings are counted and walked separately, because they are looked for separately:
	 * the two errors in a log of three hundred warnings should be two arrow presses away, not three
	 * hundred, and a warning must never be reported in the error count.
	 *
	 * Each keeps its own place, so stepping through the errors and then clicking a warning on the
	 * overview strip does not lose where the errors had got to.
	 */
	private inner class ProblemNav(
		private val singular: String,
		private val plural: String,
		severityClassname: String,
	) {

		/** Only the problems of this severity, in display order, so the arrows skip the rest. */
		private val problems = ArrayList<Problem>()
		private var cursor = -1

		private val labelElem = Span(classes = setOf("log-problems-label"))

		private val prevButton = Button(
			"",
			classes = setOf("log-problem-nav-btn", "btn-primary-chip"),
		).apply {
			title = "Jump to the previous $singular"
			span(classes = setOf("fas", "fa-chevron-up")) {}
			onClick {
				step(-1)
			}
		}

		private val nextButton = Button(
			"",
			classes = setOf("log-problem-nav-btn", "btn-primary-chip"),
		).apply {
			title = "Jump to the next $singular"
			span(classes = setOf("fas", "fa-chevron-down")) {}
			onClick {
				step(1)
			}
		}

		val elem = Span(classes = setOf("log-problem-nav", severityClassname)).apply {
			add(this@ProblemNav.labelElem)
			add(this@ProblemNav.prevButton)
			add(this@ProblemNav.nextButton)
		}

		fun clear() {
			problems.clear()
			cursor = -1
		}

		/** Replaces the list, keeping the cursor when the problem it was on is still there. */
		fun retain(kept: List<Problem>) {
			val current = problems.getOrNull(cursor)
			problems.clear()
			problems.addAll(kept)
			cursor = current?.let { problems.indexOf(it) }?.takeIf { it >= 0 } ?: -1
		}

		fun add(problem: Problem) {
			problems.add(problem)
		}

		/** A count of zero is just noise, so this counter hides itself until it has something to say. */
		fun update() {
			elem.visible = problems.isNotEmpty()
			updateLabel()
		}

		/**
		 * How many there are and which one the arrows are on, as one label reading `3/12 errors`.
		 *
		 * The position is left off until there is a selection, so it starts as plain `12 errors`
		 * rather than claiming to be sitting on one.
		 */
		private fun updateLabel() {
			val total = problems.size
			val noun = if (total == 1) singular else plural
			labelElem.content =
				if (cursor >= 0 && cursor < total) {
					"${cursor + 1}/$total $noun"
				} else {
					"$total $noun"
				}
		}

		private fun step(delta: Int) {
			if (problems.isEmpty()) {
				return
			}
			go((cursor + delta).let {
				// wrap, so walking off either end continues rather than sticking
				(it % problems.size + problems.size) % problems.size
			})
		}

		/** Put the arrows on [problem], eg because its tick on the overview strip was clicked. */
		fun select(problem: Problem) {
			val index = problems
				.indexOf(problem)
				.takeIf { it >= 0 }
				?: return
			go(index)
		}

		private fun go(index: Int) {
			cursor = index
			updateLabel()
			// the first line, since that's where the problem is explained; the rest is detail below it
			scrollToLine(problems[index].firstLine)
		}
	}

	/**
	 * Puts the log on the clipboard, as text.
	 *
	 * What is copied is what is shown, see [shownText]. Selecting the log by hand would get there too,
	 * but only by dragging from one end of it to the other, and with the line numbers mixed in.
	 */
	private val copyButton = Button(
		"",
		icon = "fas fa-copy",
		classes = setOf("log-copy-btn", "btn-primary-chip"),
	).apply {
		title = "Copy the log to the clipboard, as shown"
		onClick {
			this@LogView.copyToClipboard()
		}
	}

	private val errorNav = ProblemNav("error", "errors", "log-problem-nav-error")
	private val warningNav = ProblemNav("warning", "warnings", "log-problem-nav-warning")

	private val problemsElem = Span(classes = setOf("log-problems")).apply {
		add(this@LogView.errorNav.elem)
		add(this@LogView.warningNav.elem)
	}

	/**
	 * Overview strip beside the scroller, like an editor minimap: a tick per error or warning at its
	 * relative position in the log, so problems buried in a long log are visible without scrolling.
	 */
	private val problemStrip = Div(classes = setOf("log-problem-strip"))

	private val fontSizeControl = LogFontSizeControl()

	private val lines = Table()
	private val scroller = Div(classes = setOf("log-scroller"))
	private val controlsElem = Div(classes = setOf("controls"))
	private val controlsSpacer = Span(classes = setOf("controls-spacer"))
	private val controlsTrail = Span(classes = setOf("controls-trail"))

	/**
	 * The display-only classes currently on the lines table, ie which columns, rows and wrapping are
	 * shown. Kept here because they are applied to the element directly; see [applyLineDetail].
	 */
	private val lineDetailClasses = HashSet<String>()

	/** Which of the display-only columns a block's text was written with. */
	private data class Columns(val timestamps: Boolean, val path: Boolean)

	private fun columns() = Columns(timestampsOption.value, pathOption.value)

	/**
	 * A run of ordinary lines past [maxNumFormattedLines], held as the text of a single row rather
	 * than as a row of columns per line. Spending four elements on [restBlockLines] lines instead of
	 * a dozen each is what the cutoff is for.
	 *
	 * A block formats itself once it has been scrolled to, so the part of a log that
	 * is actually being read looks like the rest of the app's logs, however far into the log it is,
	 * while the part that never gets looked at costs what it always did. Formatting is only a
	 * presentation of text that is on the screen either way: nothing appears, disappears or moves when
	 * it happens, and unlike a windowed list the browser's own find and copy see the whole log
	 * throughout.
	 *
	 * The lines are kept in both forms because each answers a different question: [plain] is what the
	 * block reads as before it is formatted, where a column that is turned off has to be left out of
	 * the text (there being no element to hide), and [lines] still carries pyp's ANSI codes, which are
	 * the colours the block is drawn in once it is.
	 */
	private inner class RestBlock(
		/** Which block this is, so the observer's reports can be traced back to it. */
		private var index: Int,
		private val row: LineElem,
		private val lines: List<String>,
		private val plain: List<String>,
	) {

		/** Whether the lines are drawn as columns, rather than as the text they were lumped into. */
		private var formatted = false

		/** The element the block is watched on, since a remount replaces it with another. */
		private var watched: HTMLElement? = null

		/**
		 * The columns the text on the element carries.
		 *
		 * Starts as the ones the row was built with, which is also what a remount renders again from
		 * the widget, so that the text is only ever written when it would actually change.
		 */
		private val builtWith = columns()
		private var writtenWith: Columns? = builtWith

		/** Whether this block is still waiting to be formatted, ie is worth watching. */
		val waiting: Boolean
			get() = !formatted

		fun isRow(other: LineElem): Boolean =
			row === other

		/** Drops the watch and the formatted-line charge. The row itself is removed by the caller. */
		fun discard() {
			watched?.let { restObserver?.unobserve(it) }
			watched = null
			if (formatted) {
				formatted = false
				numRestLinesFormatted -= lines.size
			}
		}

		fun reindex(index: Int) {
			this.index = index
			watched?.setAttribute(restBlockAttr, index.toString())
		}

		/** The lumped text, carrying the columns the display options ask for. */
		fun text(): String =
			if (timestampsOption.value && pathOption.value) {
				// Exactly as it arrived. Lines that are not log records - a subprocess's output, the
				// frames of a traceback - are then never reformatted by being taken apart and put back
				// together, since there is nothing to leave out of them.
				plain.joinToString("\n")
			} else {
				plain.joinToString("\n") { columnsOf(it) }
			}

		private fun columnsOf(line: String): String {
			val info = LineInfo.parse(line)
				?: return line
			return buildString {
				if (timestampsOption.value) {
					append(info.timestamp)
					append(' ')
				}
				append(info.prefix)
				append(' ')
				if (pathOption.value) {
					append(info.debug)
					append(' ')
				}
				append(info.suffix)
			}
		}

		/** Called whenever KVision has built the row, ie on the first render and on every remount. */
		fun onInsert() {
			// The row is built from the widget again, so the formatting on the element is gone, along
			// with the elements it was charged for, and the text is the one the widget carries.
			if (formatted) {
				formatted = false
				numRestLinesFormatted -= lines.size
			}
			writtenWith = builtWith
			scheduleRestRefresh()
		}

		/** Writes the text the display options ask for, unless the block is formatted. */
		fun applyColumns() {
			if (formatted) {
				// from here on the options reach these lines through the CSS, like any formatted line
				return
			}
			val wanted = columns()
			if (writtenWith == wanted) {
				return
			}
			val elem = row.contentElem.getHTMLElement()
				?: return
			elem.textContent = text()
			writtenWith = wanted
		}

		fun watch(observer: IntersectionObserver) {
			val elem = row.getHTMLElement()
				?: return
			if (watched === elem) {
				return
			}
			watched?.let { observer.unobserve(it) }
			elem.setAttribute(restBlockAttr, index.toString())
			observer.observe(elem)
			watched = elem
		}

		/** Forget the element this block was watched on, eg because the observer was dropped. */
		fun forgetWatch() {
			watched = null
		}

		fun inView(visible: Boolean) {
			if (!visible) {
				return
			}
			formatNow()
		}

		/**
		 * Formats this block when its row overlaps the scroller.
		 *
		 * Used when the view is jumped to the bottom. The tail of a long log is plain text until then,
		 * and Follow lands on it, so the INFO there would otherwise sit black until a later pass
		 * replaced it with the coloured word.
		 */
		fun formatIfOnScreen(top: Double, bottom: Double) {
			if (!waiting) {
				return
			}
			val elem = row.getHTMLElement() ?: return
			val rect = elem.getBoundingClientRect()
			if (rect.bottom > top && rect.top < bottom) {
				formatNow()
			}
		}

		private fun formatNow() {
			if (formatted) {
				return
			}
			// Past the budget the block stays as it is, so a log which has spent it is not still
			// doing this on every scroll.
			if (numRestLinesFormatted + lines.size > maxNumRestLinesFormatted) {
				return
			}
			format()
		}

		/**
		 * Draws the block's lines as columns, in place.
		 *
		 * They stay in the one row they were lumped into rather than becoming rows of their own: the
		 * cell breaks them on the newlines between them either way, and splicing rows into the middle
		 * of the table would have KVision diff every row after them. So a formatted block gets the
		 * columns, the colours and the display options, and keeps the one line number of the block -
		 * the line numbers being the one part of the full treatment that needs a row.
		 *
		 * Plain DOM for the reason given on [applyLineDetail], and here also because this runs while
		 * the reader is scrolling.
		 */
		private fun format() {
			val elem = row.contentElem.getHTMLElement()
				?: return
			val content = document.createDocumentFragment()
			for ((i, text) in lines.withIndex()) {
				if (i > 0) {
					content.appendChild(document.createTextNode("\n"))
				}
				content.appendParsedLogLine(text)
			}
			elem.textContent = ""
			elem.appendChild(content)
			formatted = true
			numRestLinesFormatted += lines.size
			// nothing more to wait for, and the row's height may have changed by a hair
			watched?.let { restObserver?.unobserve(it) }
			watched = null
			scheduleProblemStripRebuild()
		}
	}

	/** The lumped blocks, in display order, which is also the order [restBlockAttr] indexes them in. */
	private val restBlocks = ArrayList<RestBlock>()

	/** How many lumped lines scrolling has formatted so far, against [maxNumRestLinesFormatted]. */
	private var numRestLinesFormatted = 0

	/** Log lines currently held, counting every line inside a lumped block. */
	private var heldLines = 0

	/** Shown above a running bundle once older lines have been dropped. */
	private var tailNotice: LineElem? = null

	/** The bar a later tick of the same run should move, and the row it lives on. */
	private var activeProgress: LogProgressBar? = null
	private var activeProgressRow: LineElem? = null

	private var restObserver: IntersectionObserver? = null
	private var restObserverRoot: HTMLElement? = null
	private var restRefreshFrame: Int? = null

	private var nextLineNum = 1
	private var explainedRest = false
	private var scrollBottomFrame: Int? = null
	private var problemStripFrame: Int? = null
	private var stripResizeObserver: ResizeObserver? = null
	private var observedScrollerElem: HTMLElement? = null
	private var observedLinesElem: HTMLElement? = null
	private var lastStripSignature: List<Double>? = null

	/** Null until the strip has been shown or hidden once, so the first answer is never assumed. */
	private var problemStripShown: Boolean? = null

	/** Spans a multi-line error, eg a traceback, across the lines that describe it. */
	private var blockSeverity = LogBlockSeverity()

	/** Spans a multi-line record, eg a table logged at DEBUG, across the lines that make it up. */
	private var blockRecordLevel = LogBlockRecordLevel()

	/**
	 * One error or warning, however many lines describe it: a traceback is one problem however many
	 * frames it has.
	 *
	 * The span is kept, not just the start, so the overview strip can draw a multi-line error as one
	 * continuous mark covering the lines it occupies rather than a dot at its first line.
	 */
	private class Problem(val severity: LogSeverity, val firstLine: LineElem) {
		var lastLine: LineElem = firstLine
	}

	/**
	 * Every problem of either severity, in display order, for the overview strip.
	 *
	 * The strip draws the log as a whole, so it needs them interleaved; the counters and arrows work
	 * from the per-severity lists in [ProblemNav] instead.
	 */
	private val problems = ArrayList<Problem>()

	/** Bumped whenever a problem is added or an existing one grows, to invalidate [lastStripSignature]. */
	private var problemSpansVersion = 0

	/**
	 * Counts and indexes one *problem*, not one line.
	 *
	 * A traceback is a single error however many frames it has, so the lines below the one that starts
	 * it widen its span rather than counting again. [continuesProblem] comes from the classifier,
	 * rather than from testing whether the line above happened to be an error too, so that two errors
	 * logged back to back still count as two.
	 */
	private fun trackProblem(line: LineElem, continuesProblem: Boolean) {

		if (line.severity == LogSeverity.Normal) {
			return
		}

		// Part of the problem above rather than a new one, so extend that one's span instead of
		// counting it again. Checked against the last problem rather than the previous line, because
		// the lines between two chained tracebacks are blank and a blank line is not a problem.
		val open = problems.lastOrNull()
		if (continuesProblem && open != null && open.severity == line.severity) {
			open.lastLine = line
			problemSpansVersion += 1
			scheduleProblemStripRebuild()
			return
		}

		val problem = Problem(line.severity, line)
		problems.add(problem)
		navFor(line.severity)?.add(problem)
		problemSpansVersion += 1
		updateProblemControls()
	}

	private fun navFor(severity: LogSeverity): ProblemNav? =
		when (severity) {
			LogSeverity.Error -> errorNav
			LogSeverity.Warning -> warningNav
			LogSeverity.Normal -> null
		}

	private fun updateProblemControls() {

		// with both counters empty there is nothing to space out, so the group goes away too
		problemsElem.visible = problems.isNotEmpty()

		errorNav.update()
		warningNav.update()
		scheduleProblemStripRebuild()
	}

	/**
	 * Tick positions come from measured geometry, so they can only be computed once the browser has
	 * laid out the new lines. Coalescing into one frame also keeps a streaming log from rebuilding
	 * the strip once per arriving line.
	 */
	private fun scheduleProblemStripRebuild() {
		if (problemStripFrame != null) {
			return
		}
		problemStripFrame = window.requestAnimationFrame {
			problemStripFrame = null
			rebuildProblemStrip()
		}
	}

	private fun rebuildProblemStrip() {

		if (problems.isEmpty()) {
			showProblemStrip(false)
			problemStrip.getHTMLElement()?.innerHTML = ""
			lastStripSignature = null
			return
		}

		val viewElem = getHTMLElement() ?: return
		val scrollerElem = scroller.getHTMLElement() ?: return
		val linesElem = lines.getHTMLElement() ?: return
		val stripElem = problemStrip.getHTMLElement() ?: return

		// Before the geometry is read, not after: a view that has no layout yet cannot be measured,
		// and this watch is the only thing that will come back to it once it does.
		ensureStripResizeWatch(scrollerElem, linesElem)

		// all the reads happen before any of the writes below, since interleaving them would force
		// a re-layout per tick
		val viewRect = viewElem.getBoundingClientRect()
		val scrollerRect = scrollerElem.getBoundingClientRect()
		val linesRect = linesElem.getBoundingClientRect()

		// Laid out at zero height, so there is nothing to map the ticks onto - the log arrived while
		// its tab or its pane was hidden. Leave the strip alone and wait for the resize watch.
		if (linesRect.height <= 0.0 || scrollerRect.height <= 0.0) {
			return
		}

		// Measuring every problem is the expensive part, so skip it when nothing that moves the ticks
		// has changed. Reserving the gutter resizes the scroller, which trips the resize watch below,
		// so without this the strip would rebuild itself a second time on every change.
		val signature = listOf(problemSpansVersion.toDouble(), linesRect.height, scrollerRect.height)
		if (signature == lastStripSignature) {
			return
		}
		lastStripSignature = signature

		val ticks = problemTicks(linesRect, scrollerRect.height)

		showProblemStrip(true)

		/*
		Built as plain DOM rather than as widgets, and for the same reason the filter classes are (see
		[applyLineDetail]): every widget added, and every style set on one, rebuilds and diffs the
		virtual DOM of the whole page, so a strip of two hundred ticks over a long log was two hundred
		of those. This runs on every resize and after every chunk of a log arrives, as well as on the
		filter changes that move the ticks.
		*/
		stripElem.innerHTML = ""

		// the strip is an overlay rather than a flex sibling, since the elements around the scroller
		// are load-bearing for scrolling in modals (see the note on this class)
		stripElem.style.top = "${scrollerRect.top - viewRect.top}px"
		stripElem.style.height = "${scrollerRect.height}px"

		for (tick in ticks) {
			stripElem.appendChild(problemTickElem(tick))
		}
	}

	/**
	 * Whether the strip is up at all, which is the one part of it KVision still owns: it answers
	 * whether this log has any problems, so it changes once per log rather than per rebuild, and the
	 * gutter it reserves is on the widget's own class set where a remount will restore it.
	 */
	private fun showProblemStrip(show: Boolean) {
		if (problemStripShown == show) {
			return
		}
		problemStripShown = show
		problemStrip.visible = show
		if (show) {
			addCssClass(hasProblemStripClassname)
		} else {
			removeCssClass(hasProblemStripClassname)
		}
	}

	/** A tick's placement on the strip, in strip pixels, and the problem it jumps to when clicked. */
	private class Tick(
		var top: Double,
		var bottom: Double,
		var severity: LogSeverity,
		val problemIndex: Int,
	) {
		var numProblems = 1
	}

	/**
	 * Maps each problem's span onto the strip, so a multi-line error draws as one continuous mark the
	 * height of the lines it covers rather than a dot at its first line. This is why the strip reads
	 * like a minimap: a long traceback looks long.
	 *
	 * Ticks too close together to tell apart are merged, since a log can carry thousands of problems
	 * and overlapping marks would be neither distinguishable nor separately clickable. A merged tick
	 * shows as an error if any of the problems in it is one, those being the ones worth finding, and
	 * jumps to the first, so clicking the top of a cluster then pressing next walks through it.
	 */
	private fun problemTicks(linesRect: DOMRect, stripHeight: Double): List<Tick> {

		val ticks = ArrayList<Tick>()

		for ((index, problem) in problems.withIndex()) {

			val firstElem = problem.firstLine.getHTMLElement() ?: continue
			val lastElem = problem.lastLine.getHTMLElement() ?: firstElem

			val startPx = firstElem.getBoundingClientRect().top - linesRect.top
			val endPx = lastElem.getBoundingClientRect().bottom - linesRect.top
			val top = startPx/linesRect.height*stripHeight
			val bottom = endPx/linesRect.height*stripHeight

			val prev = ticks.lastOrNull()
			if (prev != null && top <= prev.bottom + tickMergeGapPx) {
				prev.bottom = maxOf(prev.bottom, bottom)
				prev.numProblems += 1
				if (problem.severity == LogSeverity.Error) {
					prev.severity = LogSeverity.Error
				}
			} else {
				ticks.add(Tick(top, bottom, problem.severity, index))
			}
		}

		return ticks
	}

	private fun problemTickElem(tick: Tick): HTMLElement {

		val isError = tick.severity == LogSeverity.Error
		val severityClassname =
			if (isError) {
				"log-problem-tick-error"
			} else {
				"log-problem-tick-warning"
			}

		val elem = document.createElement("div") as HTMLElement
		elem.className = "log-problem-tick $severityClassname"
		elem.style.top = "${tick.top}px"
		elem.style.height = "${maxOf(tick.bottom - tick.top, minTickHeightPx)}px"
		elem.title =
			if (tick.numProblems > 1) {
				"${tick.numProblems} problems"
			} else if (isError) {
				"Error"
			} else {
				"Warning"
			}
		elem.addEventListener("click", { _: Event ->
			// so the label and the arrows both continue from where the click landed, rather than from
			// wherever the cursor happened to be
			goToProblem(tick.problemIndex)
		})
		return elem
	}

	/**
	 * Rebuild the strip whenever layout moves under it.
	 *
	 * The elements are re-observed when they change identity, rather than watched once: moving a log
	 * between the dock's panes detaches its DOM and KVision builds it again, which would otherwise
	 * leave this watching nodes that are no longer on the page.
	 */
	private fun ensureStripResizeWatch(scrollerElem: HTMLElement, linesElem: HTMLElement) {

		if (observedScrollerElem === scrollerElem && observedLinesElem === linesElem) {
			return
		}

		val observer = stripResizeObserver
			?: ResizeObserver { scheduleProblemStripRebuild() }
				.also { stripResizeObserver = it }

		observedScrollerElem?.let { observer.unobserve(it) }
		observedLinesElem?.let { observer.unobserve(it) }

		// The scroller is watched because the strip is aligned to its box in JS, so window and dock
		// resizes have to be picked up, and because going from hidden to shown is a resize from zero.
		// The lines are watched because tick positions are fractions of the content height, and it is
		// the only reliable signal for the toggles and the font size stepper: those change the height
		// whenever KVision gets around to applying the class, which is not necessarily before the
		// frame this rebuild was scheduled for.
		observer.observe(scrollerElem)
		observer.observe(linesElem)
		observedScrollerElem = scrollerElem
		observedLinesElem = linesElem
	}

	/**
	 * Hands a problem picked on the overview strip to the counter that owns it.
	 *
	 * Routed by the problem's own severity rather than the tick's: a merged tick shows as an error
	 * when any problem in it is one, but the problem it jumps to may still be a warning.
	 */
	private fun goToProblem(index: Int) {
		val problem = problems
			.getOrNull(index)
			?: return
		navFor(problem.severity)?.select(problem)
	}

	private fun scrollToLine(line: LineElem) {

		val scrollerElem = scroller.getHTMLElement() ?: return
		val lineElem = line.getHTMLElement() ?: return

		// offsetTop would need both elements to share an offsetParent, which is not guaranteed here
		val lineRect = lineElem.getBoundingClientRect()
		val scrollerRect = scrollerElem.getBoundingClientRect()
		val centering = (scrollerRect.height - lineRect.height) / 2
		val target = scrollerElem.scrollTop + (lineRect.top - scrollerRect.top) - centering
		val maxScrollTop = (scrollerElem.scrollHeight - scrollerElem.clientHeight).toDouble()

		scrollerElem.scrollTop = target.coerceIn(0.0, maxOf(0.0, maxScrollTop))
	}

	/**
	 * Shows or hides one of the per-line detail columns, the DEBUG/TRACE rows, or wrapping.
	 *
	 * Display only: the columns and rows are always rendered and a class on the table decides whether
	 * they are seen, so nothing has to be re-parsed. Revealing either reflows the lines and so moves
	 * every problem, which is what the strip rebuild is for.
	 *
	 * The class goes straight onto the element rather than through KVision, and so is held here rather
	 * than in the widget's own class set. `addCssClass` would rebuild and diff the virtual DOM of the
	 * entire page, and a log of tens of thousands of lines is most of that page: switching level took
	 * long enough to feel like the filter itself was slow, when the filtering is one class and a
	 * reflow. Snabbdom only removes classes it put there, so a class it has never seen survives every
	 * later render; [reapplyLineDetail] covers the one case that doesn't, a remount building the
	 * element again from the widget.
	 */
	private fun applyLineDetail(classname: String, show: Boolean) {
		if (show) {
			lineDetailClasses.add(classname)
		} else {
			lineDetailClasses.remove(classname)
		}
		lines.getHTMLElement()?.classList?.let {
			if (show) {
				it.add(classname)
			} else {
				it.remove(classname)
			}
		}
		scheduleProblemStripRebuild()
	}

	/** Puts the display-only classes back on a table element that KVision has just built. */
	private fun reapplyLineDetail() {
		val classList = lines.getHTMLElement()
			?.classList
			?: return
		for (classname in lineDetailClasses) {
			classList.add(classname)
		}
	}

	/** Show the DEBUG and TRACE rows [level] asks for, by the same display-only mechanism. */
	private fun applyLevelFilter(level: LogLevelFilter) {
		applyLineDetail(showDebugLinesClassname, level.shows(LogRecordLevel.Debug))
		applyLineDetail(showTraceLinesClassname, level.shows(LogRecordLevel.Trace))
	}

	/**
	 * Wrap or unwrap long lines.
	 *
	 * Public so a view whose own controls row is hidden can be driven by the toolbar of the panel
	 * around it - the Launch tab does this for the several text views it shows at once.
	 */
	fun setWrap(wrap: Boolean) {
		applyLineDetail(nowrapClassname, !wrap)
	}

	/** Drop this view's controls row, for when the panel around it provides one covering both. */
	fun hideControls() {
		controlsElem.visible = false
		// `.log-view .controls { display: flex }` is more specific than KVision's `.hidden`
		controlsElem.addCssClass("log-view-controls-hidden")
	}

	/** Whether any of the log is on screen, ie whether there is anything here to read yet. */
	val hasLines: Boolean
		get() = nextLineNum > 1

	/**
	 * Show a loading indicator where the log's first line would be, and return it for removing when
	 * the load lands.
	 *
	 * Between the controls and the scroller, rather than appended to the view the way a loading
	 * indicator usually is: the scroller takes all the height there is, so an appended one ends up
	 * under the log at the very bottom of the panel, where this view's `overflow-y: hidden` can crop it
	 * out of sight altogether.
	 */
	fun showLoading(text: String): Component =
		Div(classes = setOf("log-loading")).also { slot ->
			addBefore(slot, scroller)
			slot.loading(text)
		}

	/** Add a pill at the start of the controls row, eg Follow on the Output tab. */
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

		// the natural state (which comes from the CSS) is wrapping, so nowrap is the class to apply
		setWrap(wrapPill.value)
		applyLineDetail(showTimestampClassname, timestampsOption.value)
		applyLineDetail(showPathClassname, pathOption.value)
		applyLevelFilter(levelControl.value)

		// The classes above are applied to the element rather than held by the widget, so they have to
		// be put back whenever KVision builds the element - which it does again on a remount, eg when
		// a log is moved between the dock's panes.
		lines.addAfterInsertHook {
			reapplyLineDetail()
		}
		problemStrip.addAfterInsertHook {
			// the ticks and the strip's own geometry are on the element too, and are worked out from
			// layout rather than remembered, so this asks for them again
			lastStripSignature = null
			scheduleProblemStripRebuild()
		}

		// layout the elements
		controlsElem.apply {
			add(this@LogView.fontSizeControl)
			add(this@LogView.wrapPill)
			add(this@LogView.detailsControl)
			add(this@LogView.levelControl)
			add(this@LogView.copyButton)
			add(this@LogView.problemsElem)
			add(this@LogView.controlsSpacer)
			add(this@LogView.controlsTrail)
		}
		updateProblemControls()
		add(controlsElem)
		add(scroller)
		add(problemStrip)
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

	/**
	 * Empties the view, leaving no placeholder.
	 *
	 * For reusing one view for a series of logs, eg when the streamer switches array element: there is
	 * nothing wrong with the log, it just hasn't arrived yet.
	 *
	 * Everything the log itself told us goes with its lines, except for the levels it has records at
	 * when the view was built to keep those - see [keepLevelsWhenCleared].
	 *
	 * Not named `clear`, which collides with the CSS `clear` property KVision puts on every widget.
	 */
	fun clearLog() {
		lines.removeAll()
		// the blocks' rows are about to be detached, so nothing about them is worth watching
		dropRestObserver()
		restBlocks.clear()
		numRestLinesFormatted = 0
		heldLines = 0
		tailNotice = null
		nextLineNum = 1
		explainedRest = false
		blockSeverity = LogBlockSeverity()
		blockRecordLevel = LogBlockRecordLevel()
		if (!keepLevelsWhenCleared) {
			// which levels to offer is a property of the log on screen, and this is another log
			levelControl.forgetRecords()
		}
		problems.clear()
		errorNav.clear()
		warningNav.clear()
		problemSpansVersion += 1
		// the ticks point at lines that are about to be detached, so they can't be reused even if the
		// new log happens to measure the same
		lastStripSignature = null
		activeProgress = null
		activeProgressRow = null
		updateProblemControls()
		setPlaceholder(null)
	}

	fun setLog(log: String?, collapsed: Boolean = false) {
		clearLog()
		when (log) {
			null -> setPlaceholder("This log is not available")
			"" -> setPlaceholder("The log exists, but is empty")
			else -> addMsg(log, collapsed)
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

	fun addMsg(msg: String, collapsed: Boolean = false) {
		batch {
			setPlaceholder(null)

			// A file fetched from the server has already had its progress runs collapsed.
			val rest = (if (collapsed) msg else msg.collapseProgress()).lineSequence().iterator()

			// show the first few lines in pretty formatting
			for (i in 0 until maxNumFormattedLines) {

				val text = rest
					.takeIf { it.hasNext() }
					?.next()
					?: break

				addFormattedLine(text, classify(text), recordLevel(text))
			}

			// Past the cutoff, keep formatting errors, warnings, and DEBUG/TRACE individually and
			// lump only the ordinary lines together. DEBUG/TRACE have to stay as their own rows so
			// the level filter can show them later; problems are the lines worth spending
			// elements on in a long failing log.
			val plain = StringBuilder()
			fun flushPlain() {
				if (plain.isNotEmpty()) {
					addRest(plain.toString())
					plain.clear()
				}
			}
			for (text in rest) {
				// both classifiers see every line exactly once, whichever way the line is shown
				val classified = classify(text)
				val recordLevel = recordLevel(text)
				if (shouldLump(classified, recordLevel)) {
					if (plain.isNotEmpty()) {
						plain.append('\n')
					}
					plain.append(text)
				} else {
					flushPlain()
					addFormattedLine(text, classified, recordLevel)
				}
			}
			flushPlain()
		}
	}

	/**
	 * Classifies one line of the log, in order, so that a multi-line error keeps its severity across
	 * all of the lines that describe it.
	 *
	 * Must be called exactly once per line, in order, since [blockSeverity] is a state machine.
	 */
	private fun classify(text: String): ClassifiedLine =
		blockSeverity.of(text, logLineSeverity(text))

	/**
	 * Which level's rows one line of the log belongs to, in order, so that the body of a multi-line
	 * DEBUG or TRACE record is hidden and shown along with the record's first line.
	 *
	 * Must be called exactly once per line, in order, since [blockRecordLevel] is a state machine.
	 */
	private fun recordLevel(text: String): LogRecordLevel =
		blockRecordLevel.of(text)

	/**
	 * Ordinary INFO (and unlevelled) lines can share one element past the formatting cutoff.
	 *
	 * DEBUG and TRACE cannot: they have to remain addressable rows so the level filter can reveal
	 * them. Problems are formatted individually for the same reason the cutoff exists at all.
	 */
	private fun shouldLump(classified: ClassifiedLine, recordLevel: LogRecordLevel): Boolean =
		classified.severity == LogSeverity.Normal && recordLevel == LogRecordLevel.Other

	/**
	 * Classifies one line of a streamed message, whose level arrives as a number beside the text rather
	 * than as a token inside it.
	 *
	 * Routed through the same signals and the same state machine as [classify], so a line reads the same
	 * whichever way it reached the screen. The level alone is not enough: a subprocess's output reaches
	 * pyp's logger a line at a time, at a level that is only the pipe it arrived on, so a crash -
	 * `Aborted (core dumped)`, a .NET dump, the shell's complaints - is a record carrying text that is
	 * plainly a failure. Taking the level's word for it left those unmarked, or marked as warnings,
	 * until the element finished and the view swapped to the output file. A tqdm bar is the other
	 * way around: it often arrives as WARNING because it was written to stderr, and is still just
	 * progress.
	 *
	 * Must be called exactly once per line, in order, since [blockSeverity] is a state machine.
	 */
	fun classifyStreamed(level: Int, text: String): ClassifiedLine =
		blockSeverity.of(text, streamedLineSeverity(level, text))

	private fun addFormattedLine(text: String, classified: ClassifiedLine, recordLevel: LogRecordLevel) {
		val progress = NativeProgressInfo.from(text)
		if (progress != null && tryAdvanceProgress(progress)) {
			return
		}
		val line = LineElem(nextLineNum++)
		val bar = line.contentElem.addParsedLogLine(text)
		line.setSeverity(classified.severity)
		line.setRecordLevel(recordLevel)
		noteRecordLevel(classified.severity, recordLevel)
		trackProblem(line, classified.continuesProblem)
		lines.add(line)
		line.logLineWeight = 1
		heldLines += 1
		if (bar != null) {
			rememberProgress(bar, line)
		}
	}

	/**
	 * Offers the level that hides this row, now that the log is known to have a row it could hide.
	 *
	 * Problems are left out, since they are shown at every level (see [LineElem.setRecordLevel]): a
	 * traceback logged at DEBUG is not a reason to offer Debug, which would put an entry in the menu
	 * that reveals nothing.
	 *
	 * Every line already arrives here with its record level worked out, for the filtering itself, so
	 * this is only a matter of noticing it.
	 */
	private fun noteRecordLevel(severity: LogSeverity, recordLevel: LogRecordLevel) {
		if (severity != LogSeverity.Normal) {
			return
		}
		levelControl.noteRecords(recordLevel)
	}

	/**
	 * NOTE: if you're calling this a lot, you probably want to do it in a batch {}
	 *
	 * Pass `continuesProblem` for the later lines of a multi-line message, so that the message counts
	 * as one problem rather than one per line.
	 *
	 * [recordLevel] tags DEBUG and TRACE records so the level filter can hide them. Pass the
	 * message's own level on every line of it, including the ones after the header.
	 */
	fun addLine(
		severity: LogSeverity = LogSeverity.Normal,
		continuesProblem: Boolean = false,
		recordLevel: LogRecordLevel = LogRecordLevel.Other,
		block: (Container) -> Unit,
	): LineElem {
		setPlaceholder(null)
		val line = LineElem(nextLineNum++)
		block(line.contentElem)
		line.setSeverity(severity)
		line.setRecordLevel(recordLevel)
		noteRecordLevel(severity, recordLevel)
		trackProblem(line, continuesProblem)
		lines.add(line)
		line.logLineWeight = 1
		heldLines += 1
		return line
	}

	/**
	 * Moves the bar already on screen when [info] is a later tick of that same run.
	 *
	 * A tqdm update is not a new log line. Drawing one widget per tick stacked a staircase of the
	 * same bar. Other lines may sit between ticks; the bar stays on the row where the run started.
	 */
	fun tryAdvanceProgress(info: NativeProgressInfo): Boolean {
		val current = activeProgress ?: return false
		val row = activeProgressRow ?: return false
		if (lines.getChildren().none { it === row }) {
			activeProgress = null
			activeProgressRow = null
			return false
		}
		if (!current.info.matches(info)) {
			return false
		}
		current.info = info
		return true
	}

	fun rememberProgress(bar: LogProgressBar, row: LineElem) {
		activeProgress = bar
		activeProgressRow = row
	}

	fun addRest(text: String) {

		// show the explanation for the formatting changes, if needed
		if (!explainedRest) {
			val explanationLine = LineElem(null)
			explanationLine.contentElem.content =
				"(To save resources, only the first $maxNumFormattedLines lines of the log are formatted up front," +
				" along with any errors and warnings after that." +
				" The rest is formatted as you scroll to it.)"
			this.lines.add(explanationLine)
			explainedRest = true
		}

		// Held as blocks rather than as one run, so that scrolling to a line formats the lines around
		// it rather than everything that was lumped after the cutoff.
		val rest = text.lineSequence().toList()
		for (start in rest.indices step restBlockLines) {
			val chunk = rest.subList(start, minOf(start + restBlockLines, rest.size))
			// Two forms of the same lines: pyp's ANSI codes are the colours a formatted block is drawn
			// in, and are noise in the text an unformatted one reads as. Stripped a block at a time,
			// rather than a line at a time, since every line of it needs it.
			val plain = chunk.joinToString("\n")
				.stripAnsiControls()
				.split('\n')
			addRestBlock(chunk, plain)
		}
	}

	private fun addRestBlock(rawLines: List<String>, plainLines: List<String>) {

		val row = LineElem(nextLineNum)
		// The block reserves the numbers of all the lines it holds, so that the lines below it carry
		// the numbers they have in the log rather than a count of the rows above them. It also means
		// formatting a block later renumbers nothing.
		nextLineNum += rawLines.size

		val block = RestBlock(restBlocks.size, row, rawLines, plainLines)
		restBlocks.add(block)
		row.contentElem.content = block.text()
		row.addAfterInsertHook {
			block.onInsert()
		}

		lines.add(row)
		row.logLineWeight = rawLines.size
		heldLines += rawLines.size
	}

	/**
	 * Drops the oldest lines until at most [maxLines] remain.
	 *
	 * A running bundle appends every tilt series into one pane. Keeping the whole thing is what stalls
	 * the browser; the recent tail is enough until the element finishes and one series file replaces it.
	 *
	 * Returns whether any line was dropped.
	 */
	fun trimToTail(maxLines: Int): Boolean {
		if (heldLines <= maxLines) {
			return false
		}
		ensureTailNotice()
		val removed = ArrayList<LineElem>()
		for (child in lines.getChildren().toList()) {
			if (heldLines <= maxLines) {
				break
			}
			val row = child as? LineElem
				?: continue
			if (row === tailNotice) {
				continue
			}
			val weight = row.logLineWeight
			lines.remove(row)
			if (weight == 0) {
				// the note about formatting the rest on scroll; it does not apply once the head is gone
				continue
			}
			heldLines -= weight
			removed.add(row)
			discardRestRow(row)
		}
		if (removed.isEmpty()) {
			return false
		}
		dropProblemsTouching(removed)
		updateProblemControls()
		return true
	}

	private fun ensureTailNotice() {
		if (tailNotice != null) {
			return
		}
		val notice = LineElem(null)
		notice.contentElem.content =
			"(Earlier lines of this running bundle are hidden. When it finishes, this view shows one tilt series.)"
		tailNotice = notice
		lines.add(0, notice)
	}

	private fun discardRestRow(row: LineElem) {
		val index = restBlocks.indexOfFirst { it.isRow(row) }
		if (index < 0) {
			return
		}
		restBlocks[index].discard()
		restBlocks.removeAt(index)
		for (i in index until restBlocks.size) {
			restBlocks[i].reindex(i)
		}
	}

	private fun dropProblemsTouching(removed: List<LineElem>) {
		val gone = removed.toSet()
		val kept = problems.filter { it.firstLine !in gone && it.lastLine !in gone }
		if (kept.size == problems.size) {
			return
		}
		problems.clear()
		problems.addAll(kept)
		errorNav.retain(kept.filter { it.severity == LogSeverity.Error })
		warningNav.retain(kept.filter { it.severity == LogSeverity.Warning })
		problemSpansVersion += 1
	}

	/**
	 * Brings the lumped blocks up to date: the columns the display options ask for, and a watch for
	 * the ones still waiting to be formatted.
	 *
	 * Written to the elements rather than set as content, for the reason given on [applyLineDetail].
	 */
	private fun refreshRestBlocks() {
		if (restBlocks.isEmpty()) {
			// a log short enough to be formatted whole needs none of this
			return
		}
		val observer = ensureRestObserver()
		for (block in restBlocks) {
			block.applyColumns()
			if (observer != null && block.waiting) {
				block.watch(observer)
			}
		}
	}

	/**
	 * Coalesced into a frame of its own, for two reasons: a log arriving as a thousand blocks watches
	 * them in one pass, and the elements this reads - the scroller's among them - are only certainly
	 * the current ones once KVision has finished the render that asked for this.
	 */
	private fun scheduleRestRefresh() {
		if (restRefreshFrame != null) {
			return
		}
		restRefreshFrame = window.requestAnimationFrame {
			restRefreshFrame = null
			refreshRestBlocks()
		}
	}

	/** Watches for blocks coming into view, against the scroller rather than the window. */
	private fun ensureRestObserver(): IntersectionObserver? {

		val rootElem = scroller.getHTMLElement()
			?: return null

		restObserver
			?.takeIf { restObserverRoot === rootElem }
			?.let { return it }

		// An observer only ever reports against the scroller it was made for, and a remount builds
		// another one - eg when a log is moved between the dock's panes.
		dropRestObserver()

		restObserverRoot = rootElem
		return IntersectionObserver(
			{ entries, _ ->
				for (entry in entries) {
					restBlockOf(entry.target)?.inView(entry.isIntersecting)
				}
			},
			jsObject {
				root = rootElem
				// so a block is formatted just before it is scrolled into rather than as it lands
				rootMargin = "${restFormatMarginPx}px"
			}
		).also {
			restObserver = it
		}
	}

	private fun dropRestObserver() {
		restObserver?.disconnect()
		restObserver = null
		restObserverRoot = null
		// disconnecting drops every target, so no block is watched anywhere any more
		for (block in restBlocks) {
			block.forgetWatch()
		}
	}

	private fun restBlockOf(elem: Element): RestBlock? =
		elem.getAttribute(restBlockAttr)
			?.toIntOrNull()
			?.let { restBlocks.getOrNull(it) }

	/**
	 * The log as text, the way it is shown: without the columns the display options have turned off,
	 * and without the DEBUG and TRACE records the level filter is hiding.
	 *
	 * Read back off the page rather than kept beside it, because the lines reach the page by more than
	 * one route - a file's text, a stream's records, a block that formatted itself on being scrolled
	 * to - and the page is the one place they all end up in the same shape. It is also all of the log
	 * there is to copy: a lumped block is on the page as text whether or not it has been formatted.
	 *
	 * Walked as nodes rather than asked for as `innerText`, which would answer the same question by
	 * laying the whole log out, and would answer it differently for a log in a hidden tab.
	 */
	fun shownText(): String {
		val level = levelControl.value
		val out = StringBuilder()
		var first = true
		for (child in lines.getChildren()) {
			val row = child as? LineElem
				?: continue
			if (row.logLineWeight == 0) {
				// a note of ours about the log, rather than a line of it
				continue
			}
			if (!level.shows(row.recordLevel)) {
				continue
			}
			val elem = row.contentElem.getHTMLElement()
				?: continue
			if (!first) {
				out.append('\n')
			}
			first = false
			out.appendShownText(elem)
		}
		return out.toString()
	}

	private fun StringBuilder.appendShownText(node: Node) {
		when (node.nodeType) {
			Node.TEXT_NODE -> append(node.textContent ?: "")
			Node.ELEMENT_NODE -> {
				val elem = node as Element
				val drawn = elem.getAttribute(copyTextAttr)
				if (drawn != null) {
					append(drawn)
					return
				}
				// the columns are always on the page, and the CSS decides whether they are seen
				if (elem.classList.contains("timestamp") && !timestampsOption.value) {
					return
				}
				if (elem.classList.contains("debug") && !pathOption.value) {
					return
				}
				var child = elem.firstChild
				while (child != null) {
					appendShownText(child)
					child = child.nextSibling
				}
			}
		}
	}

	private fun copyToClipboard() {
		val text = shownText()
		if (text.isEmpty()) {
			Toast.info("There is no log text to copy")
			return
		}
		// from inside this view, so the copy also works in a popup, which keeps the focus to itself
		copyTextToClipboard(text, within = getHTMLElement()) { copied ->
			if (copied) {
				Toast.info("Log copied to the clipboard")
			} else {
				Toast.warning("Failed to copy the log to the clipboard")
			}
		}
	}

	fun scrollToBottom() {
		val elem = scroller.getHTMLElement() ?: return
		fun pin() {
			val max = (elem.scrollHeight - elem.clientHeight).toDouble()
			elem.scrollTop = maxOf(0.0, max)
		}
		fun apply() {
			pin()
			// The tail is plain text until its block is formatted. Do that while it is already at the
			// bottom, before the browser paints, then pin again because formatting can change the height.
			formatVisibleRestBlocks()
			pin()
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

	/** Formats the plain blocks that are inside the scroller right now. */
	private fun formatVisibleRestBlocks() {
		val root = scroller.getHTMLElement() ?: return
		val rect = root.getBoundingClientRect()
		for (block in restBlocks) {
			block.formatIfOnScreen(rect.top, rect.bottom)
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


/** Severity of a raw log line, without rendering it. */
fun logLineSeverity(text: String): LogSeverity =
	classifyLogSeverity(text, LineInfo.parse(text)?.prefix)


/**
 * What a record's level is drawn in, for both of the ways a record reaches the screen.
 *
 * A streaming record is coloured from the level its RPC carried, while a finished element's output file
 * arrives with pyp's ANSI codes and is coloured by remapping those (see `js.ansicolor`). Sharing these
 * is what keeps a line the same colour when an element ends and the view swaps sources under it.
 *
 * The red is the app's own: the jobs panel's failed, which is what the log view already draws an error
 * line's accent, counter and tick in, so the word matches the accent beside it. INFO keeps the terminal
 * green instead - the app's succeeded green was tried here and is too dark to pick out at the size a log
 * line is set in, on a level that appears on nearly every line.
 */
object LogLevelColors {
	const val error = 0xc72e2e
	const val warning = 0xcc6600
	const val info = 0x00cc00
	const val debug = 0x007bff
	const val trace = 0xcc00cc
}


/**
 * Renders [text] into columns.
 *
 * Severity is deliberately not returned from here: a line's displayed severity can depend on the
 * lines before it (see [LogBlockSeverity]), so it is decided by the caller walking the log in order
 * rather than as a side effect of rendering one line.
 */
fun Container.addParsedLogLine(text: String): LogProgressBar? {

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
		val bar = LogProgressBar(progressInfo)
		add(bar)
		return bar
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
	return null
}


/**
 * [addParsedLogLine] as plain DOM, for the lines a lumped block formats when it is scrolled to.
 *
 * The same columns with the same classes, so the display options and the colours reach these lines
 * through exactly the same CSS - but built without widgets, since this runs while the reader is
 * scrolling and every widget added has KVision rebuild and diff the virtual DOM of the whole page.
 *
 * A progress bar is the one thing this cannot draw, being a widget rather than markup, so a bar in a
 * lumped block stays the text pyp logged it as. Runs of them have already been collapsed to their last
 * line by `collapseProgress`, and a bar in the middle of a finished log is only a record of how long
 * something took.
 */
fun Node.appendParsedLogLine(text: String) {

	val lineInfo = LineInfo.parse(text)
	if (lineInfo == null) {
		appendAnsiContent(text)
		return
	}

	appendLogColumn(lineInfo.timestamp, "timestamp")
	appendLogColumn(lineInfo.prefix)
	appendLogColumn(lineInfo.debug, "debug")
	// the last column has nothing after it to be spaced from
	appendLogColumn(lineInfo.suffix, space = false)
}

/**
 * One column of a log line.
 *
 * The space after a column goes inside it, so that hiding the column takes the space with it.
 */
private fun Node.appendLogColumn(text: String, classname: String? = null, space: Boolean = true) {
	val elem = document.createElement("span") as HTMLElement
	classname?.let {
		elem.className = it
	}
	elem.appendAnsiContent(text)
	if (space) {
		elem.appendChild(document.createTextNode(" "))
	}
	appendChild(elem)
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
