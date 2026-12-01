package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.PerfProbe
import edu.duke.bartesaghi.micromon.SignInExpiry
import edu.duke.bartesaghi.micromon.reportError
import edu.duke.bartesaghi.micromon.sendMessage
import io.kvision.remote.*
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.*
import kotlinx.coroutines.selects.SelectClause1
import kotlinx.coroutines.selects.SelectClause2
import org.w3c.dom.events.Event
import kotlin.js.Date


/**
 * Manages websocket connections.
 *
 * Allows:
 *   connecting to servers
 *   disconnecting connections
 *   noticing when a connection is lost, so the state never claims to be connected when it isn't
 *   re-connecting after a lost connection, automatically when [autoReconnect] is on
 *
 * [block] runs once per connection, so with [autoReconnect] it must rebuild its state
 * from the first messages the server sends, rather than assume it starts from nothing.
 */
class WebsocketConnector(
	val path: String,
	/**
	 * Connect again by itself whenever the connection ends for any reason other than a call to disconnect().
	 * Also turns on the check for connections that died without telling the browser.
	 */
	val autoReconnect: Boolean = false,
	val block: suspend (Signaler, ReceiveChannel<String>, SendChannel<String>) -> Unit,
) {

	/**
	 * Used to signal connctioon events during message processing
	 */
	interface Signaler {
		/**
		 * Call after the initlial setup message processing is complete,
		 * but before moving on to the passive listenening phase of the connection.
		 */
		fun connected()
	}

	enum class State {
		Connecting,
		Connected,
		Disconnecting,
		Disconnected
	}

	var state: State = State.Disconnected
		private set

	/**
	 * True from the moment a connection is lost until the next one is established,
	 * while this connector is going to connect again by itself.
	 */
	var reconnecting: Boolean = false
		private set

	var onStateChange: (State, Throwable?) -> Unit = { _, _ -> }

	private var disconnector: (() -> Unit)? = null
	private var connectingJob: Job? = null
	private var keeper: KeeperOfTheAlive? = null

	/** Counts connection attempts, so a connection that was already replaced can't change the state when it ends. */
	private var epoch = 0
	/** True once disconnect() was called, until the next connect(): nobody is waiting on this connection any more. */
	var closedByCaller = false
		private set
	/** True when the last connection was closed because the tab sat idle for [TIMEOUT_SECONDS]. */
	var closedForIdle = false
		private set
	/** When the next automatic attempt to connect starts (Date.now() milliseconds), while one is scheduled. */
	var nextAttemptAt: Double? = null
		private set
	private var reconnectTimer: Int? = null
	private var reconnectDelayMs = RECONNECT_MIN_MS
	private var connectedAt: Double? = null
	private var visibilityListener: ((Event) -> Unit)? = null

	fun connect() {

		if (state != State.Disconnected) {
			return
		}

		// build the websocket url from the path
		val url = run {
			val proto = when (window.location.protocol) {
				"https:" -> "wss"
				else -> "ws"
			}
			val port = when (window.location.port) {
				"" -> ""
				else -> ":${window.location.port}"
			}
			val path = if (path.startsWith("/")) {
				path.substring(1)
			} else {
				throw Error("websocket paths should be absolute, not: $path")
			}
			"$proto://${window.location.hostname}$port/$path"
		}

		closedByCaller = false
		closedForIdle = false
		connectedAt = null
		cancelReconnectTimer()
		watchVisibility()
		epoch += 1
		val myEpoch = epoch
		changeState(State.Connecting, null)

		// launch the connection coroutine
		// but keep track of the job so we can cancel it
		connectingJob = AppScope.launch {

			var error: Throwable? = null
			var cleanup: (() -> Unit)? = null

			try {

				// open the websocket connection
				// NOTE: KVision keeps trying until the server answers, so this waits out a server restart
				val socket = Socket()
				socket.connect(url)

				val output = Channel<String>()
				val input = Channel<String>()

				// closes everything this connection owns, so anything waiting on it finds out it's over
				// safe to call more than once
				var keeperOrNull: KeeperOfTheAlive? = null
				val closeAll: () -> Unit = {
					keeperOrNull?.stop()
					try {
						if (!socket.isClosed()) {
							socket.close()
						}
					} catch (t: Throwable) {
						// the socket is unusable either way
					}
					output.close()
					input.close()
				}
				cleanup = closeAll

				// start the keep-alive function
				val keeper = KeeperOfTheAlive(output, input, closeAll)
				keeperOrNull = keeper
				if (epoch == myEpoch) {
					this@WebsocketConnector.keeper = keeper
					// websocket is live, wire up the disconnector
					disconnector = closeAll
				}

				// route outgoing messages from the output channel to the websocket connnection
				AppScope.launch {
					try {
						for (str in output) {
							socket.send(str)
						}
					} catch (ex: SocketClosedException) {
						// the connection is gone
					} finally {
						// a write that fails means the connection is over, so tell the reading side too
						closeAll()
					}
				}

				// route incoming messages from the websocket connection to the input channel
				AppScope.launch {
					try {
						while (true) {
							val str = socket.receive()
							keeper.received(str)
							PerfProbe.message(str)
							input.send(str)
						}
					} catch (ex: SocketClosedException) {
						// the connection is gone
					} catch (ex: ClosedSendChannelException) {
						// we closed the connection ourselves
					} finally {
						// closing the input channel is what ends the caller's message loop:
						// without it the caller waits forever on a connection that no longer exists
						closeAll()
					}
				}

				// make the signaller for the caller to use
				val signaler = object : Signaler {

					override fun connected() {
						if (epoch != myEpoch) {
							return
						}
						connectedAt = Date.now()
						reconnecting = false
						changeState(State.Connected)
					}
				}

				// the connection is ready, give it to the caller
				// but send the wrapped channels so we can monitor activity
				block(signaler, keeper.watchedInput, keeper.watchedOutput)

			} catch (ex: CancellationException) {

				// KVision throws this exception to cancel the coroutine when the connection is closed
				// it's safe to ignore

			} catch (t: Throwable) {

				// disconnected with an error
				error = t

			} catch (d: dynamic) {

				error = Error("websocket connection to $path failed: $d")
			}

			// cleanup, if still needed
			cleanup?.invoke()

			// a newer connection attempt owns the state by now, if there is one
			if (epoch == myEpoch) {
				disconnector = null
				connectingJob = null
				ended(error)
			}
		}
	}

	/** Called once per connection attempt, after it's over, unless a newer attempt replaced it */
	private fun ended(error: Throwable?) {

		// a connection that held for a while was a good one, so start the retry delays over
		val lastedMs = connectedAt?.let { Date.now() - it } ?: 0.0
		connectedAt = null
		if (lastedMs >= RECONNECT_STABLE_MS) {
			reconnectDelayMs = RECONNECT_MIN_MS
		}

		val willReconnect = autoReconnect && !closedByCaller

		// a lost connection can be an expired sign-in, which also keeps any new one from opening
		if (!closedByCaller) {
			SignInExpiry.check()
		}
		reconnecting = willReconnect
		changeState(State.Disconnected, error)

		// if the tab was closed for being idle and nobody is looking at it,
		// wait until someone is: the visibility listener connects again
		// once the sign-in has expired, a new connection can't open until the page is reloaded
		if (willReconnect && !SignInExpiry.expired && !(closedForIdle && !isTabVisible())) {
			scheduleReconnect()
		}
	}

	private fun scheduleReconnect() {

		cancelReconnectTimer()

		val delayMs = reconnectDelayMs
		reconnectDelayMs = minOf(reconnectDelayMs*2, RECONNECT_MAX_MS)

		// NOTE: use a browser timer rather than a coroutine delay:
		//       the coroutine that just ended may have been cancelled, and a cancelled coroutine can't wait
		nextAttemptAt = Date.now() + delayMs
		reconnectTimer = window.setTimeout({
			reconnectTimer = null
			nextAttemptAt = null
			reconnectNow()
		}, delayMs)
	}

	private fun cancelReconnectTimer() {
		reconnectTimer?.let { window.clearTimeout(it) }
		reconnectTimer = null
		nextAttemptAt = null
	}

	private fun reconnectNow() {
		if (closedByCaller || state != State.Disconnected || SignInExpiry.expired) {
			return
		}
		connect()
	}

	private fun isTabVisible(): Boolean =
		document.asDynamic().visibilityState != "hidden"

	private fun watchVisibility() {

		if (!autoReconnect || visibilityListener != null) {
			return
		}

		// when someone comes back to the page, don't make them wait out a retry delay or an idle timeout
		val listener: (Event) -> Unit = {
			if (isTabVisible() && !closedByCaller && state == State.Disconnected) {
				cancelReconnectTimer()
				reconnectNow()
			}
		}
		visibilityListener = listener
		document.addEventListener("visibilitychange", listener)
	}

	private fun unwatchVisibility() {
		visibilityListener?.let { document.removeEventListener("visibilitychange", it) }
		visibilityListener = null
	}

	/** Closes the connection for good: it won't connect again until connect() is called. */
	fun disconnect() {

		closedByCaller = true
		cancelReconnectTimer()
		unwatchVisibility()

		// A close before the first connect used to leave the connector in Disconnecting, so later
		// start() calls saw a live-looking state and never opened the socket.
		if (state == State.Disconnected) {
			// let the listener know nobody waits on this connection any more,
			// so it stops offering to reconnect it
			reconnecting = false
			changeState(State.Disconnected)
			return
		}

		reconnecting = false
		close()
	}

	private fun close() {

		val oldState = state
		if (oldState == State.Disconnected) {
			return
		}

		changeState(State.Disconnecting)

		when (oldState) {

			State.Connecting -> {
				// cancel the connecting job, and don't let it report back when it ends
				epoch += 1
				connectingJob?.cancel()
				connectingJob = null
				// the socket may already be open, if the caller hasn't signaled connected yet
				disconnector?.invoke()
				disconnector = null
				changeState(State.Disconnected)
			}

			State.Connected -> {
				// call the disconnector: that ends the caller's message loop,
				// and the connection coroutine reports the disconnected state when it finishes
				disconnector?.invoke()
				disconnector = null
			}

			else -> Unit // nothing to do
		}
	}

	data class IdleReport(
		val openSeconds: Int,
		val idleSeconds: Int,
		val timeoutSeconds: Int
	)

	var finalIdleReport: IdleReport? = null
		private set

	fun idleReport(): IdleReport? =
		keeper?.idleReport()

	private fun changeState(new: State, t: Throwable? = null) {

		state = new

		// call the state change handler,
		// but don't let its exceptions break the websocket connection
		try {
			onStateChange(state, t)
		} catch (t: Throwable) {
			t.reportError()
		}
	}

	private inner class KeeperOfTheAlive(
		val output: SendChannel<String>,
		val input: ReceiveChannel<String>,
		/** closes a connection that stopped answering */
		val onDead: () -> Unit
	) {
		// wrap the send channel so we can observe when messages are sent
		val watchedOutput: SendChannel<String> = object : SendChannel<String> {

			@ExperimentalCoroutinesApi
			override val isClosedForSend: Boolean
				get() = output.isClosedForSend
			override val onSend: SelectClause2<String, SendChannel<String>>
				get() = output.onSend

			override fun close(cause: Throwable?): Boolean =
				output.close(cause)

			@ExperimentalCoroutinesApi
			override fun invokeOnClose(handler: (cause: Throwable?) -> Unit) =
				output.invokeOnClose(handler)

			override suspend fun send(element: String) {
				output.send(element)
				updateActivity()
			}

			override fun trySend(element: String): ChannelResult<Unit> =
				output.trySend(element)
					.onSuccess {
						updateActivity()
					}
		}

		// do the same wrapping for the input stream, but filter out the Pong messages
		val watchedInput: ReceiveChannel<String> = object : ReceiveChannel<String> {

			@ExperimentalCoroutinesApi
			override val isClosedForReceive: Boolean
				get() = input.isClosedForReceive

			@ExperimentalCoroutinesApi
			override val isEmpty: Boolean
				get() = input.isEmpty
			override val onReceive: SelectClause1<String>
				get() = input.onReceive
			override val onReceiveCatching: SelectClause1<ChannelResult<String>>
				get() = input.onReceiveCatching

			@Deprecated("Since 1.2.0, binary compatibility with versions <= 1.1.x", level = DeprecationLevel.HIDDEN)
			override fun cancel(cause: Throwable?): Boolean =
				when (cause) {
					is CancellationException -> {
						cancel(cause)
						true
					}
					else -> false
				}

			override fun cancel(cause: CancellationException?) =
				input.cancel(cause)

			override fun iterator(): ChannelIterator<String> = object : ChannelIterator<String> {

				private val iter = input.iterator()
				private var next: String? = null

				override suspend fun hasNext(): Boolean {
					while (true) {
						val hasNext = iter.hasNext()
						if (!hasNext) {
							return false
						}
						val next = iter.next()
						if (!next.isPong()) {
							this.next = next
							updateActivity()
							return true
						}
					}
				}

				override fun next(): String {
					val out = next ?: throw NoSuchElementException()
					next = null
					return out
				}
			}

			override suspend fun receive(): String {
				while (true) {
					val msg = input.receive()
					if (!msg.isPong()) {
						updateActivity()
						return msg
					}
				}
			}

			override suspend fun receiveCatching(): ChannelResult<String> {
				while (true) {
					val result = input.receiveCatching()
					result.onSuccess { msg ->
						if (!msg.isPong()) {
							updateActivity()
							return result
						}
					}.onFailure {
						return result
					}
				}
			}

			override fun tryReceive(): ChannelResult<String> {
				while (true) {
					val result = input.tryReceive()
					result.onSuccess { msg ->
						if (!msg.isPong()) {
							updateActivity()
							return result
						}
					}.onFailure {
						return result
					}
				}
			}
		}

		private fun String.isPong(): Boolean =
			// properly decoding the message is a rather expensive predicate to evaluate if messages get large
			//RealTimeS2C.fromJson(this) is RealTimeS2C.Pong
			// instead, since pong messages are so small, just match the raw string encoding
			equals("{\"type\":\"edu.duke.bartesaghi.micromon.services.RealTimeS2C.Pong\"}")

		private val firstActivity = Date.now()
		private var lastActivity = firstActivity

		private fun updateActivity() {
			lastActivity = Date.now()
		}

		private fun Double.secondsSince(): Int {
			val sinceMs = Date.now() - this
			return (sinceMs/1000.0).toInt()
		}

		fun openSeconds(): Int =
			firstActivity.secondsSince()

		fun idleSeconds(): Int =
			lastActivity.secondsSince()

		fun idleReport(): IdleReport =
			IdleReport(
				openSeconds(),
				idleSeconds(),
				TIMEOUT_SECONDS
			)

		private var unansweredPings = 0
		private var gotPong = false

		/** Call for every message that arrives from the server, pongs included */
		fun received(msg: String) {
			unansweredPings = 0
			if (!gotPong && msg.isPong()) {
				gotPong = true
			}
		}

		var task: Job? = AppScope.launch {

			finalIdleReport = null

			// empirically, connections seem to timeout at around 30 seconds of inactivity
			// so send a ping request periodically
			// until we reach the desired long-term timeout
			try {
				while (true) {

					delay(INTERVAL_SECONDS*1000L)

					// someone looking at the page counts as activity, so only hidden tabs time out
					if (isTabVisible()) {
						updateActivity()
					}

					// end of timeout, close the connection
					if (idleSeconds() >= TIMEOUT_SECONDS) {
						closedForIdle = true
						close()
						break
					}

					// A connection can die without the browser hearing about it (eg the network changed),
					// and then nothing ever arrives again, not even an error.
					// Count pings rather than seconds, since browsers slow down timers in background tabs.
					// And wait for the first pong: the server can't answer pings while it's still sending
					// the initial data, which can take a while.
					if (autoReconnect && gotPong && unansweredPings >= MAX_UNANSWERED_PINGS) {
						console.warn("websocket $path stopped answering, closing it")
						onDead()
						break
					}

					output.sendMessage(RealTimeC2S.Ping())
					unansweredPings += 1
				}

			} catch (t: Throwable) {
				// something failed, that usually means the conection closed
				// so our work here is done
			} finally {
				finalIdleReport = idleReport()
			}
		}

		fun stop() {
			task?.cancel()
			task = null
		}
	}

	companion object {
		// empirically, connections seem to timeout at around 30 seconds of inactivity
		// so a ping every 25 seconds or so should keep things working
		const val INTERVAL_SECONDS = 25
		const val TIMEOUT_SECONDS = 1*60*60 // 1 hour

		/** this many pings in a row with nothing at all back from the server means the connection is dead */
		const val MAX_UNANSWERED_PINGS = 4

		// wait a little longer after each failed attempt to reconnect, up to a limit
		const val RECONNECT_MIN_MS = 1000
		const val RECONNECT_MAX_MS = 30*1000
		/** a connection that lasted this long was a good one, so the next retry starts from the shortest delay again */
		const val RECONNECT_STABLE_MS = 30*1000
	}
}
