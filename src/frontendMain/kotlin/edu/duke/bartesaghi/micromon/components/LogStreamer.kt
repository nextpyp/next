package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Component
import io.kvision.html.*
import io.kvision.utils.perc
import js.Intl
import js.ansicolor.addAnsiContent
import js.ansicolor.stripAnsi
import kotlinext.js.jsObject
import kotlinx.browser.window
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.launch
import kotlin.js.Date
import kotlin.math.abs


/**
 * One cluster job's output: the live pyp log stream while it runs, and the complete output file once
 * it has finished.
 *
 * For an array job this follows one element at a time. The server decides which element a new
 * connection starts on and says so in its init message, since the client does not know the array size
 * until then; after that the element picker switches elements over the open connection. Elements run
 * independently, so the picker can move between one that is still streaming and one that already
 * ended, and each is shown from whichever source it has.
 */
class LogStreamer(
	private val clusterJobId: String,
) : Div(classes = setOf("log-streamer")) {

	// keep the bottom of the log in view while streaming
	val autoScroll = LogFilterPill(
		value = true,
		label = "Follow",
		title = "Scroll to bottom on new messages",
	)

	/** Called when live streaming starts or stops. */
	var onStreamLiveChange: ((Boolean) -> Unit)? = null

	/**
	 * Called with the array element now on screen, or null for a job that is not an array.
	 *
	 * For labelling the view from outside: two views of one array job are only distinguishable by
	 * the element each is showing.
	 */
	var onElementChange: ((Int?) -> Unit)? = null

	/** True once the element on screen has finished, whether it ran here or was already done. */
	private var streamEnded = false

	private var lastScrollTop: Double? = null
	private var lastMaxScrollTop: Double? = null

	/**
	 * One cluster job's logs for the life of the view, so what the level filter has worked out about
	 * this job's records survives the view being emptied for another element.
	 */
	private val logView = LogView(keepLevelsWhenCleared = true)
	/**
	 * A Relion bar read in pieces. The time prefix stays here until the mouse shows up on a later
	 * message, including one that arrives in the next websocket frame.
	 */
	private val relionStitch = RelionFragmentStitcher<StreamLogMsg>(
		liner = { it.msg },
		rewrite = { item, text -> item.copy(msg = text) },
	)
	private val resultGlyphElem = Span(classes = setOf("array-log-result"))
	private var websocketControl: WebsocketControl
	private var waitingNotice: Component? = null

	/** Which array element is on screen, or null until the server says, and for non-array jobs. */
	private var arrayId: Int? = null

	/** Built once the server tells us this is an array job, and how big it is. */
	private var elementPicker: LogArrayElementPicker? = null

	/** Whether this array's elements are named after the files they work on. */
	private var elementsAreNamed = false

	/** Names already fetched, by array element. A large bundle is fetched one element at a time. */
	private val namesByElement = HashMap<Int, List<String>>()

	/** Files in an element whose log contains an error, for Failed only. */
	private val errorNamesByElement = HashMap<Int, List<String>>()

	/** Whether the array picker is showing only elements that logged an error. */
	private var failedOnly = false

	/** The series on screen inside a bundle, or null to take the last one once the element has ended. */
	private var selectedSeries: String? = null

	/**
	 * A series file opened while its bundle is still running. Null means the pane is the live tail.
	 * Live lines keep arriving into [liveRing] and are not painted until the user comes back.
	 */
	private var pinnedSeries: String? = null

	/** Recent messages of the live bundle, so leaving a series file can restore the tail. */
	private val liveRing = ArrayDeque<StreamLogMsg>()

	/** This element runs more than one file, so its combined output is not what we show once it ends. */
	private var bundledElement = false

	/**
	 * While a bundle is still running, keep only the recent tail. The finished view is one series file.
	 */
	private var keepLiveTail = false

	/** Picks a series inside the element on screen. Hidden unless that element is a bundle. */
	private var seriesPicker: LogSeriesPicker? = null

	/**
	 * A running named array holds live lines until we know whether the element is a bundle, so a bundle
	 * is never painted in full and then trimmed.
	 */
	private var holdLive = false

	/**
	 * Bumped when the pane is about to be replaced, so a tail paint and a finished-file fetch cannot
	 * both land.
	 */
	private var outputGeneration = 0

	/**
	 * Bumped whenever the view starts showing a different element, so that a complete-output fetch
	 * already in flight for the element we left cannot land on top of the one we moved to.
	 */
	private var viewGeneration = 0

	/**
	 * Lets the element picker talk back over the open connection.
	 *
	 * Only reachable from inside the connector block, so it is captured here on each connect. Also
	 * makes reconnects resume the element being watched rather than jumping back to the first.
	 */
	private var output: SendChannel<String>? = null

	/** True while a multi-frame [RealTimeS2C.StreamLogInit] is still arriving. */
	private var historyPending = false

	/** History for this handshake, ie what the stream put on screen for the element being shown. */
	private val initHistory = mutableListOf<StreamLogMsg>()

	/** Live lines that arrived while history frames were still in flight. */
	private val pendingLive = mutableListOf<StreamLogMsg>()

	/** End that arrived before history finished; applied once [last] is true. */
	private var pendingEnd: RealTimeS2C.StreamLogEnd? = null

	/** Formatting budget across history chunks; live lines after [last] are always formatted. */
	private var lumpOrdinary = false
	private var formattedLineCount = 0

	private fun updateStreamStatus() {
		onStreamLiveChange?.invoke(!streamEnded)
	}

	init {
		autoScroll.onChange = { value ->
			if (value) {
				scrollToBottom()
			}
		}

		logView.onScroll = { scrollTop, maxScrollTop ->

			val eps = 2.0
			val prevTop = lastScrollTop
			val prevMax = lastMaxScrollTop
			val wasBottom = prevTop != null && prevMax != null && prevTop >= prevMax - eps
			val isBottom = scrollTop >= maxScrollTop - eps

			// Appending lines increases maxScrollTop while scrollTop can stay fixed — that must not
			// count as the user scrolling away from the bottom (would disable auto-scroll mid-stream).
			val maxGrew = prevMax != null && maxScrollTop > prevMax + eps
			val scrollTopStable = prevTop != null && abs(scrollTop - prevTop) < eps

			// Scrolling away from the bottom turns auto-scroll off; reaching the bottom again does not
			// turn it back on (only the Follow toggle does).
			if (wasBottom && !isBottom && !(maxGrew && scrollTopStable)) {
				autoScroll.value = false
			}

			lastScrollTop = scrollTop
			lastMaxScrollTop = maxScrollTop
		}
	}

	private fun Long.timestampToString(): String {

		val dateParts = Intl.DateTimeFormat("en", jsObject {
			year = "numeric"
			month = "2-digit"
			day = "2-digit"
			hour = "2-digit"
			hourCycle = "h24"
			minute = "2-digit"
			second = "2-digit"
		}).formatToParts(Date(this))

		val partsMap = dateParts.associate {
			// formatToParts returns a list of JS Objects, like  { type: "year", value: "2022" }
			// we would rather them be a map, e.g. 'year' to '2022'
			it.type to it.value
		}

		val year   = partsMap["year"]
		val month  = partsMap["month"]
		val day    = partsMap["day"]
		val hour   = partsMap["hour"]
		val minute = partsMap["minute"]
		val second = partsMap["second"]

		return "$year-$month-$day $hour:$minute:$second"
	}

	private fun clearWaitingNotice() {
		waitingNotice?.let { logView.remove(it) }
		waitingNotice = null
	}

	private fun showWaitingNotice(text: String = "Waiting for job output ...") {
		if (waitingNotice != null || logView.hasLines) {
			return
		}
		waitingNotice = logView.showLoading(text)
	}

	private fun addMsgs(messages: List<StreamLogMsg>, stitch: Boolean = true) {

		if (messages.isNotEmpty()) {
			clearWaitingNotice()
		}

		batch {

			val plain = StringBuilder()
			fun flushPlain() {
				if (plain.isNotEmpty()) {
					logView.addRest(plain.toString())
					plain.clear()
				}
			}

			var numFormattedLines = formattedLineCount
			for (incoming in messages) {
				val ready = if (stitch) relionStitch.push(incoming) else listOf(incoming)
				for (msg in ready) {

				// every line goes through the classifier, in order and exactly once, so that a dump
				// spanning several messages carries its severity across all of them
				val classified = msg.classify()

				// Stop formatting long logs after a few lines (when we're loading it all at once), to
				// save browser resources - but keep formatting the problems and the DEBUG/TRACE
				// records, and lump only the ordinary messages, the way the file view does. This used
				// to join every remaining message into one unformatted block, problems included, and
				// in a long failing log the crash is usually right at the end of it: past the cutoff,
				// and the reason the log was opened. DEBUG/TRACE have to stay as their own rows so the
				// level filter can show them later. The lumped ones are not plain for good: a block
				// formats itself once it has been scrolled to (see LogView.RestBlock).
				if (!keepLiveTail
					&& lumpOrdinary
					&& numFormattedLines > LogView.maxNumFormattedLines
					&& classified.all { it.severity == LogSeverity.Normal }
					&& logRecordLevelOf(msg.level) == LogRecordLevel.Other
				) {
					if (plain.isNotEmpty()) {
						plain.append('\n')
					}
					plain.append(msg.plainText())
					continue
				}
				flushPlain()

				// render the message metadata as, eg:
				// 2022-07-07 15:40:47 [<span style="color: #xxxxxx;">INFO</span>] <b>pyp/inout/utils/core.py</b>:22 | Retrieving .pyp_config.toml

				when {
					// pyp tqdm uses a dedicated Progress level; Relion bars arrive as ordinary INFO
					Level[msg.level] == Level.Progress || NativeProgressInfo.isProgress(msg.msg) ->
						renderProgress(msg, classified)

					else -> renderLine(msg, classified)
				}
				numFormattedLines += 1
				}
			}
			flushPlain()
			formattedLineCount = numFormattedLines
			if (keepLiveTail) {
				logView.trimToTail(LogView.maxNumFormattedLines)
			}
		}

		// apply auto scroll if needed
		if (autoScroll.value) {
			scrollToBottom()
		}
	}

	/** Classifies every line of this message, in order, through the log view's state machine. */
	private fun StreamLogMsg.classify(): List<ClassifiedLine> =
		msg.lineSequence()
			.map { logView.classifyStreamed(level, it) }
			.toList()

	/**
	 * The message as one line of plain text, for the lines past the cutoff that are lumped together.
	 *
	 * Written in the shape pyp's own log files use, pipe and all, so that the log view can find the
	 * columns in it again and leave out the ones the display options have turned off.
	 */
	private fun StreamLogMsg.plainText(): String =
		"${timestamp.timestampToString()} [${Level[level].name.uppercase()}] ${path.stripAnsi()}:$line | $msg"

	private fun renderLine(msg: StreamLogMsg, classified: List<ClassifiedLine>) {

		// get the first line of the message and write the message header
		val lines = msg.msg.lineSequence().toList()
		val firstLine = lines.firstOrNull()
			?: return
		val first = classified.firstOrNull()
			?: return

		val level = Level[msg.level]

		val recordLevel = logRecordLevelOf(msg.level)

		logView.addLine(first.severity, first.continuesProblem, recordLevel) { lineElem ->
			val timeStampText = msg.timestamp.timestampToString()
			lineElem.span(classes = setOf("timestamp")) {
				span(timeStampText)
				span(" ")
			}
			lineElem.span("[")
			val levelClass = when (level) {
				Level.Critical,
				Level.Error -> "log-level-error"
				Level.Warning -> "log-level-warning"
				Level.Info -> "log-level-info"
				Level.Debug -> "log-level-debug"
				Level.Trace -> "log-level-trace"
				else -> null
			}
			lineElem.span(level.name.uppercase(), classes = setOfNotNull(levelClass)).also { word ->
				// same colour as the file view, on the first paint, so switching series does not fade it in
				word.setStyle("transition", "none")
				when (levelClass) {
					"log-level-info" -> word.setStyle("color", "#00cc00")
					"log-level-warning" -> word.setStyle("color", "#cc6600")
					"log-level-error" -> word.setStyle("color", "#c72e2e")
					"log-level-debug" -> word.setStyle("color", "#007bff")
					"log-level-trace" -> word.setStyle("color", "#cc00cc")
				}
			}
			lineElem.span("] ")
			lineElem.span(classes = setOf("debug")) {
				addAnsiContent(msg.path)
				span(":${msg.line} | ")
			}
			lineElem.span(firstLine)
		}

		// add the rest of the lines in this message, if any (usually there aren't)
		// they classified against the message's level as well as their own text, so a multi-line
		// traceback highlights as one block and counts as one error rather than one per line
		for (i in 1 until lines.size) {
			val line = classified.getOrElse(i) { first }
			logView.addLine(line.severity, line.continuesProblem, recordLevel) { lineElem ->
				lineElem.span(lines[i])
			}
		}
	}

	private fun renderProgress(msg: StreamLogMsg, classified: List<ClassifiedLine>) {

		val info = NativeProgressInfo.from(msg.msg)
			?: run {
				console.warn("failed to parse progress info:", msg.msg)
				renderLine(msg, classified)
				return
			}

		// Same run as the bar already on screen: move that one. A new row per tick is what stacked
		// 57%, 60%, 62% as separate bars.
		if (logView.tryAdvanceProgress(info)) {
			return
		}

		val newBar = LogProgressBar(info)
		// pyp's own bars arrive on the made-up Progress level and so are never filtered, but a bar
		// this recognised in the text of an ordinary record belongs to that record's level
		val row = logView.addLine(recordLevel = logRecordLevelOf(msg.level)) { lineElem ->
			val timeStampText = msg.timestamp.timestampToString()
			lineElem.span(classes = setOf("timestamp")) {
				span(timeStampText)
				span(" ")
			}
			lineElem.add(newBar)
		}
		logView.rememberProgress(newBar, row)
	}

	/**
	 * Marks the stream on screen as finished.
	 *
	 * [connectionClosing] separates a job with nothing left to say, where the disconnect that follows is
	 * expected and should not be reported as a fault, from an array element that finished while the
	 * connection stays open so another element can still be selected.
	 */
	private fun end(connectionClosing: Boolean) {
		if (streamEnded) {
			return
		}
		val leftover = relionStitch.flush()
		if (leftover.isNotEmpty()) {
			// already released from the stitcher; pushing them again would hold the time prefix once more
			addMsgs(leftover, stitch = false)
		}
		streamEnded = true
		autoScroll.enabled = false
		if (connectionClosing) {
			websocketControl.suppressDisconnectedIndicator = true
		}
		updateStreamStatus()
	}

	/** The counterpart to [end], for switching from a finished element to one still running. */
	private fun beginLive() {
		streamEnded = false
		autoScroll.enabled = true
		websocketControl.suppressDisconnectedIndicator = false
		updateStreamStatus()
	}

	/**
	 * Applies one element's state: its output, its result, and the picker's bounds.
	 *
	 * Sent on connect and again after each switch, so this both starts and restarts the view.
	 * History may arrive as several [RealTimeS2C.StreamLogInit] frames; only the first of a
	 * handshake rebuilds the pane, and only [RealTimeS2C.StreamLogInit.last] finishes it.
	 */
	private fun applyInit(msgInit: RealTimeS2C.StreamLogInit) {

		if (!historyPending) {
			arrayId = msgInit.arrayId
			viewGeneration += 1
			onElementChange?.invoke(msgInit.arrayId)

			// the picker can only be built once the server has told us the array size
			val arraySize = msgInit.arraySize
			val elementArrayId = msgInit.arrayId
			if (arraySize != null && elementArrayId != null) {
				val picker = elementPicker
					?: LogArrayElementPicker(
						arraySize = arraySize,
						failedArrayIds = msgInit.failedArrayIds,
						initialArrayId = elementArrayId,
						loadNames = if (msgInit.elementsAreNamed) {
							{ Services.clusterJobs.arrayElementNames(this@LogStreamer.clusterJobId).names }
						} else {
							null
						},
					)
						.also { made ->
							made.onChange = { arrayId -> this@LogStreamer.switchElement(arrayId) }
							made.onFailedOnlyChange = { only ->
								failedOnly = only
								val id = arrayId
								if (id != null) {
									val generation = viewGeneration
									AppScope.launch {
										prepareSeries(id, generation)
									}
								}
							}
							elementPicker = made
							logView.addTrailingControl(made)
						}
				picker.showArrayId(elementArrayId)
				picker.setFailedArrayIds(msgInit.failedArrayIds)
			}

			relionStitch.clear()
			updateClusterJobResultGlyph(resultGlyphElem, msgInit.resultType, msgInit.exitCode)
			logView.clearLog()
			clearWaitingNotice()
			initHistory.clear()
			pendingLive.clear()
			pendingEnd = null
			formattedLineCount = 0
			lumpOrdinary = true
			selectedSeries = null
			pinnedSeries = null
			liveRing.clear()
			elementsAreNamed = msgInit.elementsAreNamed
			// A running named array may be a bundle. Hold its lines until the names say so, instead of
			// painting every series and then throwing them away.
			holdLive = msgInit.elementsAreNamed && msgInit.resultType == null
			keepLiveTail = false
			bundledElement = false
			if (msgInit.resultType == null) {
				beginLive()
			}
		}

		initHistory.addAll(msgInit.messages)
		// A finished element is about to be replaced by its output file. Painting the stream
		// first is a slow-motion replay of every tqdm tick Mongo still holds — IsoNet training
		// stored tens of thousands of them as WARNING. Keep the history only as a fallback if
		// that file is empty. A running bundle is held for the same reason: its history is every
		// series in the element, and only the tail belongs on screen.
		if (msgInit.resultType == null && !holdLive) {
			addMsgs(msgInit.messages)
		}
		historyPending = !msgInit.last

		if (!msgInit.last) {
			return
		}

		lumpOrdinary = false
		if (!holdLive && pendingLive.isNotEmpty()) {
			addMsgs(pendingLive)
			pendingLive.clear()
		}

		val endedEarly = pendingEnd
		pendingEnd = null

		// an element that already finished is not live, but its siblings may still be, so the stream is
		// only over for good when there is no other element to switch to
		if (endedEarly != null) {
			holdLive = false
			updateClusterJobResultGlyph(resultGlyphElem, endedEarly.resultType, endedEarly.exitCode)
			end(connectionClosing = elementPicker == null)
			showCompleteOutput(streamedHistory = initHistory.toList())
		} else if (msgInit.resultType == null) {
			beginLive()
			if (holdLive) {
				paintHeldTail()
			} else {
				showWaitingNotice()
			}
		} else {
			holdLive = false
			end(connectionClosing = elementPicker == null)
			showCompleteOutput(streamedHistory = initHistory.toList())
		}
	}

	/**
	 * Paints a running element's held history once we know if it is a bundle.
	 *
	 * A bundle keeps the last [LogView.maxNumFormattedLines] messages. Painting the rest and then
	 * dropping it still builds the page the cap exists to avoid.
	 */
	private fun paintHeldTail() {
		val generation = viewGeneration
		val element = arrayId
		val outputGen = ++outputGeneration
		AppScope.launch {
			if (element != null) {
				prepareSeries(element, generation)
			}
			if (generation != viewGeneration || outputGen != outputGeneration || streamEnded) {
				holdLive = false
				return@launch
			}
			val history = if (keepLiveTail) {
				initHistory.takeLast(LogView.maxNumFormattedLines)
			} else {
				initHistory.toList()
			}
			val live = pendingLive.toList()
			pendingLive.clear()
			holdLive = false
			// History of a single series is lumped past the formatting budget, the way it was when each
			// chunk was painted as it arrived. A bundle skips that and keeps a formatted tail instead.
			if (!keepLiveTail) {
				lumpOrdinary = true
				formattedLineCount = 0
			}
			if (history.isNotEmpty()) {
				noteLive(history)
				addMsgs(history)
			}
			lumpOrdinary = false
			if (live.isNotEmpty()) {
				noteLive(live)
				addMsgs(live)
			}
			if (!logView.hasLines) {
				showWaitingNotice()
			}
		}
	}

	/**
	 * Loads the names for [arrayId] and, when the element is a bundle, points the series picker at one
	 * of them. The last name is the default: a bundle runs its files in order, so a failure is at the end.
	 *
	 * Returns false when the view has moved on.
	 */
	private suspend fun prepareSeries(arrayId: Int, generation: Int): Boolean {
		val all = try {
			namesFor(arrayId)
		} catch (t: Throwable) {
			emptyList()
		}
		// Failed only lists the files that logged an error. The element's own exit code is one result
		// for every file in the bundle, so the menu would otherwise still offer the ones that did not.
		val names = if (failedOnly && all.size > 1) {
			try {
				errorNamesFor(arrayId)
			} catch (t: Throwable) {
				all
			}
		} else {
			all
		}
		if (generation != viewGeneration) {
			return false
		}
		bundledElement = all.size > 1
		keepLiveTail = bundledElement && !streamEnded
		if (!bundledElement) {
			seriesPicker?.visible = false
			return true
		}
		// A finished bundle opens one series file, the last one unless the user already chose. A running
		// bundle stays on the combined tail until they pick a name.
		if (streamEnded && selectedSeries !in all) {
			selectedSeries = all.last()
		}
		val shown = if (streamEnded) selectedSeries ?: all.last() else pinnedSeries
		val picker = seriesPicker
		if (picker == null) {
			val made = LogSeriesPicker(names, shown, includeLive = !streamEnded)
			made.onOpen = { flushSeriesPrefetch() }
			made.onChange = { name ->
				when {
					streamEnded && name != null -> {
						selectedSeries = name
						showCompleteOutput(streamedHistory = null)
					}
					!streamEnded && name == null -> returnToLiveTail()
					name != null -> {
						selectedSeries = name
						showPinnedSeries(name)
					}
				}
			}
			seriesPicker = made
			logView.addTrailingControl(made)
		} else {
			picker.visible = true
			picker.show(names, shown, includeLive = !streamEnded)
		}
		// The other files in this bundle, so a later pick does not wait on its own round trip.
		// Debounced: arrowing through elements must not start a read for every bundle gone past.
		scheduleSeriesPrefetch(arrayId, names, generation)
		return true
	}

	/** How many series files to keep. One bundle is about ten, so a few bundles fit. */
	private val seriesLogCacheMax = 40

	/** Past this, reading the bundle ahead costs more than waiting for the one file that was picked. */
	private val seriesPrefetchMax = 16

	/**
	 * One series file this pane has already read.
	 *
	 * A running file can still grow, so a copy taken while the bundle was live is not reused once
	 * the element has finished. A finished file does not change, and a pick paints that copy.
	 */
	private inner class SeriesLogCache {

		private val text = HashMap<String, String>()
		private val finished = HashMap<String, Boolean>()
		private val readAt = HashMap<String, Double>()
		private val order = ArrayDeque<String>()
		private val inflightWaiters = HashMap<String, MutableList<(String?, Throwable?) -> Unit>>()
		private val inflightFinished = HashMap<String, Boolean>()
		private val inflightToken = HashMap<String, Int>()
		private var nextToken = 0

		private fun key(arrayId: Int, name: String) = "$arrayId\u0000$name"

		/** [complete] rejects a copy read while the file was still being written. */
		fun cached(arrayId: Int, name: String, complete: Boolean): String? {
			val id = key(arrayId, name)
			val cachedText = text[id] ?: return null
			if (complete && finished[id] != true) {
				return null
			}
			order.remove(id)
			order.add(id)
			return cachedText
		}

		fun olderThan(arrayId: Int, name: String, ms: Double): Boolean {
			val at = readAt[key(arrayId, name)] ?: return true
			return Date.now() - at > ms
		}

		fun load(arrayId: Int, name: String, complete: Boolean, block: (String?, Throwable?) -> Unit) {
			cached(arrayId, name, complete)?.let {
				block(it, null)
				return
			}
			val id = key(arrayId, name)
			val waiters = inflightWaiters[id]
			val flightFinished = inflightFinished[id]
			// A snapshot already in flight is not the finished file. A finished read can serve either.
			if (waiters != null && flightFinished != null && (flightFinished || !complete)) {
				waiters.add(block)
				return
			}
			start(id, arrayId, name, complete, block)
		}

		/** A newer copy of a file that may still be growing. */
		fun reload(arrayId: Int, name: String, block: (String?, Throwable?) -> Unit) {
			val id = key(arrayId, name)
			val waiters = inflightWaiters[id]
			if (waiters != null && inflightFinished[id] == false) {
				waiters.add(block)
				return
			}
			start(id, arrayId, name, complete = false, block)
		}

		private fun start(
			id: String,
			arrayId: Int,
			name: String,
			complete: Boolean,
			block: (String?, Throwable?) -> Unit,
		) {
			val waiters = mutableListOf(block)
			val token = nextToken++
			// Leave a snapshot read in the map when this one is the finished file. Overwriting it
			// would drop the waiters of the read that is already on the wire.
			if (inflightFinished[id] != false || !complete) {
				inflightWaiters[id] = waiters
				inflightFinished[id] = complete
				inflightToken[id] = token
			}
			AppScope.launch {
				var failure: Throwable? = null
				val output = try {
					Services.clusterJobs.arrayLog(clusterJobId, arrayId, name).log
				} catch (t: Throwable) {
					failure = t
					null
				}
				if (failure == null && !output.isNullOrBlank()) {
					remember(id, output, complete)
				}
				if (inflightToken[id] == token) {
					inflightWaiters.remove(id)
					inflightFinished.remove(id)
					inflightToken.remove(id)
				}
				for (waiter in waiters) {
					waiter(output, failure)
				}
			}
		}

		private fun remember(id: String, value: String, complete: Boolean) {
			if (finished[id] == true && !complete) {
				return
			}
			if (id !in text) {
				order.add(id)
				while (order.size > seriesLogCacheMax) {
					val eldest = order.removeFirstOrNull() ?: break
					text.remove(eldest)
					finished.remove(eldest)
					readAt.remove(eldest)
				}
			}
			text[id] = value
			finished[id] = complete || finished[id] == true
			readAt[id] = Date.now()
		}
	}

	private val seriesLogs = SeriesLogCache()
	private var seriesPrefetchTimer: Int? = null
	private var seriesPrefetchGeneration: Int? = null
	private var pendingSeriesPrefetch: Triple<Int, List<String>, Int>? = null

	/**
	 * Reads this bundle's series files shortly after it is shown, and again as soon as the menu
	 * opens if that has not happened yet. A second call for the same element does not restart the wait,
	 * so choosing a name does not push the other files back.
	 */
	private fun scheduleSeriesPrefetch(arrayId: Int, names: List<String>, generation: Int) {
		// A bundle of ten is worth reading ahead. A bundle of a thousand is a thousand round trips
		// for files the reader has not asked for.
		if (names.size > seriesPrefetchMax) {
			return
		}
		if (seriesPrefetchGeneration == generation) {
			return
		}
		seriesPrefetchGeneration = generation
		pendingSeriesPrefetch = Triple(arrayId, names, generation)
		seriesPrefetchTimer?.let { window.clearTimeout(it) }
		seriesPrefetchTimer = window.setTimeout({
			flushSeriesPrefetch()
		}, 200)
	}

	private fun flushSeriesPrefetch() {
		seriesPrefetchTimer?.let { window.clearTimeout(it) }
		seriesPrefetchTimer = null
		val pending = pendingSeriesPrefetch ?: return
		pendingSeriesPrefetch = null
		val (arrayId, names, generation) = pending
		if (generation != viewGeneration || this.arrayId != arrayId) {
			return
		}
		val complete = streamEnded
		for (name in names) {
			seriesLogs.load(arrayId, name, complete) { _, _ -> }
		}
	}

	/** Keeps the latest live messages so a series file can be closed and the bundle tail put back. */
	private fun noteLive(messages: List<StreamLogMsg>) {
		if (!keepLiveTail || messages.isEmpty()) {
			return
		}
		liveRing.addAll(messages)
		while (liveRing.size > LogView.maxNumFormattedLines) {
			liveRing.removeFirstOrNull() ?: break
		}
	}

	/**
	 * Opens one series' own log while the bundle is still running.
	 *
	 * The file is written as that series runs, so a series that has already finished can be read
	 * before the rest of the bundle ends. Live lines keep collecting and are not drawn on top of it.
	 * A copy read when the bundle was shown paints immediately. The same formatted rows as a fetch.
	 */
	private fun showPinnedSeries(name: String) {
		pinnedSeries = name
		val generation = viewGeneration
		val element = arrayId ?: return
		val outputGen = ++outputGeneration
		val cached = seriesLogs.cached(element, name, complete = false)
		if (cached != null) {
			deliverSeries(name, cached, null, generation, outputGen)
			// The file may have grown since the copy was taken.
			if (!streamEnded && seriesLogs.olderThan(element, name, 2_000.0)) {
				seriesLogs.reload(element, name) { output, _ ->
					if (output.isNullOrBlank() || output == cached) {
						return@reload
					}
					deliverSeries(name, output, null, generation, outputGen)
				}
			}
			return
		}
		seriesLogs.load(element, name, complete = streamEnded) { output, failure ->
			deliverSeries(name, output, failure, generation, outputGen)
		}
	}

	private fun deliverSeries(
		name: String,
		output: String?,
		failure: Throwable?,
		generation: Int,
		outputGen: Int,
	) {
		if (generation != viewGeneration || outputGen != outputGeneration || pinnedSeries != name) {
			return
		}
		when {
			failure != null -> logView.errorMessage(failure)
			output.isNullOrBlank() -> logView.setLog("(This tilt series has not written a log yet.)")
			else -> {
				logView.setLog(output, collapsed = true)
				if (autoScroll.value) {
					scrollToBottom()
				}
			}
		}
	}

	/** Puts the combined live log back after a series file was opened. */
	private fun returnToLiveTail() {
		pinnedSeries = null
		outputGeneration += 1
		logView.clearLog()
		formattedLineCount = 0
		lumpOrdinary = false
		val replay = liveRing.toList()
		if (replay.isNotEmpty()) {
			addMsgs(replay)
		} else {
			showWaitingNotice()
		}
	}

	private suspend fun namesFor(arrayId: Int): List<String> {
		if (!elementsAreNamed) {
			return emptyList()
		}
		namesByElement[arrayId]?.let { return it }
		val names = Services.clusterJobs.seriesNames(clusterJobId, arrayId).names
		namesByElement[arrayId] = names
		return names
	}

	/** Files in [arrayId] whose log contains an error. Kept once the element has finished. */
	private suspend fun errorNamesFor(arrayId: Int): List<String> {
		if (streamEnded) {
			errorNamesByElement[arrayId]?.let { return it }
		}
		val names = Services.clusterJobs.seriesNames(clusterJobId, arrayId, errorsOnly = true).names
		if (streamEnded) {
			errorNamesByElement[arrayId] = names
		}
		return names
	}

	/**
	 * Replaces the view with the finished element's complete output file.
	 *
	 * The file is a superset of the stream: it also holds subprocess output, tracebacks and scheduler
	 * messages that never reach pyp's logger. But it is only written once the element ends, and stays
	 * empty when the element died before its result could be recorded. [streamedHistory] is the history
	 * replayed for this element, so an empty one says the pane has nothing in it, or null when what is
	 * on screen is this element's own live output.
	 *
	 * The log on screen stays there until the file arrives to replace it, rather than being cleared up
	 * front. The fetch is a round trip, and a pane emptied for the length of one takes the controls
	 * that describe the log with it - the level filter, the error and warning counters - which reflows
	 * the controls row, so stepping through an array's elements moved the arrows doing the stepping.
	 */
	private fun showCompleteOutput(streamedHistory: List<StreamLogMsg>?) {

		// The finished file replaces whatever series was pinned. Live lines must not keep being held aside.
		pinnedSeries = null
		val generation = viewGeneration
		val arrayId = arrayId
		val outputGen = ++outputGeneration

		AppScope.launch {

			if (arrayId != null && elementsAreNamed) {
				if (!prepareSeries(arrayId, generation)) {
					return@launch
				}
			}
			if (generation != viewGeneration || outputGen != outputGeneration) {
				return@launch
			}

			val series = if (bundledElement) selectedSeries else null
			if (arrayId != null && series != null) {
				seriesLogs.load(arrayId, series, complete = true) { output, failure ->
					if (generation != viewGeneration || outputGen != outputGeneration) {
						return@load
					}
					deliverFinished(output, failure, streamedHistory)
				}
				return@launch
			}

			// Only where there is nothing to read: over a log that is already up, the notice would just
			// push it down the pane and pull it back again when the fetch lands.
			val loading = if (logView.hasLines) {
				null
			} else {
				logView.showLoading("Loading output ...")
			}
			var failure: Throwable? = null
			val output = try {
				if (arrayId != null) {
					Services.clusterJobs.arrayLog(clusterJobId, arrayId, null).log
				} else {
					Services.clusterJobs.log(clusterJobId).log
				}
			} catch (t: Throwable) {
				failure = t
				null
			} finally {
				loading?.let { logView.remove(it) }
			}

			if (generation != viewGeneration || outputGen != outputGeneration) {
				return@launch
			}
			deliverFinished(output, failure, streamedHistory)
		}
	}

	private fun deliverFinished(output: String?, failure: Throwable?, streamedHistory: List<StreamLogMsg>?) {
		when {

			output != null && output.isNotBlank() -> {
				logView.setLog(output, collapsed = true)
				if (autoScroll.value) {
					scrollToBottom()
				}
			}

			// Live output is already on screen; a finished element whose file is missing still
			// has its stream history, which was not painted so the file could replace it.
			streamedHistory == null -> Unit

			streamedHistory.isNotEmpty() -> {
				if (!logView.hasLines) {
					addMsgs(streamedHistory)
				}
			}

			failure != null -> logView.errorMessage(failure)

			else -> logView.setLog(output, collapsed = true)
		}
	}

	private fun switchElement(arrayId: Int) {
		val output = output
			?: return
		AppScope.launch {
			try {
				output.sendMessage(RealTimeC2S.SwitchStreamLogElement(arrayId))
			} catch (t: Throwable) {
				// the connection went away, and the websocket control already shows that
			}
		}
	}

	val connector = WebsocketConnector(RealTimeServices.streamLog) { signaler, input, output ->

		this@LogStreamer.output = output
		historyPending = false
		pendingLive.clear()
		pendingEnd = null

		// tell the server we want to listen to this log, resuming the element we were on if we are
		// reconnecting, and letting the server choose if this is the first connect
		output.sendMessage(RealTimeC2S.ListenToStreamLog(clusterJobId, arrayId))

		// Nothing here assumes the init arrives before the first live record. The server registers its
		// listener before reading the history, so that a record arriving during the read is not lost,
		// which means a live record really can overtake the init.
		var initialized = false

		// An array job keeps listening even once this element has finished, because the picker can
		// still switch to another one. A job that is not an array has nothing left to say.
		for (msg in input.messages()) {
			when (msg) {

				// sent on connect, and again as the answer to each element switch
				is RealTimeS2C.StreamLogInit -> {
					applyInit(msg)
					if (historyPending) {
						continue
					}
					if (!initialized) {
						initialized = true
						signaler.connected()
					}
					// a finished job with no elements to switch between has nothing more to say, so
					// don't hold a socket open for it
					if (streamEnded && elementPicker == null) {
						break
					}
				}

				is RealTimeS2C.StreamLogMsgs ->
					// before the init, these are already covered by the history it replays, and after a
					// switch they may belong to the element we just left
					if (msg.arrayId == arrayId) {
						when {
							streamEnded -> Unit
							historyPending || !initialized || holdLive -> pendingLive.addAll(msg.messages)
							// a series file is on screen; keep the bundle's lines for when the user comes back
							pinnedSeries != null -> noteLive(msg.messages)
							else -> {
								noteLive(msg.messages)
								addMsgs(msg.messages)
							}
						}
					}

				is RealTimeS2C.StreamLogEnd ->
					// before the init, the init itself will report the result
					if (historyPending || !initialized) {
						pendingEnd = msg
					} else if (initialized) {
						updateClusterJobResultGlyph(resultGlyphElem, msg.resultType, msg.exitCode)
						val isArray = elementPicker != null
						end(connectionClosing = !isArray)
						// the output file has been written by now, so swap the stream for it; what is on
						// screen stays if that file turns out to be missing
						showCompleteOutput(streamedHistory = null)
						if (!isArray) {
							break
						}
					}

				else -> Unit
			}
		}
	}

	init {

		websocketControl = WebsocketControl(connector)

		// The control reports the connection as an icon at the end of the controls row, which is easy
		// to miss above a pane that is simply empty - and a pane that never filled is exactly where a
		// failed connection shows up. When there is nothing else on screen to read, it is the only
		// thing this view has to say, so it is said in the pane.
		val controlStateChange = connector.onStateChange
		connector.onStateChange = { state, t ->
			controlStateChange(state, t)
			if (state == WebsocketConnector.State.Disconnected && t != null && !logView.hasLines) {
				clearWaitingNotice()
				logView.errorMessage(t)
			}
		}

		logView.addControl(this@LogStreamer.autoScroll)
		logView.addTrailingControl(this@LogStreamer.resultGlyphElem)
		logView.addTrailingControl(this@LogStreamer.websocketControl)
		add(logView)

		// Connect once this streamer is in the document, but not from inside the render that put it
		// there. Starting in the constructor races the Cluster Queue popup - the socket opens before
		// the modal is shown, then Bootstrap's hide event tears it down - so the insert is the right
		// moment; the hook, however, runs in the middle of Snabbdom's patch, and everything [start]
		// does asks KVision to render again: the connection's first state change redraws its
		// indicator, and the waiting notice goes into the view. A render that begins inside a render
		// patches a tree whose elements the inner one has already replaced, so panels get rebuilt
		// rather than updated - and each rebuilt panel's own insert hook starts the cycle over, which
		// is a dock filling with copies of itself until the stack gives out. Queued instead, to run
		// once the patch that inserted this streamer is finished.
		addAfterInsertHook {
			if (!startPending) {
				startPending = true
				window.setTimeout({
					startPending = false
					start()
				}, 0)
			}
		}
	}

	/** Set while the insert hook has a [start] queued, so re-renders queue one rather than a pile. */
	private var startPending = false

	fun start() {
		if (connector.state == WebsocketConnector.State.Disconnected) {
			connector.connect()
		}
		// A pane with nothing in it says nothing about why. The stream's first answer can itself be
		// empty - a job that has not written anything yet sends an empty history - so an empty pane
		// is the normal look of a log that is working, and is indistinguishable from one that never
		// got going. Say which up front; [applyInit] takes this down when the log arrives.
		showWaitingNotice("Connecting to the log ...")
	}

	fun close() {
		clearWaitingNotice()
		connector.disconnect()
	}

	fun scrollToBottom() {
		logView.scrollToBottom()
	}
}


