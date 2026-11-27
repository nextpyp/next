package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.*
import edu.duke.bartesaghi.micromon.mongo.Database
import io.ktor.application.*
import io.ktor.features.*
import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.request.*
import io.ktor.response.*
import io.ktor.routing.*
import io.ktor.util.*


/**
 * make a route to handle user logins
 */
object AuthService {

	fun init(routing: Routing) {

		// NOTE: don't use KVision's RPC mechanism here, so we can capture passwords directly from the multipart form submission
		routing.route("auth") {

			post("bootstrap") handler@{

				when (Config.instance.web.auth) {

					// if there's no user auth, return a 404
					AuthType.None -> {
						call.respondText("fail",
							contentType = ContentType.Text.Plain,
							status = HttpStatusCode.NotFound
						)
					}

					AuthType.ReverseProxy -> {

						// make sure we actually need to bootstrap
						if (Database.instance.users.countUsers() > 0) {
							throw BadRequestException("can't bootstrap")
						}

						// make the user from the header, and only when the peer is a trusted proxy
						val userId = call.reverseProxyUserId()
							?: throw BadRequestException("No user information from reverse proxy")

						// read the username from the form post
						val multipart = call.receiveMultipart()
						val userName = (multipart.readPart() as? PartData.FormItem)
							?.value
							?: throw BadRequestException("malformed request")

						// create the new user
						Database.instance.users.create(
							User(
								id = userId,
								name = userName,
								permissions = setOf(User.Permission.Admin),
								groups = emptySet()
							)
						)

						// FTW!
						call.respondText("success",
							contentType = ContentType.Text.Plain
						)
					}

					AuthType.Login -> {

						// make sure we actually need to bootstrap
						if (Database.instance.users.countUsers() > 0) {
							throw BadRequestException("can't bootstrap")
						}

						// read the user from the form post
						val multipart = call.receiveMultipart()
						val userId = (multipart.readPart() as? PartData.FormItem)
							?.value
							?: throw BadRequestException("malformed request")
						val userName = (multipart.readPart() as? PartData.FormItem)
							?.value
							?: throw BadRequestException("malformed request")

						// create the new user
						val user = User(
							id = userId,
							name = userName,
							permissions = setOf(User.Permission.Admin),
							groups = emptySet()
						)
						Database.instance.users.create(user)

						// read the password, try to keep it in memory for as little as possible
						val passwordPart = (multipart.readPart() as? PartData.FileItem)
							?: throw BadRequestException("malformed request")
						Password(passwordPart.provider).use { password ->
							Database.instance.users.setPasswordHash(userId, password.hash())
						}

						// actually log in the new user
						call.login(user)

						// FTW!
						call.respondText("success",
							contentType = ContentType.Text.Plain
						)
					}
				}
			}

			post("login") handler@{

				// if there's no password auth, return a 404
				if (Config.instance.web.auth != AuthType.Login) {
					call.respondText("fail",
						contentType = ContentType.Text.Plain,
						status = HttpStatusCode.NotFound
					)
					return@handler
				}

				try {

					// read the username/password from the submission
					val multipart = call.receiveMultipart()
					val userId = (multipart.readPart() as? PartData.FormItem)
						?.value
						?: throw BadRequestException("malformed request")

					// lookup the user's hash
					val hash = Database.instance.users.getPasswordHash(userId)
						?: throw AuthException("authentication failed")

					// read the password and authenticate it
					// try to keep it in memory for as little as possible
					val passwordPart = (multipart.readPart() as? PartData.FileItem)
						?: throw BadRequestException("malformed request")
					val verified = Password(passwordPart.provider).use { password ->
						password.verify(hash)
					}
					if (!verified) {
						throw AuthException("authentication failed")
					}

					// all is well, log in the user
					val user = Database.instance.users.getUser(userId)
						?: throw RuntimeException("couldn't find authenticated user: $userId")
					call.login(user)

					// we did it!
					call.respondText("success",
						contentType = ContentType.Text.Plain
					)

				} catch (ex: AuthException) {

					// respond with HTTP 4o1 unauthorized
					call.respondText("fail",
						contentType = ContentType.Text.Plain,
						status = HttpStatusCode.Unauthorized
					)
				}
			}

			get("logout") handler@{

				// if there's no password auth, return a 404
				if (Config.instance.web.auth != AuthType.Login) {
					call.respondText("fail",
						contentType = ContentType.Text.Plain,
						status = HttpStatusCode.NotFound
					)
					return@handler
				}

				// easy peasy
				call.logout()

				call.respondText("success",
					contentType = ContentType.Text.Plain
				)
			}

			// A link from an administrator opens the page where the user chooses a password.
			// The link never signs anyone in by itself: only setting the password does.
			get("token/{userId}/{encodedToken}") handler@{

				// if there's no password auth, return a 404
				if (Config.instance.web.auth != AuthType.Login) {
					call.respondAuthPage(
						title = "Password links disabled",
						message = "Set-password links are not enabled on this server.",
						status = HttpStatusCode.NotFound
					)
					return@handler
				}

				val userId = call.parameters.getOrFail("userId")
				val encodedToken = call.parameters.getOrFail("encodedToken")

				// Check the token, but leave it in place: it is used up when the password is set.
				// That way, a mail scanner or a closed tab doesn't cost the user their link.
				if (verifyLoginToken(userId, encodedToken.base62DecodeOrNull())) {

					// The app decodes the user id with decodeURIComponent, which doesn't read + as a space
					val encodedUserId = userId.urlEncode().replace("+", "%20")
					call.respondRedirect(
						permanent = false,
						url = "/#/pw/link/$encodedUserId/$encodedToken"
					)

				} else {

					Backend.log.info("Unsuccessful login token attempt for user $userId")

					// respond with HTTP 401 unauthorized
					call.respondAuthPage(
						title = "Link not valid",
						message = "$LOGIN_LINK_INVALID Ask an administrator for a new link.",
						status = HttpStatusCode.Unauthorized
					)
				}
			}

			// set the password for the user a link was made for, then sign them in
			post("setpw/link") handler@{

				// if there's no password auth, return a 404
				if (Config.instance.web.auth != AuthType.Login) {
					call.respondText("fail",
						contentType = ContentType.Text.Plain,
						status = HttpStatusCode.NotFound
					)
					return@handler
				}

				var userId: String? = null
				try {

					// read the link's user and token from the form
					val multipart = call.receiveMultipart()
					val linkUserId = (multipart.readPart() as? PartData.FormItem)
						?.value
						?: throw BadRequestException("malformed request")
					userId = linkUserId
					val encodedToken = (multipart.readPart() as? PartData.FormItem)
						?.value
						?: throw BadRequestException("malformed request")

					// read the new password
					// try to keep it in memory for as little as possible
					val newpwPart = (multipart.readPart() as? PartData.FileItem)
						?: throw BadRequestException("malformed request")
					val user = Password(newpwPart.provider).use { pw ->
						setPasswordWithLoginToken(
							linkUserId,
							encodedToken.base62DecodeOrNull(),
							pw,
							Config.instance.web.minPasswordLength
						)
					}

					// drop whatever session this browser had before, then sign in as the link's user
					call.logout()
					call.login(user)

					call.respondText("success",
						contentType = ContentType.Text.Plain
					)

				} catch (ex: AuthException) {

					Backend.log.info("Unsuccessful attempt to set a password by link for user $userId, reason: ${ex.msg}")

					// respond with HTTP 4o1 unauthorized
					call.respondText(ex.message ?: "(unknown error)",
						contentType = ContentType.Text.Plain,
						status = HttpStatusCode.Unauthorized
					)
				}
			}

			post("setpw") handler@{

				// if there's no password auth, return a 404
				if (Config.instance.web.auth != AuthType.Login) {
					call.respondText("fail",
						contentType = ContentType.Text.Plain,
						status = HttpStatusCode.NotFound
					)
					return@handler
				}

				var user: User? = null
				try {

					// the user must be logged in
					user = call.authOrThrow()

					// don't allow Demo users to change their password
					if (user.isDemo) {
						throw AuthException("denied")
					}

					// lookup the user's hash, if any
					val hash = Database.instance.users.getPasswordHash(user.id)

					// read the passwords from the form
					// try to keep the passwords in memory for as little as possible
					val multipart = call.receiveMultipart()
					val oldpwPart = (multipart.readPart() as? PartData.FileItem)
						?: throw BadRequestException("malformed request")
					val newpwPart = (multipart.readPart() as? PartData.FileItem)
						?: throw BadRequestException("malformed request")

					// authenticate the old password if needed
					if (hash != null) {
						val verified = Password(oldpwPart.provider).use { password ->
							password.verify(hash)
						}
						if (!verified) {
							throw AuthException("authentication failed")
						}
					}

					// set the new password
					Password(newpwPart.provider).use { pw ->
						setNewPassword(user.id, pw, Config.instance.web.minPasswordLength)
					}

					// update the session cookie
					call.login(Database.instance.users.getUser(user.id)!!)

					// yatta!!
					call.respondText("success",
						contentType = ContentType.Text.Plain
					)

				} catch (ex: AuthException) {

					Backend.log.info("Unsuccessful password change attempt for user ${user?.id}, reason: ${ex.msg}")

					// respond with HTTP 4o1 unauthorized
					call.respondText(ex.message ?: "(unknown error)",
						contentType = ContentType.Text.Plain,
						status = HttpStatusCode.Unauthorized
					)
				}
			}
		}
	}
}

