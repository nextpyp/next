package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.iconStyled
import io.kvision.html.Button
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.toast.Toast


/**
 * In a session's settings footer: says that the parameters just saved are not used yet by the
 * daemons that are running, and how to apply them.
 *
 * A running daemon keeps the parameters it was started with. Restart (Daemons panel) hands it the
 * saved ones: the data processed from then on uses them, and pyp redoes the earlier data only for the
 * steps whose parameters changed. Clear processes all the data again with them. A stopped session
 * uses the saved parameters when it starts.
 */
class SessionSettingsNotice : Div(classes = setOf("session-settings-notice")) {

	init {
		visible = false
		iconStyled("fas fa-info-circle", classes = setOf("session-settings-notice-icon"))
		div(classes = setOf("session-settings-notice-text")) {
			content = "Saved. The running daemons still use the previous parameters. " +
				"To apply the new ones, Restart the daemons in the Daemons panel: data processed from then on uses them, " +
				"and existing data is redone only for the steps whose parameters changed. " +
				"To process all the data again with them, Clear the daemon's results instead."
		}
		add(Button("", icon = "fas fa-times", classes = setOf("session-settings-notice-close")).apply {
			title = "Dismiss"
			onClick { this@SessionSettingsNotice.visible = false }
		})
	}

	/**
	 * After the session's parameters were saved.
	 * [differFromInUse]: the saved parameters are not the ones the daemons were last started, restarted or cleared with.
	 */
	fun saved(running: Boolean, differFromInUse: Boolean) {
		visible = running && differFromInUse
		if (running && differFromInUse) {
			Toast.info("Session saved. Restart the daemons to apply the new parameters.")
		} else if (running) {
			Toast.success("Session saved. The running daemons already use these parameters.")
		} else {
			Toast.success("Session saved. The new parameters are used when the session starts.")
		}
	}

	/** A daemon was restarted or cleared, or the session stopped: the saved parameters are used from now on. */
	fun applied() {
		visible = false
	}

	fun runningChanged(running: Boolean) {
		if (!running) {
			visible = false
		}
	}
}
