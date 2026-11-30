package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.services.WebsocketConnector
import io.kvision.html.*
import js.getHTMLElement


/**
 * Follows one websocket connection for the page it sits in.
 *
 * It draws nothing where it is placed: a lost connection is reported in the
 * [ConnectionBanner] under the page header, which is where people look, with room to say
 * what happened and a button to reconnect. The control stays in the page so the banner
 * can tell whether the page that owns the connection is still on screen.
 */
class WebsocketControl(val connector: WebsocketConnector) : Div(classes = setOf("websocket-control")) {

	/** When true, a normal stream end should not be reported as a lost connection. */
	var suppressDisconnectedIndicator: Boolean = false
		set(value) {
			if (field != value) {
				field = value
				ConnectionBanner.refresh()
			}
		}

	/** The error that ended the last connection, if one did. */
	var lastError: Throwable? = null
		private set

	/** True after the connection went down, until it is back or closed for good: a manual reconnect stays in the banner. */
	var wasDown: Boolean = false
		private set

	init {
		connector.onStateChange = { state, ex -> update(state, ex) }
		ConnectionBanner.register(this)
	}

	private fun update(state: WebsocketConnector.State, t: Throwable?) {
		when (state) {
			WebsocketConnector.State.Connected -> {
				lastError = null
				wasDown = false
			}
			WebsocketConnector.State.Disconnected -> {
				if (connector.closedByCaller) {
					// the page is done with this connection: nothing to report
					wasDown = false
					lastError = null
				} else {
					wasDown = true
					if (t != null) {
						// log the error to the console, just in case any devs are looking
						t.reportError()
						lastError = t
					}
				}
			}
			else -> Unit
		}
		ConnectionBanner.refresh()
	}

	/** True while this page is in the document. */
	fun isOnPage(): Boolean =
		getHTMLElement()?.asDynamic()?.isConnected == true
}
