package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.collapseProgress
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.carriageReturnTrimmer
import org.bson.Document
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList


object StreamLog {

	private val log = LoggerFactory.getLogger("StreamLog")

	/**
	 * The element an untagged record is attributed to.
	 *
	 * A record arrives untagged when it came from a pyp old enough not to send an element id. That pyp
	 * only logged from element 1 in the first place, so element 1 is where those records belong.
	 */
	const val untaggedArrayId = 1

	suspend fun add(clusterJobId: String, arrayId: Int?, msg: StreamLogMsg) {

		// update the database
		Database.instance.pypLog.add(clusterJobId) {
			set("timestamp", msg.timestamp)
			set("level", msg.level)
			set("path", msg.path)
			set("line", msg.line)
			set("msg", msg.msg)
			// left off entirely when absent, so an untagged record is indistinguishable from an old one
			arrayId?.let { set("arrayId", it) }
		}

		// fire events
		for (listener in listenersFor(clusterJobId)) {
			if (listener.watches(arrayId)) {
				listener.fire("onMsg") { onMsg?.invoke(msg) }
			}
		}
	}

	/**
	 * Signals the end of one element's stream, or of the whole job's when [arrayId] is null.
	 *
	 * Matched exactly rather than through [Listener.watches], so that a viewer on element 1 is not also
	 * ended by the whole-job signal it would otherwise absorb through the untagged-record rule.
	 */
	suspend fun end(clusterJobId: String, arrayId: Int?, result: ClusterJob.Result) {

		// fire events
		for (listener in listenersFor(clusterJobId)) {
			if (listener.arrayId == arrayId) {
				listener.fire("onEnd") { onEnd?.invoke(result) }
			}
		}
	}

	/**
	 * Ends every stream for a job at once, whichever element each viewer happens to be watching.
	 *
	 * For a job that failed before the cluster ever took it: no element will run, so there is no
	 * per-element ending for a viewer to wait for, and waiting is what it would otherwise do.
	 */
	suspend fun endAll(clusterJobId: String, result: ClusterJob.Result) {
		for (listener in listenersFor(clusterJobId)) {
			listener.fire("onEnd") { onEnd?.invoke(result) }
		}
	}

	fun getAll(clusterJobId: String): List<StreamLogMsg> =
		collect { block ->
			Database.instance.pypLog.getAll(clusterJobId, block)
		}

	/** Reads one array element's history, so switching element does not show an empty pane. */
	fun getElement(clusterJobId: String, arrayId: Int): List<StreamLogMsg> =
		collect { block ->
			Database.instance.pypLog.getElement(
				clusterJobId,
				arrayId,
				alsoUntagged = arrayId == untaggedArrayId,
				block,
			)
		}

	private fun collect(query: ((Sequence<Document>) -> Unit) -> Unit): List<StreamLogMsg> {

		val out = ArrayList<StreamLogMsg>()

		query { cursor ->
			cursor
				.map { doc ->
					StreamLogMsg(
						timestamp = doc.getLong("timestamp"),
						level = doc.getInteger("level"),
						path = doc.getString("path"),
						line = doc.getInteger("line"),
						msg = doc.getString("msg")
					)
				}
				.collapseProgress(
					liner = { it.msg },
					transformer = carriageReturnTrimmer(
						liner = { it.msg },
						factory = { line, msg -> line.copy(msg = msg) }
					)
				)
				.forEach { out.add(it) }
		}

		return out
	}


	// Concurrency: messages are dispatched from whatever thread pyp's JSON-RPC call landed on, and from
	// Cluster.ended, while websocket threads add and remove listeners. A plain HashMap of ArrayList
	// throws ConcurrentModificationException under exactly that load.
	private val listeners = ConcurrentHashMap<String,CopyOnWriteArrayList<Listener>>()

	private fun listenersFor(clusterJobId: String): List<Listener> =
		listeners[clusterJobId] ?: emptyList()

	class Listener(val clusterJobId: String) : AutoCloseable {

		/** Which array element this listener wants, or null for a job that is not an array. */
		@Volatile
		var arrayId: Int? = null

		var onMsg: (suspend (StreamLogMsg) -> Unit)? = null
		var onEnd: (suspend (ClusterJob.Result) -> Unit)? = null

		/**
		 * Whether a record tagged [msgArrayId] belongs to the element this listener is watching.
		 *
		 * Untagged records go to element 1, see [untaggedArrayId]. A listener watching nothing in
		 * particular takes everything, which is the non-array case.
		 */
		fun watches(msgArrayId: Int?): Boolean =
			when {
				arrayId == null -> true
				msgArrayId == null -> arrayId == untaggedArrayId
				else -> arrayId == msgArrayId
			}

		/**
		 * Runs a callback with its failures contained.
		 *
		 * These fire from Cluster.ended, where an escaping exception abandons the rest of job
		 * completion and leaves the job displayed as failed. One broken websocket must not do that.
		 */
		internal suspend fun fire(name: String, block: suspend Listener.() -> Unit) {
			try {
				block()
			} catch (t: Throwable) {
				log.warn("stream log listener $name failed for job $clusterJobId", t)
			}
		}

		override fun close() {
			// compute rather than get-then-remove, so dropping the now-empty list cannot race with
			// someone registering for the same job and leave them orphaned in a detached list
			listeners.compute(clusterJobId) { _, list ->
				list?.apply { remove(this@Listener) }
					?.takeIf { it.isNotEmpty() }
			}
		}
	}

	fun addListener(clusterJobId: String, arrayId: Int?): Listener =
		Listener(clusterJobId).also { listener ->
			listener.arrayId = arrayId
			// the add happens inside compute so it cannot land in a list that close() is concurrently
			// dropping from the map, which would silently orphan this listener
			listeners.compute(clusterJobId) { _, list ->
				(list ?: CopyOnWriteArrayList()).apply { add(listener) }
			}
		}
}
