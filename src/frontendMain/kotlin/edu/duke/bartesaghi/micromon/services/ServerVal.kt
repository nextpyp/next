package edu.duke.bartesaghi.micromon.services

import kotlinx.coroutines.CompletableDeferred


/**
 * Essentially, a suspend-able implementation of lazy {}
 *
 * Concurrent [get] callers share one in-flight request. KVision 4.5 CallAgents
 * can only track one response at a time, so two schema fetches on the same
 * service would otherwise fail with "Invalid response ID".
 */
class ServerVal<T:Any>(val getter: suspend () -> T) {

	private var value: Any = NOT_A_VALUE
	private var inflight: CompletableDeferred<T>? = null

	val hasValue get() = value !== NOT_A_VALUE

	suspend fun get(): T {
		if (hasValue) {
			@Suppress("UNCHECKED_CAST")
			return value as T
		}
		inflight?.let { return it.await() }

		val deferred = CompletableDeferred<T>()
		inflight = deferred
		try {
			val result = getter()
			value = result
			deferred.complete(result)
			return result
		} catch (t: Throwable) {
			inflight = null
			deferred.completeExceptionally(t)
			throw t
		}
	}

	fun peek(): T? =
		if (hasValue) {
			@Suppress("UNCHECKED_CAST")
			value as T
		} else {
			null
		}

	fun clear() {
		value = NOT_A_VALUE
		inflight = null
	}

	// tragically, this can't be a property delegate class
	// because Kotlin doesn't support suspend operators
}

private object NOT_A_VALUE
