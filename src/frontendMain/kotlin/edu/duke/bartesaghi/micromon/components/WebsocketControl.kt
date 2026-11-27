package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.services.WebsocketConnector
import io.kvision.core.Trigger
import io.kvision.html.*
import js.getHTMLElement
import kotlinx.browser.document
import kotlinx.html.*
import kotlinx.html.dom.create
import kotlinx.html.js.onClickFunction


class WebsocketControl(val connector: WebsocketConnector) : Div(classes = setOf("websocket-control")) {

	private var icon: Icon? = null

	/** When true, a normal stream end should not show the disconnected warning icon. */
	var suppressDisconnectedIndicator: Boolean = false

	init {
		connector.onStateChange = { _, ex -> update(ex) }
	}

	private fun update(t: Throwable?) {

		// if for some reason this control isn't in the real DOM yet, the popover stuff won't work
		// try to warn about failures early
		if (getHTMLElement() == null) {
			console.warn("WebsocketControl not in real DOM yet, popover functions are likely to fail, this is probably some kind of race condition?")
		}

		// for the DSLs that can't reference this scope
		val connector = connector

		// close any existing popovers
		icon?.closePopover()

		removeAll()

		fun reconnect() {
			AppScope.launch {
				connector.connect()
			}
		}

		fun disconnect() {
			connector.disconnect()
		}

		// the connector is getting the connection back by itself: say that updates are paused,
		// but there's nothing for the user to do about it
		if (connector.reconnecting && connector.state != WebsocketConnector.State.Connected) {

			if (suppressDisconnectedIndicator) {
				icon = null
				visible = false
				return
			}

			visible = true
			t?.reportError()
			icon = icon("fas fa-exclamation-triangle").apply {
				title = "Connection to the server lost, reconnecting…"
			}
			return
		}

		when (connector.state) {

			WebsocketConnector.State.Disconnected -> {

				if (suppressDisconnectedIndicator) {
					icon = null
					visible = false
					return
				}

				// quiet-when-healthy: only the disconnected state is worth showing the user,
				// since it's the only state that interrupts streaming updates and offers a recovery action.
				// show a single, consistent warning badge regardless of whether the disconnection was clean or due to an error.
				visible = true

				// log any error directly to the console, just in case any devs are looking
				t?.reportError()

				icon = icon("fas fa-exclamation-triangle")
					.apply {
						title = "Disconnected from the server — click to reconnect"
						popover(triggers = setOf(Trigger.CLICK), offset = 0 to 8) {
							document.create.div {
								p {
									+"You are not connected to the server and will not receive any streaming updates until you reconnect."
								}
								p {
									button {
										classes = setOf("btn", "btn-primary")
										+"Reconnect"
										onClickFunction = {
											closePopover()
											reconnect()
										}
									}
								}
								connector.finalIdleReport?.let { idle ->
									p {
										+"This connection was open for "
										+idle.openSeconds.formatSecondsDuration()
										+" and was idle for "
										+idle.idleSeconds.formatSecondsDuration()
										+" of a possible "
										+idle.timeoutSeconds.formatSecondsDuration()
										+"."
									}
								}

								// only surface the error details when the disconnection was caused by one
								if (t != null) {
									p {
										+"Additionally, the disconnection occurred because of an error:"
									}
									p {
										t.message
											?.let {
												pre {
													classes = setOf("error-message")
													+it
												}
											} ?: run {
												div {
													classes = setOf("error-message")
													+"(no error message)"
												}
											}
									}
									p {
										+"Type: "
										pre {
											classes = setOf("error-type")
											+(t::class.simpleName ?: t::class.toString())
										}
									}
								}
							}
						}
					}
			}

			// the healthy and transient states are intentionally rendered as nothing,
			// to keep the UI quiet unless the user actually needs to take action
			WebsocketConnector.State.Connecting,
			WebsocketConnector.State.Connected,
			WebsocketConnector.State.Disconnecting -> {
				icon = null
				visible = false
			}
		}
	}
}
