package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.onClick
import io.kvision.html.Button
import io.kvision.html.Span
import io.kvision.html.span


/**
 * Chooses which element of an array job to show the log for: a pair of arrows over the whole array, or
 * a dropdown over just the elements that failed when `Failed only` is on.
 *
 * The arrows are the same control the error and warning counters use, since they do the same job of
 * walking a list one at a time, and the label likewise reads position over total.
 *
 * The dropdown is rebuilt whenever the failed set changes, because it builds its menu items up front,
 * so it lives in a slot of its own that is shown or hidden rather than filled and emptied.
 */
class LogArrayElementPicker(
	private val arraySize: Int,
	failedArrayIds: List<Int>,
	initialArrayId: Int,
	/** How to look up what each element works on, or null for an array whose elements are not named. */
	loadNames: (suspend () -> List<List<String>>)? = null,
) : Span(classes = setOf("array-id-control")) {

	/** Fired when the user picks a different element, never for a re-pick of the current one. */
	var onChange: ((Int) -> Unit)? = null

	/** Fired when Failed only is switched, so a bundle's file menu can drop the files with no error. */
	var onFailedOnlyChange: ((Boolean) -> Unit)? = null

	var arrayId: Int = initialArrayId.coerceIn(1, arraySize)
		private set

	private var failedArrayIds: List<Int> = failedArrayIds

	private val failedOnly = LogFilterPill(
		value = false,
		label = "Failed only",
		title = failedOnlyTitle(failedArrayIds),
	)

	/** Which element is on screen, out of how many, eg `37/240`. */
	private val positionLabel = Span(classes = setOf("array-id-nav-label"))

	private val prevButton = Button(
		"",
		classes = setOf("array-id-nav-btn", "btn-primary-chip"),
	).apply {
		title = "Show the previous element"
		span(classes = setOf("fas", "fa-chevron-up")) {}
		onClick {
			this@LogArrayElementPicker.step(-1)
		}
	}

	private val nextButton = Button(
		"",
		classes = setOf("array-id-nav-btn", "btn-primary-chip"),
	).apply {
		title = "Show the next element"
		span(classes = setOf("fas", "fa-chevron-down")) {}
		onClick {
			this@LogArrayElementPicker.step(1)
		}
	}

	private val navSlot = Span(classes = setOf("array-id-nav")).apply {
		add(this@LogArrayElementPicker.positionLabel)
		add(this@LogArrayElementPicker.prevButton)
		add(this@LogArrayElementPicker.nextButton)
	}

	private val dropdownSlot = Span(classes = setOf("array-id-picker"))
	private var dropdown: LogArrayIdDropdown? = null

	private val totalLabel = Span(classes = setOf("array-id-total"))

	private val nameSearch = loadNames?.let { load ->
		LogArrayNameSearch(arraySize, load).apply {
			onPick = { arrayId ->
				// naming an element is a request for that one, so don't leave it hidden behind a filter
				this@LogArrayElementPicker.failedOnly.value = false
				this@LogArrayElementPicker.select(arrayId)
				this@LogArrayElementPicker.syncControls()
			}
		}
	}

	init {

		failedOnly.enabled = failedArrayIds.isNotEmpty()
		failedOnly.onChange = { only ->
			onFailedOnlyChange?.invoke(only)
			syncControls()
			select(selectedInVisibleControl())
		}

		add(failedOnly)
		add(navSlot)
		add(dropdownSlot)
		add(totalLabel)
		nameSearch?.let { add(it) }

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
		syncControls()
	}

	/** Walks to the neighbouring element, stopping at either end of the array rather than wrapping. */
	private fun step(delta: Int) {
		select((arrayId + delta).coerceIn(1, arraySize))
	}

	private fun select(arrayId: Int?) {
		val next = (arrayId ?: return).coerceIn(1, arraySize)
		if (next == this.arrayId) {
			return
		}
		this.arrayId = next
		syncControls()
		onChange?.invoke(next)
	}

	private fun selectedInVisibleControl(): Int? =
		if (failedOnly.value) {
			dropdown?.value
		} else {
			arrayId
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
		navSlot.visible = !onlyFailed
		dropdownSlot.visible = onlyFailed
		positionLabel.content = "$arrayId/$arraySize"
		prevButton.disabled = arrayId <= 1
		nextButton.disabled = arrayId >= arraySize
		// the arrows already say how many there are, so a total is only needed beside the dropdown
		totalLabel.visible = onlyFailed
		totalLabel.content = "of ${failedArrayIds.size}"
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
