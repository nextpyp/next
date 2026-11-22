package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.collapseProgress
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.carriageReturnTrimmer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import org.bson.Document
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger


object StreamLog {

	private val log = LoggerFactory.getLogger("StreamLog")

	/**
	 * Live records waiting to go out one websocket. Enough for a burst; a lagging tab drops
	 * the oldest lines rather than stalling pyp's `log` / `slurm_ended` RPCs. History stays in Mongo.
	 */
	private const val MAILBOX_CAPACITY = 512

	/**
	 * The element an untagged record is attributed to.
	 *
	 * A record arrives untagged when it came from a pyp old enough not to send an element id. That pyp
	 * only logged from element 1 in the first place, so element 1 is where those records belong.
	 */
	const val untaggedArrayId = 1

	/**
	 * Persists [msg], then offers it to live viewers without waiting for their websockets.
	 *
	 * The JSON-RPC `log` call shares a thread pool with `slurm_ended`. Awaiting a slow browser
	 * here used to delay job completion for every other RPC on that pool.
	 */
	fun add(clusterJobId: String, arrayId: Int?, msg: StreamLogMsg) {
		for (record in budget.admit(clusterJobId, arrayId, msg)) {
			store(clusterJobId, arrayId, record)
		}
	}

	private val budget = StreamLogBudget()

	private fun store(clusterJobId: String, arrayId: Int?, msg: StreamLogMsg) {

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

		for (listener in listenersFor(clusterJobId)) {
			if (listener.watches(arrayId)) {
				listener.offerMsg(msg)
			}
		}
	}

	/**
	 * Signals the end of one element's stream, or of the whole job's when [arrayId] is null.
	 *
	 * Matched exactly rather than through [Listener.watches], so that a viewer on element 1 is not also
	 * ended by the whole-job signal it would otherwise absorb through the untagged-record rule.
	 *
	 * Does not wait for websocket sends, so [edu.duke.bartesaghi.micromon.cluster.Cluster.ended]
	 * can finish the job even if a log tab is stalled.
	 */
	fun end(clusterJobId: String, arrayId: Int?, result: ClusterJob.Result) {
		budget.forget(clusterJobId, arrayId)
		for (listener in listenersFor(clusterJobId)) {
			if (listener.arrayId == arrayId) {
				listener.offerEnd(result)
			}
		}
	}

	/**
	 * Ends every stream for a job at once, whichever element each viewer happens to be watching.
	 *
	 * For a job that failed before the cluster ever took it: no element will run, so there is no
	 * per-element ending for a viewer to wait for, and waiting is what it would otherwise do.
	 */
	fun endAll(clusterJobId: String, result: ClusterJob.Result) {
		budget.forget(clusterJobId, null)
		for (listener in listenersFor(clusterJobId)) {
			listener.offerEnd(result)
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

	/**
	 * Walks collapsed history without materializing it, so the websocket can send it in chunks.
	 */
	suspend fun forEachCollapsed(clusterJobId: String, arrayId: Int?, action: suspend (StreamLogMsg) -> Unit) {
		val consume: suspend (Sequence<Document>) -> Unit = { cursor ->
			for (msg in cursor.collapsedMessages()) {
				action(msg)
			}
		}
		if (arrayId == null) {
			Database.instance.pypLog.getAllAsync(clusterJobId, consume)
		} else {
			Database.instance.pypLog.getElementAsync(
				clusterJobId,
				arrayId,
				alsoUntagged = arrayId == untaggedArrayId,
				consume
			)
		}
	}

	private fun collect(query: ((Sequence<Document>) -> Unit) -> Unit): List<StreamLogMsg> {

		val out = ArrayList<StreamLogMsg>()

		query { cursor ->
			cursor.collapsedMessages().forEach { out.add(it) }
		}

		return out
	}

	private fun Sequence<Document>.collapsedMessages(): Sequence<StreamLogMsg> =
		map { doc ->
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
				rewrite = { line, msg -> line.copy(msg = msg) },
				transformer = carriageReturnTrimmer(
					liner = { it.msg },
					factory = { line, msg -> line.copy(msg = msg) }
				)
			)


	// Concurrency: messages are dispatched from whatever thread pyp's JSON-RPC call landed on, and from
	// Cluster.ended, while websocket threads add and remove listeners. A plain HashMap of ArrayList
	// throws ConcurrentModificationException under exactly that load.
	private val listeners = ConcurrentHashMap<String,CopyOnWriteArrayList<Listener>>()

	private fun listenersFor(clusterJobId: String): List<Listener> =
		listeners[clusterJobId] ?: emptyList()

	sealed class Event {
		class Msg(val msg: StreamLogMsg) : Event()
		class End(val result: ClusterJob.Result) : Event()
	}

	class Listener(val clusterJobId: String) : AutoCloseable {

		/** Which array element this listener wants, or null for a job that is not an array. */
		@Volatile
		var arrayId: Int? = null

		private val events = Channel<Event>(MAILBOX_CAPACITY)
		private val dropped = AtomicInteger(0)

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

		internal fun offerMsg(msg: StreamLogMsg) {
			val sent = events.trySend(Event.Msg(msg))
			if (sent.isClosed) {
				return
			}
			if (sent.isFailure) {
				val n = dropped.incrementAndGet()
				if (n == 1 || n % 1000 == 0) {
					log.warn("stream log mailbox full for job {}, dropped {} live records", clusterJobId, n)
				}
			}
		}

		internal fun offerEnd(result: ClusterJob.Result) {
			val event = Event.End(result)
			if (events.trySend(event).isSuccess) {
				return
			}
			if (events.isClosedForSend) {
				return
			}
			// End must not be dropped when the mailbox is full of lines. Drop queued lines until it fits.
			repeat(MAILBOX_CAPACITY + 1) {
				if (events.tryReceive().isSuccess) {
					dropped.incrementAndGet()
				}
				if (events.trySend(event).isSuccess || events.isClosedForSend) {
					return
				}
			}
		}

		/** Already-queued event, or null. Used to batch a burst into one websocket frame. */
		internal fun poll(): Event? =
			events.tryReceive().getOrNull()

		/**
		 * Sends queued events until [close]. Run on the websocket coroutine, not the JSON-RPC one.
		 */
		suspend fun deliver(block: suspend (Event) -> Unit) {
			for (event in events) {
				try {
					block(event)
				} catch (t: CancellationException) {
					throw t
				} catch (t: Throwable) {
					log.warn("stream log listener send failed for job $clusterJobId", t)
				}
			}
		}

		override fun close() {
			events.close()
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
