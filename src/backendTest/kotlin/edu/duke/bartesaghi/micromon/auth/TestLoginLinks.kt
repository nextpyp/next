package edu.duke.bartesaghi.micromon.auth

import edu.duke.bartesaghi.micromon.AuthException
import edu.duke.bartesaghi.micromon.EphemeralConfig
import edu.duke.bartesaghi.micromon.EphemeralMongo
import edu.duke.bartesaghi.micromon.EphemeralWebsite
import edu.duke.bartesaghi.micromon.RuntimeEnvironment
import edu.duke.bartesaghi.micromon.User
import edu.duke.bartesaghi.micromon.base62Decode
import edu.duke.bartesaghi.micromon.base62Encode
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.urlEncode
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.ktor.utils.io.core.ByteReadPacket
import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse


@EnabledIf(RuntimeEnvironment.Website::class)
class TestLoginLinks : DescribeSpec({

	// start one database for all of these tests
	val database = autoClose(EphemeralMongo.start())
	autoClose(database.install())

	val minLength = 12
	val goodPassword = "a good long password"

	fun password(value: String) =
		Password { ByteReadPacket(value.toByteArray(Charsets.UTF_8)) }

	fun setPassword(userId: String, token: ByteArray?, value: String): User =
		password(value).use { pw ->
			setPasswordWithLoginToken(userId, token, pw, minLength)
		}

	fun passwordIs(userId: String, value: String): Boolean {
		val hash = Database.instance.users.getPasswordHash(userId)
			?: return false
		return password(value).use { it.verify(hash) }
	}

	var numUsers = 0
	fun newUser(): String {
		numUsers += 1
		val userId = "user$numUsers"
		Database.instance.users.create(User(
			id = userId,
			name = userId,
			permissions = emptySet(),
			groups = emptySet()
		))
		return userId
	}

	describe("set-password links") {

		it("sets the password and revokes every login token") {
			val userId = newUser()
			val token = generateLoginToken(userId)
			// another unused link, and a browser session
			val otherToken = generateLoginToken(userId)
			val sessionToken = generateLoginToken(userId)

			val user = setPassword(userId, token, goodPassword)

			user.id shouldBe userId
			user.haspw shouldBe true
			passwordIs(userId, goodPassword) shouldBe true
			Database.instance.users.getTokenHashes(userId).shouldBeEmpty()
			verifyLoginToken(userId, otherToken) shouldBe false
			verifyLoginToken(userId, sessionToken) shouldBe false
		}

		it("can't be used a second time") {
			val userId = newUser()
			val token = generateLoginToken(userId)
			setPassword(userId, token, goodPassword)

			shouldThrow<AuthException> {
				setPassword(userId, token, "another long password")
			}
			passwordIs(userId, goodPassword) shouldBe true
		}

		it("keeps the link when the password is too short") {
			val userId = newUser()
			val token = generateLoginToken(userId)

			shouldThrow<AuthException> {
				setPassword(userId, token, "short")
			}

			Database.instance.users.getPasswordHash(userId) shouldBe null
			verifyLoginToken(userId, token) shouldBe true

			// and the same link still works with an acceptable password
			setPassword(userId, token, goodPassword)
			passwordIs(userId, goodPassword) shouldBe true
		}

		it("rejects a wrong or missing token and leaves the password alone") {
			val userId = newUser()
			val token = generateLoginToken(userId)
			setPassword(userId, token, goodPassword)
			val liveToken = generateLoginToken(userId)

			val wrongToken = ByteArray(64) { 7 }
			shouldThrow<AuthException> {
				setPassword(userId, wrongToken, "another long password")
			}
			shouldThrow<AuthException> {
				setPassword(userId, null, "another long password")
			}

			passwordIs(userId, goodPassword) shouldBe true
			verifyLoginToken(userId, liveToken) shouldBe true
		}

		it("rejects a link made for a different user") {
			val userId = newUser()
			val otherUserId = newUser()
			val token = generateLoginToken(userId)

			shouldThrow<AuthException> {
				setPassword(otherUserId, token, goodPassword)
			}

			Database.instance.users.getPasswordHash(otherUserId) shouldBe null
			verifyLoginToken(userId, token) shouldBe true
		}

		it("replaces a password the user already has") {
			val userId = newUser()
			setPassword(userId, generateLoginToken(userId), goodPassword)

			setPassword(userId, generateLoginToken(userId), "another long password")

			passwordIs(userId, goodPassword) shouldBe false
			passwordIs(userId, "another long password") shouldBe true
		}

		it("rejects a user that doesn't exist") {
			shouldThrow<AuthException> {
				setPassword("nobody", ByteArray(64) { 7 }, goodPassword)
			}
		}
	}
})


