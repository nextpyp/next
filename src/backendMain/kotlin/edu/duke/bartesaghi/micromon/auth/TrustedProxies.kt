package edu.duke.bartesaghi.micromon.auth

import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.Config
import io.ktor.application.ApplicationCall
import io.ktor.request.*
import java.util.Collections

/**
 * Whether a TCP peer is allowed to assert a user id through the reverse-proxy header.
 * An address that is not listed is treated as unauthenticated.
 */
object TrustedProxies {

	private val rejectedPeers = Collections.synchronizedSet(mutableSetOf<String>())

	fun allows(peer: String?, trusted: List<String>): Boolean {
		val address = normalize(peer) ?: return false
		return trusted.any { entry -> matches(address, entry.trim()) }
	}

	/** @return true the first time this peer is rejected, so the caller logs once. */
	fun noteRejected(peer: String?): Boolean =
		rejectedPeers.add(normalize(peer) ?: "unknown")

	private fun normalize(peer: String?): String? {
		val raw = peer?.trim()?.removePrefix("/")?.takeIf { it.isNotEmpty() } ?: return null
		return raw.removePrefix("::ffff:")
	}

	private fun matches(address: String, entry: String): Boolean {
		if (entry.isEmpty()) {
			return false
		}
		val slash = entry.indexOf('/')
		if (slash < 0) {
			return address == entry || address == entry.removePrefix("::ffff:")
		}
		return ipv4InCidr(address, entry.substring(0, slash), entry.substring(slash + 1))
	}

	private fun ipv4InCidr(address: String, base: String, bitsText: String): Boolean {
		val bits = bitsText.toIntOrNull() ?: return false
		if (bits !in 0..32) {
			return false
		}
		val addr = ipv4(address) ?: return false
		val network = ipv4(base) ?: return false
		val mask = if (bits == 0) 0L else (0xffffffffL shl (32 - bits)) and 0xffffffffL
		return (addr and mask) == (network and mask)
	}

	private fun ipv4(text: String): Long? {
		val parts = text.split('.')
		if (parts.size != 4) {
			return null
		}
		var value = 0L
		for (part in parts) {
			val octet = part.toIntOrNull() ?: return null
			if (octet !in 0..255) {
				return null
			}
			value = (value shl 8) or octet.toLong()
		}
		return value
	}
}

/**
 * The user id from the reverse-proxy header, or null when the peer is not trusted
 * or the header is absent.
 */
fun ApplicationCall.reverseProxyUserId(): String? {
	val web = Config.instance.web
	val peer = request.local.remoteHost
	if (!TrustedProxies.allows(peer, web.trustedProxies)) {
		if (request.header(web.authHeader) != null && TrustedProxies.noteRejected(peer)) {
			Backend.log.warn("Ignoring ${web.authHeader} from $peer; that address is not in web.trustedProxies")
		}
		return null
	}
	return request.header(web.authHeader)
}
