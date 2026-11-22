package edu.duke.bartesaghi.micromon.services

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong


/**
 * Limits how much of each array element's live log is stored and streamed to the website.
 *
 * Every record pyp sends becomes a database document and a websocket message, and every viewer replays
 * all of them. A verbose program, logged whole or a line at a time, can send hundreds of megabytes
 * across a job array, which is more than a browser can show and more than the server should hold.
 *
 * Past [maxBytesPerElement], an element's DEBUG and INFO records are dropped, with one notice saying so.
 * Warnings, errors and progress always get through. A record longer than [maxBytesPerRecord] keeps only
 * its start and end. Nothing is lost from the job's output file, which is written separately.
 *
 * The counts live in memory, so after a restart a running element gets a fresh allowance.
 */
class StreamLogBudget(
	val maxBytesPerElement: Long = 2L * 1024 * 1024,
	val maxBytesPerRecord: Int = 256 * 1024
) {

	companion object {
		/** pyp's level for a progress bar, see `TQDMLogger` */
		const val progressLevel = -10
		/** python's `logging.WARNING` */
		const val warningLevel = 30
	}

	private class Usage {
		val bytes = AtomicLong(0)
		val noticed = AtomicBoolean(false)
	}

	private val usage = ConcurrentHashMap<String,Usage>()

	private fun key(clusterJobId: String, arrayId: Int?) =
		"$clusterJobId/${arrayId ?: ""}"

	/**
	 * Which records to store and stream in place of [msg]: none, the record itself (shortened if
	 * needed), or a notice that the element's allowance has run out.
	 */
	fun admit(clusterJobId: String, arrayId: Int?, msg: StreamLogMsg): List<StreamLogMsg> {

		val record = shorten(msg)
		val size = record.msg.length.toLong()
		val element = usage.computeIfAbsent(key(clusterJobId, arrayId)) { Usage() }

		val alwaysShown = record.level == progressLevel || record.level >= warningLevel
		if (alwaysShown) {
			element.bytes.addAndGet(size)
			return listOf(record)
		}

		// the room is claimed before checking it, so concurrent records cannot all squeeze into the last gap
		val used = element.bytes.addAndGet(size)
		if (used <= maxBytesPerElement) {
			return listOf(record)
		}
		element.bytes.addAndGet(-size)

		return if (element.noticed.compareAndSet(false, true)) {
			listOf(StreamLogMsg(
				timestamp = record.timestamp,
				level = warningLevel,
				path = "",
				line = 0,
				msg = "This log has passed ${maxBytesPerElement/(1024*1024)} MiB, so the rest of its DEBUG and INFO"
					+ " lines are not shown here. Warnings and errors still are, and the complete output is in"
					+ " the job's log once it finishes."
			))
		} else {
			emptyList()
		}
	}

	private fun shorten(msg: StreamLogMsg): StreamLogMsg {
		if (msg.msg.length <= maxBytesPerRecord) {
			return msg
		}
		val headChars = maxBytesPerRecord/4
		val tailChars = maxBytesPerRecord - headChars
		val omitted = msg.msg.length - headChars - tailChars
		return msg.copy(msg = msg.msg.take(headChars)
			+ "\n[... $omitted characters left out here ...]\n"
			+ msg.msg.takeLast(tailChars)
		)
	}

	/** Forgets one element, or every element of the job when [arrayId] is null. */
	fun forget(clusterJobId: String, arrayId: Int?) {
		if (arrayId != null) {
			usage.remove(key(clusterJobId, arrayId))
		} else {
			val prefix = "$clusterJobId/"
			usage.keys.removeIf { it.startsWith(prefix) }
		}
	}
}
