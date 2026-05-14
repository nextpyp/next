package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.enabled
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.onEvent
import io.kvision.form.check.CheckBox
import io.kvision.form.check.CheckBoxStyle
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
	showPinButton: Boolean = false
) : Div(classes = setOf("log-streamer")) {

	// add scroll lock button, to keep the bottom of the log in view
	val autoScroll = CheckBox(
		value = true,
		label = "Scroll to bottom on new messages"
	).apply {
		style = CheckBoxStyle.PRIMARY
		addCssClass("auto-scroll")
	}

	private val resultType = Span(classes = setOf("result"))

	private fun setResultType(value: ClusterJobResultType?) {
		resultType.removeAll()
		resultType.span("Result: ")
		when (value) {
			ClusterJobResultType.Success -> "fas fa-check-circle"
			ClusterJobResultType.Failure -> "fas fa-exclamation-triangle"
			ClusterJobResultType.Canceled -> "fas fa-ban"
			null -> null
		}?.let {
			resultType.iconStyled(it, classes = setOf("icon"))
		}
		resultType.span(value?.name ?: "(none)")
	}

	private val exitCode = Span()

	private fun setExitCode(value: Int?) {
		exitCode.content = "Exit Code: ${value ?: "(none)"}"
	}

	val pinButton = Button(
		"", "fas fa-thumbtack",
		classes = setOf("pin-button")
	).apply {
		title = "Pin this log to keep it visible while also doing other things."
		onClick {
			onPin?.invoke()
		}
	}

	var onEnd: (() -> Unit)? = null
	var onPin: (() -> Unit)? = null

	private var lastScrollTop: Double? = null
	private var lastMaxScrollTop: Double? = null

	private val logView = LogView()
	private var progressBar: TQDMProgressBar? = null

	init {
		setResultType(null)
		setExitCode(null)

		autoScroll.onEvent {
			change = {
				if (autoScroll.value) {
					scrollToBottom()
				}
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
			// turn it back on (only the checkbox does).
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

				when (Level[msg.level]) {

					// use special rendering for progress lines
					Level.Progress -> renderProgress(msg)

					// otherwise, render the line as usual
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

		val info = TQDMProgressInfo.from(msg.msg)
			?: run {
				console.warn("failed to parse progress info:", msg.msg)
				return
			}

		// see if the old progress bar matches
		val progressBar = progressBar
		if (progressBar?.info?.matches(info) == true) {

			// yup, we can re-use the old one
			progressBar.info = info

		} else {

			// nope, need to make a new one
			val newBar = TQDMProgressBar(info)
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
		autoScroll.enabled = false
		onEnd?.invoke()
	}

	val connector = WebsocketConnector(RealTimeServices.streamLog) { signaler, input, output ->

		// tell the server we want to listen to this log
		output.sendMessage(initialMsg)

		// wait for the initial status
		val msgInit = input.receiveMessage<RealTimeS2C.StreamLogInit>()
		addMsgs(msgInit.messages)
		setResultType(msgInit.resultType)
		setExitCode(msgInit.exitCode)

		signaler.connected()

		// wait for responses from the server, if needed
		if (msgInit.resultType == null) {
			for (msg in input.messages()) {
				when (msg) {
					is RealTimeS2C.StreamLogMsgs -> addMsgs(msg.messages)
					is RealTimeS2C.StreamLogEnd -> {
						setResultType(msg.resultType)
						setExitCode(msg.exitCode)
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

		// layout the UI
		div(classes = setOf("header")) {
			add(this@LogStreamer.autoScroll)
			add(this@LogStreamer.resultType)
			add(this@LogStreamer.exitCode)
			span(classes = setOf("spacer"))
			add(WebsocketControl(this@LogStreamer.connector))
			if (showPinButton) {
				add(this@LogStreamer.pinButton)
			}
		}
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


private class TQDMProgressBar(initialInfo: TQDMProgressInfo) : Span(classes = setOf("tqdm-progress")) {

	var info: TQDMProgressInfo = initialInfo
		set (value) {
			field = value
			update()
		}

	private val bar = Span(classes = setOf("bar"))
	private val timeElapsed = Span(classes = setOf("elapsed"))
	private val timeRemaining = Span(classes = setOf("remaining"))
	private val rate = Span(classes = setOf("value"))
	private val unit = Span(classes = setOf("unit"))

	init {

		// Kotlin DSLs are dumb
		val me = this@TQDMProgressBar

		// layout the widget
		span(classes = setOf("box")) {
			add(me.bar)
		}
		span(classes = setOf("times")) {
			add(me.timeElapsed)
			span("<")
			add(me.timeRemaining)
		}
		span(classes = setOf("rate")) {
			add(me.rate)
			add(me.unit)
		}

		update()
	}

	private fun update() {

		val percent = 100.0*info.value.toDouble()/info.max.toDouble()
		bar.width = percent.perc
		bar.content = "${percent.toFixed(0)}%"

		timeElapsed.content = info.timeElapsed ?: "?"
		timeRemaining.content = info.timeRemaining ?: "?"

		rate.content = info.rate?.toString() ?: "?"
		unit.content = info.unit
	}
}
