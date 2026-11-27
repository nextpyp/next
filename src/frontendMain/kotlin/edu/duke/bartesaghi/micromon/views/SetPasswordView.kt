package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.views.admin.Admin
import js.decodeURIComponent
import kotlinext.js.jsObject
import io.kvision.jquery.JQueryAjaxSettings
import io.kvision.jquery.jQuery
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.form.text.password
import io.kvision.html.Div
import io.kvision.html.button
import io.kvision.html.div
import io.kvision.html.h1
import io.kvision.html.p
import io.kvision.modal.Alert
import io.kvision.navbar.navLink


fun Widget.onGoToSetPassword() {
	onGo(SetPasswordView.path())
}

/**
 * Lets a user choose a password.
 *
 * Usually the user is signed in and changing their own password.
 * With a [loginLink] from an administrator, nobody is signed in yet:
 * the link's token authorizes the change, and setting the password signs the user in.
 */
class SetPasswordView(private val loginLink: LoginLink? = null) : View {

	class LoginLink(val userId: String, val token: String)

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.register("^${path()}$") {
				viewport.setView(SetPasswordView())
			}
			// the server sends set-password links here, see the `auth/token` route in AuthService
			routing.registerParams("^${path()}/link/($urlToken)/($urlToken)$") { userId, token ->
				viewport.setView(SetPasswordView(LoginLink(decodeURIComponent(userId), token)))
			}
		}

		fun path() = "/pw"

		private const val boundary = "AaB03x"

		// Make a multipart encoding for forms with uploaded files, see HTTP spec:
		// https://www.w3.org/TR/html401/interact/forms.html#h-17.13.4
		// HTTP requires CR LF line endings

		private fun formField(name: String, value: String): String =
			"--$boundary\r\n" +
			"Content-Disposition: form-data; name=\"$name\"\r\n" +
			"\r\n" +
			"$value\r\n"

		/**
		 * Upload passwords as "files" so the JVM backend can
		 * read the password into a byte/char buffer instead of a String object.
		 * Putting passwords into String objects has known security flaws due to the
		 * immutability and caching of JVM strings.
		 */
		private fun formFile(name: String, value: String): String =
			"--$boundary\r\n" +
			"Content-Disposition: form-data; name=\"$name\"; filename=\"$name.txt\"\r\n" +
			"Content-Type: text/plain\r\n" +
			"\r\n" +
			"$value\r\n"

		private fun formBody(vararg parts: String): String =
			parts.joinToString("") + "--$boundary--"
	}

	override val routed = Companion
	override val elem = Div(classes = setOf("dock-page", "pw"))

	// a link user isn't signed in yet, so don't show whoever else might be signed in on this browser
	override val showsUserChrome = loginLink == null

	override fun init(viewport: Viewport) {

		// update the navbar
		// a link user has nowhere else to go until the password is set
		if (loginLink == null) {
			viewport.navbarElem.apply {
				navex {
					navLink("Your Account", icon = "fas fa-user")
						.onGoToYourAccount()
					navLink("Set Password", icon = "fas fa-key")
						.onGoToSetPassword()
				}
			}
		}

		// what's our login status?
		val session = Session.get()

		elem.removeAll()
		val bar = elem.div(classes = setOf("block-view-bar"))
		bar.h1("Set Password")
		val content = elem.div(classes = setOf("block-view-content"))

		if (loginLink != null) {
			content.pwForm(
				lead = "Choose a password for the account ${loginLink.userId}. You will be signed in once it is set.",
				askOldPassword = false
			)
		} else if (session != null) {
			content.pwForm(
				lead = if (session.haspw) {
					"Choose a new password for your account."
				} else {
					"Set a password for your account."
				},
				askOldPassword = session.haspw
			)
		} else {
			content.gateMessage(
				icon = "fas fa-lock",
				title = "Not signed in",
				message = "Sign in before choosing a new password."
			) {
				button("Login", "fas fa-sign-in-alt")
					.onGoToLogin()
			}
		}
	}

	private fun Container.pwForm(lead: String, askOldPassword: Boolean) {

		div(classes = setOf("auth-panel")) {

			p(lead, classes = setOf("auth-lead"))

			val oldpwText = if (askOldPassword) {
				password {
					label = "Old Password"
				}
			} else {
				null
			}

			val newpw1Text = password {
				label = "New Password"
			}
			val newpw2Text = password {
				label = "New Password Again"
			}

			button("Set Password", "fas fa-key").onClick click@{

				// make sure the new passwords match
				if (newpw1Text.value != newpw2Text.value) {
					Alert.show(
						caption = "Form Error",
						text = "New passwords don't match"
					)
					return@click
				}

				val newpw = newpw1Text.value ?: ""

				jQuery.ajax(jsObject<JQueryAjaxSettings> {
					method = "POST"
					contentType = "multipart/form-data; boundary=$boundary"
					processData = false
					if (loginLink != null) {
						url = "/auth/setpw/link"
						data = formBody(
							formField("userId", loginLink.userId),
							formField("token", loginLink.token),
							formFile("newPassword", newpw)
						)
					} else {
						url = "/auth/setpw"
						data = formBody(
							formFile("oldPassword", oldpwText?.value ?: ""),
							formFile("newPassword", newpw)
						)
					}
				}).then(
					doneCallback = { response, status, xhr ->

						// reset the form
						oldpwText?.value = null
						newpw1Text.value = null
						newpw2Text.value = null

						if (loginLink != null) {

							// the server just signed us in:
							// clear any caches containing any login info,
							// then go to the dashboard, like a password login does
							Admin.info.clear()
							DashboardView.go()

						} else {
							Alert.show(
								caption = "Success",
								text = "Password changed successfully!"
							)
						}
					},
					failCallback = { xhr, status, error ->
						Alert.show(
							caption = if (loginLink != null) "Couldn't set the password" else "Password change failed",
							text = xhr.responseText
						)
					}
				)
			}
		}
	}
}
