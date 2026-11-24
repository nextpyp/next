package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.CopyText
import edu.duke.bartesaghi.micromon.components.forms.enabled
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.admin.Admin
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.html.*
import io.kvision.navbar.navLink
import io.kvision.toast.Toast


fun Widget.onGoToApps() {
	onGo(AppsView.path())
}

class AppsView : View {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.register("^${path()}$") {
				viewport.setView(AppsView())
			}
		}

		fun path() = "/apps"
	}

	override val routed = Companion
	override val elem = Div(classes = setOf("dock-page", "apps-view"))

	override fun init(viewport: Viewport) {

		// update the navbar
		viewport.navbarElem.apply {
			navex {
				navLink("Your Account", icon = "fas fa-user")
					.onGoToYourAccount()
				navLink("Apps", icon = "fas fa-puzzle-piece")
					.onGoToApps()
			}
		}

		val bar = elem.div(classes = setOf("block-view-bar"))
		bar.h1("Apps")
		val content = elem.div(classes = setOf("block-view-content"))

		val session = Session.get()
		if (session != null) {
			content.add(AppsPanel(session))
		} else {
			AppScope.launch {
				val info = try {
					Admin.info.get()
				} catch (t: Throwable) {
					content.errorMessage(t)
					return@launch
				}
				content.gateMessage(
					icon = "fas fa-puzzle-piece",
					title = "Not signed in",
					message = "Sign in to manage app tokens and access requests."
				) {
					if (info.authType == AuthType.Login) {
						button("Login", "fas fa-sign-in-alt")
							.onGoToLogin()
					}
				}
			}
		}
	}
}


/**
 * A self-contained panel for managing app tokens (requests and granted apps).
 * Used both by AppsView (standalone page) and YourAccountView (embedded in a tab).
 */
class AppsPanel(session: User.Session) : Div(classes = setOf("tab", "admin-sheet", "apps-panel")) {

	private val requests = ArrayList<AppTokenRequestData>()
	private val apps = ArrayList<AppTokenData>()
	private val requestsElem = Div(classes = setOf("apps-list"))
	private val appsElem = Div(classes = setOf("apps-list"))

	init {
		AppScope.launch {

			val loadingElem = loading("Loading apps...")
			try {
				requests.setAll(Services.apps.tokenRequests(session.id))
				apps.setAll(Services.apps.appTokens(session.id))
			} catch (t: Throwable) {
				errorMessage(t)
				return@launch
			} finally {
				remove(loadingElem)
			}

			batch {
				h3("App Requests", classes = setOf("apps-section-title"))
				p("Apps asking for access to your account. Review the permissions before allowing.", classes = setOf("admin-meta"))
				add(requestsElem)
				updateRequests()
				h3("Connected Apps", classes = setOf("apps-section-title", "apps-section-gap"))
				p("Apps that currently have access to your account.", classes = setOf("admin-meta"))
				add(appsElem)
				updateApps()
			}
		}
	}

	private fun updateRequests() {

		requestsElem.removeAll()

		if (requests.isEmpty()) {
			requestsElem.div("No app requests.", classes = setOf("admin-card", "empty"))
			return
		}

		for (request in requests) {
			addRequestRow(requestsElem, request)
		}
	}

