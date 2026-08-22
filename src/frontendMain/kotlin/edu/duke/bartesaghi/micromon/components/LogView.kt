package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import io.kvision.core.Component
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.html.*
import io.kvision.html.div
import io.kvision.modal.Modal
import js.ResizeObserver
import js.ansicolor.addAnsiContent
import js.getHTMLElement
import kotlinx.browser.window
import kotlinx.coroutines.delay
import org.w3c.dom.DOMRect
import org.w3c.dom.HTMLElement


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
	}

	private val debugOption = LogDetailsControl.Option(
		label = "Debug info",
		value = Storage.logShowDebugInfo ?: false,
	) { value ->
		Storage.logShowDebugInfo = value
		applyLineDetail(showDebugClassname, value)
	}

	/** Timestamps and debug info, which are the same kind of choice, behind one control. */
	private val detailsControl = LogDetailsControl(listOf(timestampsOption, debugOption))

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

	private var nextLineNum = 1
	private var explainedRest = false
	private var scrollBottomFrame: Int? = null
	private var problemStripFrame: Int? = null
	private var stripResizeObserver: ResizeObserver? = null
	private var observedScrollerElem: HTMLElement? = null
	private var observedLinesElem: HTMLElement? = null
	private var lastStripSignature: List<Double>? = null

	/** Spans a multi-line error, eg a traceback, across the lines that describe it. */
	private var blockSeverity = LogBlockSeverity()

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
			removeCssClass(hasProblemStripClassname)
			problemStrip.visible = false
			problemStrip.removeAll()
			lastStripSignature = null
			return
		}

		val viewElem = getHTMLElement() ?: return
		val scrollerElem = scroller.getHTMLElement() ?: return
		val linesElem = lines.getHTMLElement() ?: return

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

		problemStrip.removeAll()
		addCssClass(hasProblemStripClassname)
		problemStrip.visible = true

		// the strip is an overlay rather than a flex sibling, since the elements around the scroller
		// are load-bearing for scrolling in modals (see the note on this class)
		problemStrip.setStyle("top", "${scrollerRect.top - viewRect.top}px")
		problemStrip.setStyle("height", "${scrollerRect.height}px")

		for (tick in ticks) {
			problemStrip.add(problemTick(tick))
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

	private fun problemTick(tick: Tick): Div {

		val isError = tick.severity == LogSeverity.Error
		val severityClassname =
			if (isError) {
				"log-problem-tick-error"
			} else {
				"log-problem-tick-warning"
			}

		return Div(classes = setOf("log-problem-tick", severityClassname)).apply {
			setStyle("top", "${tick.top}px")
			setStyle("height", "${maxOf(tick.bottom - tick.top, minTickHeightPx)}px")
			title =
				if (tick.numProblems > 1) {
					"${tick.numProblems} problems"
				} else if (isError) {
					"Error"
				} else {
					"Warning"
				}
			onClick {
				// so the label and the arrows both continue from where the click landed, rather than
				// from wherever the cursor happened to be
				this@LogView.goToProblem(tick.problemIndex)
			}
		}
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
	 * Shows or hides one of the per-line detail columns.
	 *
	 * Display only: the columns are always rendered and a class on the table decides whether they are
	 * seen, so nothing has to be re-parsed. Revealing a column reflows the lines and so moves every
	 * problem, which is what the strip rebuild is for.
	 */
	private fun applyLineDetail(classname: String, show: Boolean) {
		if (show) {
			lines.addCssClass(classname)
		} else {
			lines.removeCssClass(classname)
		}
		scheduleProblemStripRebuild()
	}

	/**
	 * Wrap or unwrap long lines.
	 *
	 * Public so a view whose own controls row is hidden can be driven by the toolbar of the panel
	 * around it - the Launch tab does this for the several text views it shows at once.
	 */
	fun setWrap(wrap: Boolean) {
		if (wrap) {
			lines.removeCssClass(nowrapClassname)
		} else {
			lines.addCssClass(nowrapClassname)
		}
		scheduleProblemStripRebuild()
	}

	/** Drop this view's controls row, for when the panel around it provides one covering both. */
	fun hideControls() {
		controlsElem.visible = false
	}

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

		// the natural state (which comes from the CSS) is wrapping
		// so if we're starting with norwap, we need to change the css here
		if (!wrapPill.value) {
			lines.addCssClass(nowrapClassname)
		}
		applyLineDetail(showTimestampClassname, timestampsOption.value)
		applyLineDetail(showDebugClassname, debugOption.value)

		// layout the elements
		controlsElem.apply {
			add(this@LogView.fontSizeControl)
			add(this@LogView.wrapPill)
			add(this@LogView.detailsControl)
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
	 * Not named `clear`, which collides with the CSS `clear` property KVision puts on every widget.
	 */
	fun clearLog() {
		lines.removeAll()
		nextLineNum = 1
		explainedRest = false
		blockSeverity = LogBlockSeverity()
		problems.clear()
		errorNav.clear()
		warningNav.clear()
		problemSpansVersion += 1
		// the ticks point at lines that are about to be detached, so they can't be reused even if the
		// new log happens to measure the same
		lastStripSignature = null
		updateProblemControls()
		setPlaceholder(null)
	}

	fun setLog(log: String?) {
		clearLog()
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

			val rest = msg.collapseProgress().lineSequence().iterator()

			// show the first few lines in pretty formatting
			for (i in 0 until maxNumFormattedLines) {

				val text = rest
					.takeIf { it.hasNext() }
					?.next()
					?: break

				addFormattedLine(text, classify(text))
			}

			// Past the cutoff, keep formatting errors and warnings individually and lump only the
			// ordinary lines together. In a long failing log the problems are usually past the
			// cutoff, ie exactly the lines worth spending elements on.
			val plain = StringBuilder()
			fun flushPlain() {
				if (plain.isNotEmpty()) {
					addRest(plain.toString())
					plain.clear()
				}
			}
			for (text in rest) {
				val classified = classify(text)
				if (classified.severity == LogSeverity.Normal) {
					if (plain.isNotEmpty()) {
						plain.append('\n')
					}
					plain.append(text)
				} else {
					flushPlain()
					addFormattedLine(text, classified)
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
	 * Classifies one line of a streamed message, whose level arrives as a number beside the text rather
	 * than as a token inside it.
	 *
	 * Routed through the same signals and the same state machine as [classify], so a line reads the same
	 * whichever way it reached the screen. The level alone is not enough: a subprocess's output reaches
	 * pyp's logger a line at a time, at a level that is only the pipe it arrived on, so a crash -
	 * `Aborted (core dumped)`, a .NET dump, the shell's complaints - is a record carrying text that is
	 * plainly a failure. Taking the level's word for it left those unmarked, or marked as warnings,
	 * until the element finished and the view swapped to the output file.
	 *
	 * Must be called exactly once per line, in order, since [blockSeverity] is a state machine.
	 */
	fun classifyStreamed(level: Int, text: String): ClassifiedLine =
		blockSeverity.of(text, maxOf(logSeverityOf(level), classifyLogSeverity(text)))

	private fun addFormattedLine(text: String, classified: ClassifiedLine) {
		val line = LineElem(nextLineNum++)
		line.contentElem.addParsedLogLine(text)
		line.setSeverity(classified.severity)
		trackProblem(line, classified.continuesProblem)
		lines.add(line)
	}

	/**
	 * NOTE: if you're calling this a lot, you probably want to do it in a batch {}
	 *
	 * Pass `continuesProblem` for the later lines of a multi-line message, so that the message counts
	 * as one problem rather than one per line.
	 */
	fun addLine(
		severity: LogSeverity = LogSeverity.Normal,
		continuesProblem: Boolean = false,
		block: (Container) -> Unit,
	) {
		setPlaceholder(null)
		val line = LineElem(nextLineNum++)
		block(line.contentElem)
		line.setSeverity(severity)
		trackProblem(line, continuesProblem)
		lines.add(line)
	}

	fun addRest(text: String) {

		// show the explanation for the formatting changes, if needed
		if (!explainedRest) {
			val explanationLine = LineElem(null)
			explanationLine.contentElem.content =
				"(To save resources, only the first $maxNumFormattedLines lines of the log display with formatting," +
				" along with any errors and warnings after that.)"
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