// https://docs.python.org/3/library/logging.html#logging-levels
enum class Level(val num: Int) {

	Critical(50),
	Error(40),
	Warning(30),
	Info(20),
	Debug(10),
	Trace(5),
	NotSet(0),

	/**
	 * Not a real logging level from python's `logging` library.
	 * This value is a made-up number shared only between pyp and micromon to indicate progress messages.
	 */
	Progress(-10);

	companion object {

		operator fun get(num: Int): Level =
			values()
				.firstOrNull { num >= it.num }
				?: NotSet
	}
}


/**
 * Progress from a tqdm or Relion log line: a green fill on a rounded track, with the percent reading
 * beside it rather than inside the fill.
 *
 * How far along it is the only thing the bar reports. It briefly also distinguished finished from
 * parked at 100%, through the jobs panel's sliding stripes, but that was more motion than a log line
 * wants; if that distinction is ever wanted back, `info.value >= info.max` is the test for it.
 */
class LogProgressBar(initialInfo: NativeProgressInfo) : Span(classes = setOf("tqdm-progress")) {

	var info: NativeProgressInfo = initialInfo
		set (value) {
			field = value
			update()
		}

	private val bar = Span(classes = setOf("bar"))
	private val percentLabel = Span(classes = setOf("percent"))
	private val timeElapsed = Span(classes = setOf("elapsed"))
	private val timeSep = Span("<")
	private val timeRemaining = Span(classes = setOf("remaining"))
	private val timesBox = Span(classes = setOf("times"))
	private val rate = Span(classes = setOf("value"))
	private val unit = Span(classes = setOf("unit"))
	private val rateBox = Span(classes = setOf("rate"))

