package edu.duke.bartesaghi.micromon.components

import io.kvision.moment.Moment
import kotlinext.js.jsObject
import kotlin.js.Date


/** Time buckets used to group jobs and runs in the Jobs/Run panel and running sidebars. */
enum class JobsTimePeriod(val display: String) {

	Future("The Future"),
	Today("Today"),
	Yesterday("Yesterday"),
	ThisWeek("This Week"),
	LastWeek("Last Week"),
	Older("Older");

	fun range(now: Date): IntRange =
		when (this) {
			Future -> unixInt(Moment(now).startOf("day").add(1, "day")) until Int.MAX_VALUE
			Today -> unixInt(Moment(now).startOf("day")) until unixInt(Moment(now).startOf("day").add(1, "day"))
			Yesterday -> unixInt(Moment(now).startOf("day").subtract(1, "days")) until unixInt(Moment(now).startOf("day"))
			ThisWeek -> unixInt(Moment(now).startOf("week")) until unixInt(Moment(now).startOf("week").add(1, "weeks"))
			LastWeek -> unixInt(Moment(now).startOf("week").subtract(1, "weeks")) until unixInt(Moment(now).startOf("week"))
			Older -> 0 until unixInt(Moment(now).startOf("week"))
		}

	companion object {

		private fun unixInt(thing: dynamic): Int =
			(thing.unix() as Number).toInt()

		fun from(now: Date, timestamp: Date): JobsTimePeriod =
			values()
				.firstOrNull { unixInt(Moment(timestamp)) in it.range(now) }
				?: Future

		fun from(timestamp: Long, now: Date = Date()): JobsTimePeriod =
			from(now, Date(timestamp))

		fun formatStartMeta(period: JobsTimePeriod, startDate: Date): String {
			val timeStr = startDate.toLocaleTimeString(options = jsObject {
				asDynamic().timeStyle = "short"
			})
			return when (period) {
				Today,
				Yesterday -> timeStr

				ThisWeek -> startDate.toLocaleDateString(options = jsObject {
					weekday = "long"
				}) + ", " + timeStr

				else -> startDate.toLocaleDateString(options = jsObject {
					asDynamic().dateStyle = "medium"
				}) + ", " + timeStr
			}
		}
	}
}
