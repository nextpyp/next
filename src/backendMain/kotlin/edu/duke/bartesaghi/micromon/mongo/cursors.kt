package edu.duke.bartesaghi.micromon.mongo

import com.mongodb.client.FindIterable


/**
 * Mongo cursors need to be explicitly closed after use to free up resources.
 * Apparently the usual iteration machinery in Java/Kotlin doesn't do that automatically for us,
 * so we need to do it ourselves.
 *
 * This call blocks the current thread. HTTP/RPC routes run it on Dispatchers.IO via the
 * Call interceptor in main. Websocket handlers must wrap heavy queries in [edu.duke.bartesaghi.micromon.slowIOs].
 */
inline fun <T,R> FindIterable<T>.useCursor(block: (Sequence<T>) -> R): R {
	cursor().use {
		return block(it.asSequence())
	}
}
