package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.lazyTabPanel
import edu.duke.bartesaghi.micromon.services.AdminInfo
import edu.duke.bartesaghi.micromon.services.AuthType
import edu.duke.bartesaghi.micromon.services.ClusterMode
import edu.duke.bartesaghi.micromon.views.admin.*
import kotlinext.js.jsObject
import io.kvision.jquery.JQueryAjaxSettings
import io.kvision.jquery.jQuery
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.form.text.*
import io.kvision.html.*
import io.kvision.modal.Alert
import io.kvision.navbar.navLink


fun Widget.onGoToAdmin() {
	onGo(AdminView.path())
}

class AdminView : View {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.register("^${path()}$") {
				viewport.setView(AdminView())
			}
			routing.register("^/setup$") {
				viewport.setView(AdminView())
			}
		}

		fun path() = "/admin"
		fun setupPath() = "/setup"
	}

	override val routed = Companion
	override val elem = Div(classes = setOf("dock-page", "admin"))

	override fun init(viewport: Viewport) {

		// update the navbar
		viewport.navbarElem.apply {
			navex {
				navLink("Administration", icon = "fas fa-cogs")
					.onGoToAdmin()
			}
		}

		val bar = elem.div(classes = setOf("block-view-bar"))
		bar.h1("Administration")
		val content = elem.div(classes = setOf("block-view-content"))

		AppScope.launch {

			// get the current admin info
			val loadingElem = content.loading("Fetching info ...")
			val info = try {
				Admin.infoAfterBootstrap()
			} catch (t: Throwable) {
				content.errorMessage(t)
				return@launch
			} finally {
				content.remove(loadingElem)
			}

			// what should we show?
			when {
				info.needsBootstrap -> content.bootstrap(info.authType, viewport)
				info.adminLoggedIn -> content.adminTabs(info)
				else -> content.gateMessage(
					icon = "fas fa-user-shield",
					title = "Administrator access required",
					message = "You're not an administrator."
				)
			}
		}
	}

	private fun Container.bootstrap(authType: AuthType, viewport: Viewport) {

		// first-time use of the system
		// so we need to create the initial administrator

		div(classes = setOf("auth-panel")) {

			h2("Create the first administrator")
			p(
				"This website has no accounts yet. Create the administrator, then add another user.",
				classes = setOf("auth-lead")
			)

			var useridText: Text? = null
			var pw1Text: Text? = null
			var pw2Text: Text? = null
			if (authType == AuthType.Login) {
				useridText = text {
					label = "User ID"
				}
				pw1Text = password {
					label = "Password"
				}
				pw2Text = password {
					label = "Password again"
				}
			}

			val usernameText: Text = text {
				label = "Display Name"
			}

			button("Create Administrator", "fas fa-user-shield").onClick click@{

				// Upload the password as a "file" so the JVM backend can
				// read the password into a byte/char buffer instead of a String object.
				// Putting passwords into String objects has known security flaws due to the
				// immutability and caching of JVM strings.
				jQuery.ajax(jsObject<JQueryAjaxSettings> {
					url = "/auth/bootstrap"
					method = "POST"
					contentType = "multipart/form-data; boundary=AaB03x"
					processData = false
					// make a multipart encoding for forms with uploaded files, see HTTP spec:
					// https://www.w3.org/TR/html401/interact/forms.html#h-17.13.4
					data = when (authType) {

						AuthType.ReverseProxy -> """
							|--AaB03x
							|Content-Disposition: form-data; name="username"
							|
							|${usernameText.value}
							|--AaB03x--
						""".trimMargin()

						AuthType.Login -> {

							val pw1 = pw1Text!!.value
							val pw2 = pw2Text!!.value

							// make sure the new passwords match
							if (pw1 != pw2) {
								// TODO: show inline error
								Alert.show(
									caption = "Form Error",
									text = "Passwords don't match"
								)
								return@click
							}

							"""
								|--AaB03x
								|Content-Disposition: form-data; name="userid"
								|
								|${useridText!!.value}
								|--AaB03x
								|Content-Disposition: form-data; name="username"
								|
								|${usernameText.value}
								|--AaB03x
								|Content-Disposition: form-data; name="password"; filename="password.txt"
								|Content-Type: text/plain
								|
								|$pw1
								|--AaB03x--
							""".trimMargin()
						}

						else -> throw Error()
					}
					// HTTP requires CR LF line endings
					.replace("\n", "\r\n")
				}).then(
					doneCallback = { _, _, _ ->
						// The page loaded before this account existed, so drop that answer.
						Admin.info.clear()
						viewport.updateUserChrome()
						Alert.show(
							caption = "Administrator created",
							text = "Add another user from the Users tab. A web account is not a Linux account."
						)
						routing.go(path())
					},
					failCallback = { _, _, error ->
						Alert.show(
							caption = "User creation Failed",
							text = "$error"
						)
					}
				)
			}
		}
	}

	private fun Container.adminTabs(info: AdminInfo) {
		lazyTabPanel {

			addTab("Setup", "fas fa-clipboard-check") { lazyTab ->
				AdminSetupTab(lazyTab.elem)
			}

			if (info.authType.hasUsers || info.debug) {
				addTab("Users", "fas fa-users") { lazyTab ->
					AdminUsersTab(lazyTab.elem, info)
				}
			}

			addTab("Groups", "fas fa-layer-group") { lazyTab ->
				AdminGroupsTab(lazyTab.elem)
			}

			addTab("PYP", "fas fa-microscope") { lazyTab ->
				AdminPypTab(lazyTab.elem)
			}

			addTab("Project Runs", "fas fa-user-cog") { lazyTab ->
				AdminJobsTab(lazyTab.elem, info)
			}

			when (info.clusterMode) {

				ClusterMode.SLURM -> {
					addTab("Templates", "fas fa-file-code") { lazyTab ->
						AdminClusterTemplatesTab(lazyTab.elem)
					}
					addTab("Cluster Queue", "fas fa-list") { lazyTab ->
						AdminSlurmTab(lazyTab.elem)
					}
				}

				ClusterMode.Standalone -> {
					addTab("Standalone Jobs", "fas fa-microchip") { lazyTab ->
						AdminStandaloneTab(lazyTab.elem)
					}
				}

				else -> Unit
			}

			addTab("Performance", "fas fa-tachometer-alt") { lazyTab ->
				AdminPerfTab(lazyTab.elem)
			}
		}
	}
}
