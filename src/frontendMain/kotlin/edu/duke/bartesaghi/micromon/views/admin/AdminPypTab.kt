package edu.duke.bartesaghi.micromon.views.admin

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.enabled
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.services.Services
import edu.duke.bartesaghi.micromon.services.unwrap
import io.kvision.core.Container
import io.kvision.html.*
import io.kvision.modal.Modal
import io.kvision.remote.ServiceException


class AdminPypTab(val elem: Container) {

	companion object {
		const val Title = "PYP/WebRPC Ping"
	}

	private val pingButton = Button(Title).onClick {

		// disable the button while we wait for the ping
		enabled = false

		AppScope.launch {

			// make a popup to show the ping response
			val win = Modal(
				caption = title,
				escape = true,
				closeButton = true,
				classes = setOf("dashboard-popup", "max-height-dialog", "full-width-dialog")
			)
			val loading = win.loading("Sending ping ...")
			win.show()

			try {

				// send the ping request, wait for the response
				val response = Services.admin.pypRpcPing()
					.unwrap()

				// show the response in the popup
				if (response != null) {
					win.div("Result Type: ${response.resultType}")
					win.div("Exit code: ${response.exitCode ?: "(none)"}")
					win.tag(TAG.PRE).content = response.output ?: "(no output)"
				} else {
					win.p("No response was received")
				}

			} catch (ex: ServiceException) {
				val message = ex.message?.takeIf { it.isNotBlank() } ?: "(no reason)"
				if (message.contains("compute container")) {
					win.p(message)
				} else {
					win.p("The ping request could not be sent: $message")
				}
			} finally {

				win.remove(loading)

				// restore the button state
				enabled = true
				icon = null
			}
		}
	}

	init {
		// layout elements
		elem.addCssClass("tab")
		elem.div(classes = setOf("tab-button-bar")) {
			add(pingButton)
		}
		elem.div(classes = setOf("admin-card")) {
			p("Launches a PYP command that just sends a ping request to the website over the RPC channel.")
			p("Useful for determining if PYP can access the website API or not.")
		}
	}
}