/** A token that isn't valid base62 can't match anything, so treat it as no token at all. */
private fun String.base62DecodeOrNull(): ByteArray? =
	try {
		base62Decode()
	} catch (t: Throwable) {
		null
	}

/** Simple HTML page matching the app's flat chrome, for rare non-SPA auth responses. */
private suspend fun ApplicationCall.respondAuthPage(
	title: String,
	message: String,
	status: HttpStatusCode
) {
	val html = """
		|<!DOCTYPE html>
		|<html lang="en">
		|<head>
		|<meta charset="utf-8">
		|<meta name="viewport" content="width=device-width, initial-scale=1">
		|<title>nextPYP — $title</title>
		|<style>
		|  :root {
		|    --surface-page: #ffffff;
		|    --surface-chrome: #f7f8fa;
		|    --border-edge: #e2e5eb;
		|    --text-primary: #1b1f2a;
		|    --text-secondary: #5a6478;
		|    --accent: #007bff;
		|  }
		|  * { box-sizing: border-box; }
		|  body {
		|    margin: 0;
		|    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Helvetica, Arial, sans-serif;
		|    color: var(--text-primary);
		|    background: var(--surface-page);
		|    min-height: 100vh;
		|    display: flex;
		|    flex-direction: column;
		|  }
		|  header {
		|    padding: 12px 20px;
		|    border-bottom: 1px solid var(--border-edge);
		|    background: var(--surface-chrome);
		|    font-weight: 600;
		|    font-size: 0.95rem;
		|  }
		|  main {
		|    flex: 1;
		|    display: flex;
		|    flex-direction: column;
		|    align-items: center;
		|    justify-content: center;
		|    gap: 10px;
		|    text-align: center;
		|    padding: 80px 24px;
		|  }
		|  .title { font-size: 1.15em; font-weight: 600; margin: 0; }
		|  .message { margin: 0; max-width: 420px; line-height: 1.45; color: var(--text-secondary); }
		|  a { color: var(--accent); margin-top: 8px; }
		|</style>
		|</head>
		|<body>
		|  <header>nextPYP</header>
		|  <main>
		|    <p class="title">$title</p>
		|    <p class="message">$message</p>
		|    <a href="/">Back to nextPYP</a>
		|  </main>
		|</body>
		|</html>
	""".trimMargin()

	respondText(html, contentType = ContentType.Text.Html, status = status)
}