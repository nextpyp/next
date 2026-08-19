package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.*
import io.kvision.utils.perc
import js.Intl
import js.ansicolor.addAnsiContent
import js.ansicolor.stripAnsi
import kotlinext.js.jsObject
import kotlin.js.Date
import kotlin.math.abs


class LogStreamer(
	initialMsg: RealTimeC2S,
) : Div(classes = setOf("log-streamer")) {

	// keep the bottom of the log in view while streaming
	val autoScroll = LogFilterPill(
		value = true,
		label = "Follow",
		title = "Scroll to bottom on new messages",
	)

	var onEnd: (() -> Unit)? = null

	/** Called when live streaming starts or stops. */
	var onStreamLiveChange: ((Boolean) -> Unit)? = null

	/** True once the stream has finished (job completed or was already done when opened). */
	var streamEnded = false
		private set

	private var lastScrollTop: Double? = null
	private var lastMaxScrollTop: Double? = null

	private val logView = LogView()
	private var progressBar: LogProgressBar? = null
	private val resultGlyphElem = Span(classes = setOf("array-log-result"))
	private var websocketControl: WebsocketControl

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

	private fun addMsgs(messages: List<StreamLogMsg>) {

		batch {
			val msgIter = messages.iterator()
			var numFormattedLines = 0
			while (msgIter.hasNext()) {

				// stop formatting long logs after a few lines (when we're loading it all at once), to save browser resources
				if (numFormattedLines > LogView.maxNumFormattedLines) {
					logView.addRest(msgIter.asSequence().joinToString("\n") { msg ->

						val timestamp = msg.timestamp.timestampToString()
						val level = Level[msg.level].name.uppercase()
						val path = msg.path.stripAnsi()
						val line = msg.line

						"$timestamp [$level] $path:$line ${msg.msg}"
					})
					break
				}

				val msg = msgIter.next()

				// render the message metadata as, eg:
				// 2022-07-07 15:40:47 [<span style="color: #xxxxxx;">INFO</span>] <b>pyp/inout/utils/core.py</b>:22 | Retrieving .pyp_config.toml

				when {
					// pyp tqdm uses a dedicated Progress level; Relion bars arrive as ordinary INFO
					Level[msg.level] == Level.Progress || NativeProgressInfo.isProgress(msg.msg) ->
						renderProgress(msg)

					else -> renderLine(msg)
				}
				numFormattedLines += 1
			}
		}

		// apply auto scroll if needed
		if (autoScroll.value) {
			scrollToBottom()
		}
	}

	private fun renderLine(msg: StreamLogMsg) {

		// get the first line of the message and write the message header
		val iter = msg.msg.lineSequence().iterator()
		val firstLine = iter
			.takeIf { it.hasNext() }
			?.next()
			?: return

		val level = Level[msg.level]

		logView.addLine { lineElem ->
			val timeStampText = msg.timestamp.timestampToString()
			lineElem.span(classes = setOf("timestamp")) {
				span(timeStampText)
				span(" ")
			}
			lineElem.span("[")
			lineElem.span(level.name.uppercase()) {
				when (level) {
					Level.Critical,
					Level.Error -> 0xcc0000
					Level.Warning -> 0xcc6600
					Level.Info, -> 0x00cc00
					Level.Debug -> 0x007bff
					Level.Trace -> 0xcc00cc
					else -> null
				}?.let {
					colorHex = it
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
		for (line in iter) {
			logView.addLine { lineElem ->
				lineElem.span(line)
			}
		}
	}

	private fun renderProgress(msg: StreamLogMsg) {

		val info = NativeProgressInfo.from(msg.msg)
			?: run {
				console.warn("failed to parse progress info:", msg.msg)
				renderLine(msg)
				return
			}

		// see if the old progress bar matches
		val progressBar = progressBar
		if (progressBar?.info?.matches(info) == true) {

			// yup, we can re-use the old one
			progressBar.info = info

		} else {

			// nope, need to make a new one
			val newBar = LogProgressBar(info)
			this.progressBar = newBar
			logView.addLine { lineElem ->
				val timeStampText = msg.timestamp.timestampToString()
				lineElem.span(classes = setOf("timestamp")) {
					span(timeStampText)
					span(" ")
				}
				lineElem.add(newBar)
			}
		}
	}

	private fun end() {
		if (streamEnded) {
			return
		}
		streamEnded = true
		autoScroll.enabled = false
		websocketControl.suppressDisconnectedIndicator = true
		updateStreamStatus()
		onEnd?.invoke()
	}

	val connector = WebsocketConnector(RealTimeServices.streamLog) { signaler, input, output ->

		// tell the server we want to listen to this log
		output.sendMessage(initialMsg)

		// wait for the initial status
		val msgInit = input.receiveMessage<RealTimeS2C.StreamLogInit>()
		addMsgs(msgInit.messages)
		updateClusterJobResultGlyph(resultGlyphElem, msgInit.resultType, msgInit.exitCode)

		signaler.connected()

		// wait for responses from the server, if needed
		if (msgInit.resultType == null) {
			updateStreamStatus()
			for (msg in input.messages()) {
				when (msg) {
					is RealTimeS2C.StreamLogMsgs -> addMsgs(msg.messages)
					is RealTimeS2C.StreamLogEnd -> {
						updateClusterJobResultGlyph(resultGlyphElem, msg.resultType, msg.exitCode)
						end()
						break
					}
					else -> Unit
				}
			}
		} else {
			// otherwise, just end now
			end()
		}
	}

	init {

		websocketControl = WebsocketControl(connector)
		logView.addControl(this@LogStreamer.autoScroll)
		logView.addTrailingControl(this@LogStreamer.resultGlyphElem)
		logView.addTrailingControl(this@LogStreamer.websocketControl)
		add(logView)

		// actually start the streaming connection
		connector.connect()
	}

	fun close() {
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


class LogProgressBar(initialInfo: NativeProgressInfo) : Span(classes = setOf("tqdm-progress")) {

	var info: NativeProgressInfo = initialInfo
		set (value) {
			field = value
			update()
		}

	private val bar = Span(classes = setOf("bar"))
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
		bar.content = "${percent.toFixed(0)}%"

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
			rate.content = info.rate?.toString() ?: "?"
			unit.content = info.unit
		}
	}
}
