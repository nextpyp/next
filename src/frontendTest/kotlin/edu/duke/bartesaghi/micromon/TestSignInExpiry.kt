package edu.duke.bartesaghi.micromon

import io.kvision.test.SimpleSpec
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue


class TestSignInExpiry : SimpleSpec {

	@Test
	fun signInReply() {

		// the Shibboleth sign-in page answers RPC calls with status 200 and HTML
		assertTrue(SignInExpiry.isSignInReply(200, "text/html; charset=UTF-8"))
		assertTrue(SignInExpiry.isSignInReply(302, "text/html"))
		assertTrue(SignInExpiry.isSignInReply(401, "text/html"))
		assertTrue(SignInExpiry.isSignInReply(403, "TEXT/HTML"))

		// the server's own replies
		assertFalse(SignInExpiry.isSignInReply(200, "application/json; charset=UTF-8"))
		assertFalse(SignInExpiry.isSignInReply(401, "application/json"))
		assertFalse(SignInExpiry.isSignInReply(400, "text/plain"))
		assertFalse(SignInExpiry.isSignInReply(404, null))
		assertFalse(SignInExpiry.isSignInReply(0, null))

		// the proxy's error pages while the server restarts
		assertFalse(SignInExpiry.isSignInReply(502, "text/html"))
		assertFalse(SignInExpiry.isSignInReply(503, "text/html"))
	}

	@Test
	fun rpcUrl() {
		assertTrue(SignInExpiry.isRpcUrl("kv/routeProjectsServiceGetProjects"))
		assertTrue(SignInExpiry.isRpcUrl("/kv/jobs/abc/micrographs"))
		assertFalse(SignInExpiry.isRpcUrl("/main.bundle.js"))
		assertFalse(SignInExpiry.isRpcUrl("https://example.org/other"))
	}
}
