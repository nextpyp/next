package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Identified
import edu.duke.bartesaghi.micromon.LogRecordLevel
import edu.duke.bartesaghi.micromon.onClick
import io.kvision.html.Button
import io.kvision.html.Span
import io.kvision.html.span
import js.getHTMLElement


/**
 * How chatty a log should be: a floor on record level, not a choice of one level.
 *
 * Reading a log means reading it in context, so Debug shows the ordinary output too and Trace shows
 * all of it - the same way `--log-level` works everywhere else. Picking out DEBUG records on their
 * own would leave the ones that matter without the INFO lines that say what pyp was doing at the
 * time.
 *
 * Problems are not filtered: an error or a warning stays visible whatever level it was logged at
 * (see `LogView.LineElem.setRecordLevel`).
 *
 * Declared in order of chattiness, which the comparisons in [LogLevelChoice] rely on.
 */
enum class LogLevelFilter(
	override val id: String,
	val label: String,
) : Identified {

	Info("info", "Info"),
	Debug("debug", "Debug"),
	Trace("trace", "Trace"),
	;

	/** Whether records at [level] are shown. */
	fun shows(level: LogRecordLevel): Boolean =
		when (level) {
			LogRecordLevel.Other -> true
			LogRecordLevel.Debug -> this != Info
			LogRecordLevel.Trace -> this == Trace
		}

	companion object {

		val default = Info

		/** The level that reveals records at [level], or null for the records no level hides. */
		fun of(level: LogRecordLevel): LogLevelFilter? =
			when (level) {
				LogRecordLevel.Debug -> Debug
				LogRecordLevel.Trace -> Trace
				LogRecordLevel.Other -> null
			}
	}
}


/**
 * The level the reader has asked for, against the levels the log in front of them actually has.
 *
 * Not every log can answer for every level: pyp only began recording DEBUG and TRACE at all part way
 * through its life, and a job that ran at INFO has nothing else to reveal whenever it ran. Offering
 * the levels regardless gave a menu whose entries did nothing, which reads as the filter being broken
 * rather than as the log having no more to say.
 *
 * The ask is kept apart from what is in force because it outlives the log: a reader who wants TRACE
 * still wants it when they move from an old log that cannot show it to a new one that can. So a log
 * narrows what is in force without touching what was asked for.
 *
 * Which levels a log has is learned from the log itself, one row at a time, rather than from the
 * `slurm_verbose_level` it ran with. Both of the ways a log reaches the screen already work out every
 * line's record level for their own reasons, so this costs nothing to know, and it stays right for the
 * jobs whose recorded level and actual output disagree - which is all of them since pyp started
 * logging at TRACE whenever it runs under the website.
 */
class LogLevelChoice(preference: LogLevelFilter = LogLevelFilter.default) {

	/** What the reader last asked for, which can be more than this log has. */
	var preference: LogLevelFilter = preference
		private set

	/**
	 * The levels this log has rows at.
	 *
	 * Ordinary output is always in here: it is the one thing no level hides, so there is always
	 * something for the scale to start from.
	 */
	private val available = mutableSetOf(LogLevelFilter.default)

	/** The level in force: what was asked for, or as much of it as this log can show. */
	var value: LogLevelFilter = LogLevelFilter.default
		private set

	/** The levels worth putting in the menu, in order. */
	val options: List<LogLevelFilter>
		get() = LogLevelFilter.values().filter { it in available }

	/** Whether there is anything here to choose between, ie whether to show the control at all. */
	val hasChoice: Boolean
		get() = available.size > 1

	/**
	 * Notes a row that a level could hide, so that level can be offered.
	 *
	 * Returns whether this told us anything new, since what a log has only becomes known as it
	 * arrives: a stream can be several screens in before its first DEBUG record.
	 */
	fun noteRecords(level: LogRecordLevel): Boolean {
		val filter = LogLevelFilter.of(level)
			?: return false
		if (!available.add(filter)) {
			return false
		}
		updateValue()
		return true
	}

	/** Starts on another log, whose levels have to be learned over again. */
	fun forgetRecords() {
		available.clear()
		available.add(LogLevelFilter.default)
		updateValue()
	}

	fun pick(level: LogLevelFilter) {
		preference = level
		updateValue()
	}

	private fun updateValue() {
		// as much of what was asked for as this log can show
		value = LogLevelFilter.values()
			.lastOrNull { it <= preference && it in available }
			?: LogLevelFilter.default
	}
}


