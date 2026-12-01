package edu.duke.bartesaghi.micromon

import io.kvision.test.SimpleSpec
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue


class TestSignInExpiry : SimpleSpec {

	private val shibPage = """
		<html><head><title>Shibboleth Authentication Request</title></head>
		<body onload="document.forms[0].submit()">
		<form action="https://shib.oit.duke.edu/idp/profile/SAML2/POST/SSO" method="post"></form>
		</body></html>
	""".trimIndent()

	private val plainPage = "<html><body><p>Some page</p></body></html>"

	@BeforeTest
	fun before() {
		SignInExpiry.resetForTests()
	}

	@AfterTest
	fun after() {
		SignInExpiry.resetForTests()
	}

	@Test
	fun signInReply() {

		// the Shibboleth sign-in page answers RPC calls with status 200 and HTML
		assertTrue(SignInExpiry.isSignInReply(200, "text/html; charset=UTF-8", shibPage))
		assertTrue(SignInExpiry.isSignInReply(200, "text/html", "<form method=\"post\" action=\"https://shib.example.edu/sso\">"))
		assertTrue(SignInExpiry.isSignInReply(302, "text/html", shibPage))
		assertTrue(SignInExpiry.isSignInReply(401, "text/html", null))
		assertTrue(SignInExpiry.isSignInReply(403, "TEXT/HTML", plainPage))

		// other HTML is not taken as a sign-in page
		assertFalse(SignInExpiry.isSignInReply(200, "text/html", plainPage))
		assertFalse(SignInExpiry.isSignInReply(200, "text/html", null))

		// the server's own replies
		assertFalse(SignInExpiry.isSignInReply(200, "application/json; charset=UTF-8", shibPage))
		assertFalse(SignInExpiry.isSignInReply(401, "application/json", null))
		assertFalse(SignInExpiry.isSignInReply(400, "text/plain", null))
		assertFalse(SignInExpiry.isSignInReply(404, null, null))
		assertFalse(SignInExpiry.isSignInReply(0, null, null))

		// the proxy's error pages while the server restarts
		assertFalse(SignInExpiry.isSignInReply(502, "text/html", plainPage))
		assertFalse(SignInExpiry.isSignInReply(503, "text/html", plainPage))
	}

	@Test
	fun rpcUrl() {
		assertTrue(SignInExpiry.isRpcUrl("kv/routeProjectsServiceGetProjects"))
		assertTrue(SignInExpiry.isRpcUrl("/kv/jobs/abc/micrographs"))
		assertFalse(SignInExpiry.isRpcUrl("/main.bundle.js"))
		assertFalse(SignInExpiry.isRpcUrl("https://example.org/other"))
	}

	private fun fakeXhr(status: Int, contentType: String, body: String): dynamic {
		val xhr: dynamic = js("({})")
		xhr.status = status
		xhr.responseText = body
		xhr.getResponseHeader = { _: String -> contentType }
		return xhr
	}

	/** wraps a success callback the way the jQuery prefilter does, and counts its calls */
	private fun wrappedSuccess(calls: IntArray): dynamic {
		val options: dynamic = js("({})")
		options.url = "kv/routeProjectsServiceGetProjects"
		options.success = { _: dynamic, _: dynamic, _: dynamic -> calls[0] += 1 }
		SignInExpiry.wrapCallbacks(options)
		return options.success
	}

	@Test
	fun shibbolethPageIsDropped() {
		val calls = IntArray(1)
		val success = wrappedSuccess(calls)
		success(shibPage, "success", fakeXhr(200, "text/html", shibPage))
		assertEquals(0, calls[0])
		assertTrue(SignInExpiry.expired)
	}

	@Test
	fun plainHtmlPassesThrough() {
		val calls = IntArray(1)
		val success = wrappedSuccess(calls)
		success(plainPage, "success", fakeXhr(200, "text/html", plainPage))
		assertEquals(1, calls[0])
		assertFalse(SignInExpiry.expired)
	}
}