/**
 * Drives the real HTTP routes, with the same multipart body the Set Password page sends.
 */
@EnabledIf(RuntimeEnvironment.Website::class)
class TestLoginLinkRoutes : DescribeSpec({

	// start one database and one website for all of these tests
	val database = autoClose(EphemeralMongo.start())
	autoClose(database.install())
	val econfig = autoClose(EphemeralConfig {
		auth = "login"
	})
	autoClose(econfig.install())
	autoClose(EphemeralWebsite())

	val origin = "http://localhost:${econfig.config.web.port}"
	// don't follow redirects or keep cookies, so the tests can look at them
	val http = HttpClient.newBuilder()
		.followRedirects(HttpClient.Redirect.NEVER)
		.build()

	val goodPassword = "a good long password"

	var numUsers = 0
	fun newUser(suffix: String = ""): String {
		numUsers += 1
		val userId = "routeuser$numUsers$suffix"
		Database.instance.users.create(User(
			id = userId,
			name = userId,
			permissions = emptySet(),
			groups = emptySet()
		))
		return userId
	}

	fun passwordIs(userId: String, value: String): Boolean {
		val hash = Database.instance.users.getPasswordHash(userId)
			?: return false
		return Password { ByteReadPacket(value.toByteArray(Charsets.UTF_8)) }
			.use { it.verify(hash) }
	}

	fun pathEncode(value: String): String =
		value.urlEncode().replace("+", "%20")

	fun openLink(userId: String, encodedToken: String): HttpResponse<String> =
		http.send(
			HttpRequest.newBuilder(URI.create("$origin/auth/token/${pathEncode(userId)}/$encodedToken"))
				.GET()
				.build(),
			HttpResponse.BodyHandlers.ofString()
		)

	fun postPassword(userId: String, encodedToken: String, password: String, cookie: String? = null): HttpResponse<String> {
		// keep this the same as the body SetPasswordView builds
		val body = "--AaB03x\r\n" +
			"Content-Disposition: form-data; name=\"userId\"\r\n" +
			"\r\n" +
			"$userId\r\n" +
			"--AaB03x\r\n" +
			"Content-Disposition: form-data; name=\"token\"\r\n" +
			"\r\n" +
			"$encodedToken\r\n" +
			"--AaB03x\r\n" +
			"Content-Disposition: form-data; name=\"newPassword\"; filename=\"newPassword.txt\"\r\n" +
			"Content-Type: text/plain\r\n" +
			"\r\n" +
			"$password\r\n" +
			"--AaB03x--"
		val request = HttpRequest.newBuilder(URI.create("$origin/auth/setpw/link"))
			.header("Content-Type", "multipart/form-data; boundary=AaB03x")
			.POST(HttpRequest.BodyPublishers.ofString(body))
		if (cookie != null) {
			request.header("Cookie", cookie)
		}
		return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
	}

	/** The `nextPYP=...` pair from the response, without the cookie attributes */
	fun HttpResponse<String>.sessionCookie(): String? =
		headers().allValues("set-cookie")
			.firstOrNull { it.startsWith("nextPYP=") }
			?.substringBefore(';')

	/**
	 * The session cookie's value, after the URL decoding a browser's cookie library does.
	 * See the frontend's Session.kt for the format.
	 */
	fun String.sessionValue(): String =
		URLDecoder.decode(substringAfter("nextPYP="), Charsets.UTF_8)

	/** The login token inside a session cookie */
	fun String.sessionToken(): ByteArray =
		sessionValue()
			.substringAfter("token=%23s")
			.substringBefore('&')
			.base62Decode()

	describe("set-password link routes") {

		it("opens the set-password page without signing in or using up the link") {
			val userId = newUser()
			val token = generateLoginToken(userId)
			val encodedToken = token.base62Encode()

			// more than once, like a mail scanner followed by the user
			for (i in 0 until 2) {
				val response = openLink(userId, encodedToken)
				response.statusCode() shouldBe 302
				response.headers().firstValue("location").orElse(null) shouldBe "/#/pw/link/$userId/$encodedToken"
				response.sessionCookie() shouldBe null
			}

			Database.instance.users.getTokenHashes(userId).size shouldBe 1
			verifyLoginToken(userId, token) shouldBe true
			Database.instance.users.getPasswordHash(userId) shouldBe null
		}

		it("sends a user id with special characters in a form the page can decode") {
			val userId = newUser(" jane+doe@lab.org")
			val encodedToken = generateLoginToken(userId).base62Encode()

			val response = openLink(userId, encodedToken)

			response.statusCode() shouldBe 302
			val location = response.headers().firstValue("location").orElse(null)
			location shouldBe "/#/pw/link/${pathEncode(userId)}/$encodedToken"
			// what decodeURIComponent would give the page
			val sentUserId = location.removePrefix("/#/pw/link/").substringBefore('/')
			URI("http://localhost/$sentUserId").path shouldBe "/$userId"
		}

		it("rejects a link that isn't valid") {
			val userId = newUser()
			generateLoginToken(userId)

			openLink(userId, ByteArray(64) { 7 }.base62Encode()).statusCode() shouldBe 401
			openLink(userId, "not-base62!").statusCode() shouldBe 401
		}

		it("sets the password, signs the user in, and ends the link") {
			val userId = newUser()
			val encodedToken = generateLoginToken(userId).base62Encode()
			val otherSession = generateLoginToken(userId)

			val response = postPassword(userId, encodedToken, goodPassword)

			response.statusCode() shouldBe 200
			response.body() shouldBe "success"
			passwordIs(userId, goodPassword) shouldBe true

			// signed in with a session that knows about the password
			val cookie = response.sessionCookie()
			cookie shouldNotBe null
			cookie!!.sessionValue() shouldContain "haspw=%23bot"
			verifyLoginToken(userId, cookie.sessionToken()) shouldBe true

			// the new session is the only login left
			Database.instance.users.getTokenHashes(userId).size shouldBe 1
			verifyLoginToken(userId, otherSession) shouldBe false

			// the link is dead, for opening and for setting another password
			openLink(userId, encodedToken).statusCode() shouldBe 401
			val again = postPassword(userId, encodedToken, "another long password")
			again.statusCode() shouldBe 401
			again.sessionCookie() shouldBe null
			passwordIs(userId, goodPassword) shouldBe true
		}

		it("keeps the link when the password is too short") {
			val userId = newUser()
			val encodedToken = generateLoginToken(userId).base62Encode()

			val response = postPassword(userId, encodedToken, "short")

			response.statusCode() shouldBe 401
			response.body() shouldContain "at least"
			response.sessionCookie() shouldBe null
			Database.instance.users.getPasswordHash(userId) shouldBe null
			openLink(userId, encodedToken).statusCode() shouldBe 302
		}

		it("rejects a wrong token") {
			val userId = newUser()
			generateLoginToken(userId)

			val response = postPassword(userId, ByteArray(64) { 7 }.base62Encode(), goodPassword)

			response.statusCode() shouldBe 401
			response.sessionCookie() shouldBe null
			Database.instance.users.getPasswordHash(userId) shouldBe null
		}

		it("replaces the session of whoever was signed in on this browser") {
			// sign in as one user through a link
			val firstUserId = newUser()
			val firstCookie = postPassword(firstUserId, generateLoginToken(firstUserId).base62Encode(), goodPassword)
				.sessionCookie()!!
			val firstToken = firstCookie.sessionToken()
			verifyLoginToken(firstUserId, firstToken) shouldBe true

			// then use a link for another user from the same browser
			val secondUserId = newUser()
			val response = postPassword(
				secondUserId,
				generateLoginToken(secondUserId).base62Encode(),
				goodPassword,
				cookie = firstCookie
			)

			response.statusCode() shouldBe 200
			val secondCookie = response.sessionCookie()!!
			secondCookie.sessionValue() shouldContain "id=%23s$secondUserId"
			verifyLoginToken(secondUserId, secondCookie.sessionToken()) shouldBe true
			// the first user's session is signed out, not left dangling
			verifyLoginToken(firstUserId, firstToken) shouldBe false
		}
	}
})