/**
 * Picks how much of a log to show: ordinary output on its own, or DEBUG or TRACE as well.
 *
 * A single choice rather than the two switches this replaces, since the levels are a scale and the
 * combinations the switches allowed - TRACE without DEBUG - are not worth asking about.
 *
 * Each level is drawn in the colour its `[LEVEL]` token has in the log, on the button as well as in
 * the menu, so the button says which level is on without needing a second label for it.
 *
 * Only the levels the log has records at are offered, and a log with none of them hides the control
 * altogether - see [LogLevelChoice]. So this appears as a log turns out to have more to say, which for
 * a stream can be part way through it.
 */
class LogLevelControl(
	preference: LogLevelFilter = LogLevelFilter.default,
) : Span(classes = setOf("log-level-control")) {

	/** Called with the level now in force, whenever it changes. */
	var onChange: (LogLevelFilter) -> Unit = {}

	/** Called when the reader picks a level, ie when the standing choice changes rather than the log. */
	var onPick: (LogLevelFilter) -> Unit = {}

	private val choice = LogLevelChoice(preference)

	val value: LogLevelFilter
		get() = choice.value

	private val valueLabel = Span(
		content = preference.label,
		classes = setOf("log-level-value", "log-level-option-${preference.id}"),
	).also { label ->
		// the letters and their colour have to be in the first vnode. Putting the colour on in the
		// insert hook fades "Info" from the button's own text colour.
		label.setStyle("transition", "none")
		label.setStyle("color", preference.cssColor())
	}

	private val button = Button(
		"",
		classes = setOf("log-level-btn", "btn-primary-chip"),
	).apply {
		title = "Choose how much of the log to show"
		// a level name on its own would not say that it is a filter, and this row is all icons
		span(classes = setOf("fas", "fa-filter", "log-level-icon")) {}
		add(this@LogLevelControl.valueLabel)
		span(classes = setOf("fas", "fa-caret-down", "log-level-caret")) {}
	}

	init {
		add(button)
		// a log with nothing but ordinary output has nothing to choose between
		visible = choice.hasChoice
		// Written to the element rather than set as the widget's content, because KVision rebuilds and
		// diffs the virtual DOM of the whole page for either, and the page this sits on is a log of
		// tens of thousands of lines. The hook covers the first render as well as any remount.
		valueLabel.addAfterInsertHook {
			syncUi()
		}
		button.onClick { event ->
			// the menu dismisses itself on any click outside it, so this one must not reach the document
			event.stopPropagation()
			val anchor = button.getHTMLElement()
				?: return@onClick
			RowActionsMenu.toggleCheckMenu(anchor) { menuItems() }
		}
	}

	private fun menuItems(): List<RowActionsMenu.Item> =
		choice.options.map { level ->
			RowActionsMenu.Item(
				label = level.label,
				checked = level == value,
				labelClass = levelClassname(level),
				onClick = {
					// one choice, so there is nothing left to pick once it has been made
					RowActionsMenu.closeOpen()
					select(level)
				},
			)
		}

	private fun select(level: LogLevelFilter) {
		if (level == choice.preference) {
			return
		}
		val before = value
		choice.pick(level)
		onPick(level)
		sync(before)
	}

	/**
	 * Notes a row of the log that a level could hide, which is how the levels on offer are decided.
	 *
	 * Cheap enough to call per line: all it does past the first row of a level is fail to add to a set
	 * of three.
	 */
	fun noteRecords(level: LogRecordLevel) {
		val before = value
		if (!choice.noteRecords(level)) {
			return
		}
		sync(before)
	}

	/** Starts on another log, whose levels have to be learned over again. */
	fun forgetRecords() {
		val before = value
		choice.forgetRecords()
		sync(before)
	}

	/** Puts the control, and the log behind it, back in step with the choice. */
	private fun sync(before: LogLevelFilter) {
		visible = choice.hasChoice
		syncUi()
		if (value != before) {
			onChange(value)
		}
	}

	private fun syncUi() {
		val elem = valueLabel.getHTMLElement()
			?: return
		elem.style.setProperty("transition", "none", "important")
		elem.style.setProperty("color", value.cssColor(), "important")
		elem.textContent = value.label
		for (level in LogLevelFilter.values()) {
			if (level == value) {
				elem.classList.add(levelClassname(level))
			} else {
				elem.classList.remove(levelClassname(level))
			}
		}
	}

	private fun LogLevelFilter.cssColor(): String =
		when (this) {
			LogLevelFilter.Info -> "#00cc00"
			LogLevelFilter.Debug -> "#007bff"
			LogLevelFilter.Trace -> "#cc00cc"
		}

	private fun levelClassname(level: LogLevelFilter): String =
		"log-level-option-${level.id}"
}