	private fun addRequestRow(list: Div, request: AppTokenRequestData) {

		val row = Div(classes = setOf("apps-card", "request"))
		val allowButton = Button("Allow", icon = "fas fa-check", style = ButtonStyle.PRIMARY)
			.apply {
				title = "Grant this app access to your account."
			}
		val denyButton = Button("Deny", icon = "fas fa-times", style = ButtonStyle.OUTLINEDANGER)
			.apply {
				title = "Don't grant this app to access your account and delete the request."
			}

		fun useButtons(block: suspend () -> Unit) {
			allowButton.enabled = false
			denyButton.enabled = false
			AppScope.launch {
				try {
					block()
				} catch (t: Throwable) {
					Toast.error(t.message ?: "(unknown error)")
				} catch (err: dynamic) {
					Toast.error("$err")
				} finally {
					allowButton.enabled = true
					denyButton.enabled = true
				}
			}
		}

		// wire up events
		allowButton.onClick {
			useButtons {
				val acceptance = Services.apps.acceptTokenRequest(request.requestId)
				requests.remove(request)
				apps.add(acceptance.tokenInfo)
				showToken(row, request, acceptance.token)
				updateApps()
			}
		}
		denyButton.onClick {
			useButtons {
				Services.apps.rejectTokenRequest(request.requestId)
				requests.remove(request)
				row.parent?.remove(row)
				Toast.success("Denied request from ${request.appName}")
			}
		}

		// layout the UI
		list.add(row)
		cardHeader(row, request.appName, "Awaiting approval", null)
		addPermissions(row, "Requested permissions", request.permissions)
		row.div(classes = setOf("apps-card-footer")) {
			add(denyButton)
			add(allowButton)
		}
	}

	private fun updateApps() {

		appsElem.removeAll()

		if (apps.isEmpty()) {
			appsElem.div("No connected apps.", classes = setOf("admin-card", "empty"))
			return
		}

		for (app in apps) {
			addAppRow(appsElem, app)
		}
	}

	private fun addAppRow(list: Div, app: AppTokenData) {

		val row = Div(classes = setOf("apps-card", "app"))
		val revokeButton = Button("Revoke", icon = "fas fa-trash", style = ButtonStyle.OUTLINEDANGER)
			.apply {
				title = "No longer allow this app to access your account."
			}

		fun useButtons(block: suspend () -> Unit) {
			revokeButton.enabled = false
			AppScope.launch {
				try {
					block()
				} catch (t: Throwable) {
					Toast.error(t.message ?: "(unknown error)")
				} catch (err: dynamic) {
					Toast.error("$err")
				} finally {
					revokeButton.enabled = true
				}
			}
		}

		// wire up events
		revokeButton.onClick {
			useButtons {
				Services.apps.revokeToken(app.tokenId)
				apps.remove(app)
				row.parent?.remove(row)
				Toast.success("Revoked access for ${app.appName}")
			}
		}

		// layout the UI
		list.add(row)
		cardHeader(row, app.appName, "Connected", "succeeded")
		addPermissions(row, "Granted permissions", app.permissions)
		row.div(classes = setOf("apps-card-footer")) {
			add(revokeButton)
		}
	}

	private fun cardHeader(card: Container, appName: String, status: String, statusClass: String?) {
		card.div(classes = setOf("apps-card-header")) {
			span(classes = setOf("apps-card-icon")) {
				icon("fas fa-puzzle-piece")
			}
			span(appName, classes = setOf("name"))
			span(status, classes = setOfNotNull("admin-status", statusClass))
		}
	}

	private fun addPermissions(container: Container, heading: String, permissions: List<AppPermissionData>) {
		container.div(classes = setOf("apps-card-body")) {
			div(heading, classes = setOf("apps-perms-label"))
			div(classes = setOf("apps-permissions")) {
				for (permission in permissions) {
					span(permission.appPermissionId, classes = setOf("title"))
					span(permission.description, classes = setOf("description"))
				}
			}
		}
	}

	private fun showToken(row: Div, request: AppTokenRequestData, token: String) {

		row.removeAll()

		cardHeader(row, request.appName, "Approved", "succeeded")
		row.div(classes = setOf("apps-card-body", "apps-token")) {
			p("Copy this token into the app to complete the connection:")
			add(CopyText(token, "Copied app token to the clipboard"))
			div(classes = setOf("admin-notice", "warn")) {
				+"""
					|This token will be shown only once right here.
					|Once you leave this page, the token will no longer be available.
					|If you lose your token and still need to connect your app,
					|you will need to revoke the app (down below) and then have the app request a new token.
				""".trimMargin()
			}
		}
	}
}
