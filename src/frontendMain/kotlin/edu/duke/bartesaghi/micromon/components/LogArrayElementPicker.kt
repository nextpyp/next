package edu.duke.bartesaghi.micromon.components

import io.kvision.core.onEvent
import io.kvision.form.spinner.SpinnerInput
import io.kvision.html.Span


/**
 * Chooses which element of an array job to show the log for: a spinner over the whole array, or a
 * dropdown over just the elements that failed when `Failed only` is on.
 *
 * Both controls stay mounted and are shown or hidden rather than swapped into a shared slot, because
 * detaching the spinner leaves TouchSpin's up/down buttons behind in the DOM (see js/touchspin.kt).
 */
class LogArrayElementPicker(
	private val arraySize: Int,
	failedArrayIds: List<Int>,
	initialArrayId: Int,
) : Span(classes = setOf("array-id-control")) {

	/** Fired when the user picks a different element, never for a re-pick of the current one. */
	var onChange: ((Int) -> Unit)? = null

	var arrayId: Int = initialArrayId.coerceIn(1, arraySize)
		private set

	private var failedArrayIds: List<Int> = failedArrayIds

	private val failedOnly = LogFilterPill(
		value = false,
		label = "Failed only",
		title = failedOnlyTitle(failedArrayIds),
	)

	private val spinner = SpinnerInput(
		value = arrayId,
		min = 1,
		max = arraySize,
	)

	private val spinnerSlot = Span(classes = setOf("array-id-picker"))

	/** Rebuilt when the failed set changes, since the dropdown builds its menu items up front. */
	private val dropdownSlot = Span(classes = setOf("array-id-picker"))
	private var dropdown: LogArrayIdDropdown? = null

	private val totalLabel = Span(classes = setOf("array-id-total"))

	init {

		failedOnly.enabled = failedArrayIds.isNotEmpty()
		failedOnly.onChange = {
			syncControls()
			select(selectedInVisibleControl())
		}

		spinner.onEvent {
			change = {
				if (!this@LogArrayElementPicker.failedOnly.value) {
					this@LogArrayElementPicker.spinner.value
						?.toInt()
						?.let { this@LogArrayElementPicker.select(it) }
				}
			}
		}

		spinnerSlot.add(spinner)
		add(failedOnly)
		add(spinnerSlot)
		add(dropdownSlot)
		add(totalLabel)

		rebuildDropdown()
		syncControls()
	}

	/** Refreshes the failed set, which keeps growing while an array runs. */
	fun setFailedArrayIds(ids: List<Int>) {
		if (ids == failedArrayIds) {
			return
		}
		failedArrayIds = ids
		failedOnly.enabled = ids.isNotEmpty()
		failedOnly.title = failedOnlyTitle(ids)
		if (ids.isEmpty()) {
			// nothing left to pick from, so don't leave the user stuck in an empty dropdown
			failedOnly.value = false
		}
		rebuildDropdown()
		syncControls()
	}

	/**
	 * Moves the picker to [arrayId] without firing [onChange].
	 *
	 * For following the server: it decides which element a new connection starts on, and the controls
	 * should agree with what is actually on screen.
	 */
	fun showArrayId(arrayId: Int) {
		this.arrayId = arrayId.coerceIn(1, arraySize)
		spinner.value = this.arrayId
		syncControls()
	}

	private fun select(arrayId: Int?) {
		val next = (arrayId ?: return).coerceIn(1, arraySize)
		if (next == this.arrayId) {
			return
		}
		this.arrayId = next
		spinner.value = next
		onChange?.invoke(next)
	}

	private fun selectedInVisibleControl(): Int? =
		if (failedOnly.value) {
			dropdown?.value
		} else {
			spinner.value?.toInt()
		}

	private fun rebuildDropdown() {
		dropdownSlot.removeAll()
		dropdown = LogArrayIdDropdown(failedArrayIds, arrayId)
			.also { made ->
				made.onChange = { this@LogArrayElementPicker.select(it) }
				dropdownSlot.add(made)
			}
	}

	private fun syncControls() {
		val onlyFailed = failedOnly.value
		spinnerSlot.visible = !onlyFailed
		dropdownSlot.visible = onlyFailed
		totalLabel.content =
			if (onlyFailed) {
				"of ${failedArrayIds.size}"
			} else {
				"of $arraySize"
			}
	}

	private fun failedOnlyTitle(ids: List<Int>): String {
		val failuresMsg = when (val num = ids.size) {
			0 -> "no failures"
			1 -> "$num failure"
			else -> "$num failures"
		}
		return "Show only failed elements ($failuresMsg)"
	}
}
