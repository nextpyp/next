package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Disclosure
import edu.duke.bartesaghi.micromon.disclosure
import io.kvision.html.Div
import io.kvision.html.span
import kotlin.js.Date


/** Top-level date branches for the dashboard running jobs panel. */
class RunningJobsPeriods {

	val rootElem = Div(classes = setOf("running-jobs-periods"))

	private val periodElems = HashMap<JobsTimePeriod, Disclosure>()

	fun periodFor(timestamp: Long): JobsTimePeriod =
		JobsTimePeriod.from(timestamp)

	fun ensurePeriod(period: JobsTimePeriod): Disclosure {
		val elem = periodElem(period)
		if (elem.parent == null) {
			rootElem.add(elem)
		}
		return elem
	}

	fun disclosedElem(period: JobsTimePeriod): Div =
		ensurePeriod(period).disclosedElem

	fun syncOpenPeriods() {
		val mostRecent = periodElems.keys
			.filter { periodElems[it]?.disclosedElem?.getChildren()?.isNotEmpty() == true }
			.minByOrNull { it.ordinal }
		for ((period, elem) in periodElems) {
			elem.open = period == mostRecent
		}
	}

	fun openPeriod(period: JobsTimePeriod) {
		ensurePeriod(period).open = true
	}

	fun removeIfEmpty(period: JobsTimePeriod) {
		val elem = periodElems[period] ?: return
		if (elem.disclosedElem.getChildren().isNotEmpty()) {
			return
		}
		rootElem.remove(elem)
		periodElems.remove(period)
	}

	fun isEmpty(): Boolean =
		rootElem.getChildren().isEmpty()

	fun clear() {
		rootElem.removeAll()
		periodElems.clear()
	}

	private fun periodElem(period: JobsTimePeriod): Disclosure =
		periodElems.getOrPut(period) {
			rootElem.disclosure(label = { span(period.display, classes = setOf("jobs-period-label")) }).apply {
				addCssClass("jobs-period")
				open = false
			}
		}
}
