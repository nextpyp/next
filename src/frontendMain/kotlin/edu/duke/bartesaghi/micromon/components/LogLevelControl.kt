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
 */
class LogLevelControl(
	value: LogLevelFilter = LogLevelFilter.default,
) : Span(classes = setOf("log-level-control")) {

	var onChange: (LogLevelFilter) -> Unit = {}

	var value: LogLevelFilter = value
		private set

	private val valueLabel = Span(classes = setOf("log-level-value"))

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
		LogLevelFilter.values().map { level ->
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
		if (level == value) {
			return
		}
		value = level
		syncUi()
		onChange(level)
	}

	private fun syncUi() {
		val elem = valueLabel.getHTMLElement()
			?: return
		elem.textContent = value.label
		for (level in LogLevelFilter.values()) {
			if (level == value) {
				elem.classList.add(levelClassname(level))
			} else {
				elem.classList.remove(levelClassname(level))
			}
		}
	}

	private fun levelClassname(level: LogLevelFilter): String =
		"log-level-option-${level.id}"
}
