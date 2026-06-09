package edu.duke.bartesaghi.micromon.components


/** Labeled toggle switch for log display options. */
fun LogFilterPill(
	value: Boolean,
	label: String,
	title: String,
): LabeledToggle =
	LabeledToggle(
		value = value,
		label = label,
		title = title,
		classes = setOf("log-filter-switch", "labeled-toggle"),
	)