	init {

		// Kotlin DSLs are dumb
		val me = this@LogProgressBar

		// layout the widget
		span(classes = setOf("box")) {
			add(me.bar)
		}
		add(me.percentLabel)
		timesBox.add(me.timeElapsed)
		timesBox.add(me.timeSep)
		timesBox.add(me.timeRemaining)
		add(timesBox)
		rateBox.add(me.rate)
		rateBox.add(me.unit)
		add(rateBox)

		update()
	}

	private fun update() {

		val percent = if (info.max > 0) {
			100.0*info.value.toDouble()/info.max.toDouble()
		} else {
			0.0
		}
		bar.width = percent.perc
		percentLabel.content = "${percent.toFixed(0)}%"

		timeElapsed.content = info.timeElapsed ?: "?"

		val showRemaining = info.family == NativeProgressInfo.Family.Tqdm
		timeSep.visible = showRemaining
		timeRemaining.visible = showRemaining
		if (showRemaining) {
			timeRemaining.content = info.timeRemaining ?: "?"
		}

		val showRate = info.family == NativeProgressInfo.Family.Tqdm
		rateBox.visible = showRate
		if (showRate) {
			// one fixed decimal, so the column does not jump between `1` and `19.96` as the rate moves
			rate.content = info.rate?.toFixed(1) ?: "?"
			unit.content = info.unit
		}

		// The same readings as text, for copying the log: the parts above are spaced apart by the CSS
		// and so run together when read off the page, and the bar itself is not text at all.
		setAttribute(LogView.copyTextAttr, buildString {
			append(percentLabel.content)
			append(' ')
			append(timeElapsed.content)
			if (showRemaining) {
				append('<')
				append(timeRemaining.content)
			}
			if (showRate) {
				append(' ')
				append(rate.content)
				append(' ')
				append(unit.content)
			}
		})
	}
}
