package edu.duke.bartesaghi.micromon.views.admin

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.services.PendingChange
import edu.duke.bartesaghi.micromon.services.Services
import edu.duke.bartesaghi.micromon.services.SetupStatus
import io.kvision.core.Container
import io.kvision.form.text.Text
import io.kvision.form.text.text
import io.kvision.html.Button
import io.kvision.html.button
import io.kvision.html.div
import io.kvision.html.h2
import io.kvision.html.p
import io.kvision.html.span
import io.kvision.modal.Alert


class AdminSetupTab(val elem: Container) {

	init {
		AppScope.launch {
			val loading = elem.loading("Reading setup ...")
			val status = try {
				Services.admin.getSetupStatus()
			} catch (t: Throwable) {
				elem.errorMessage(t)
				return@launch
			} finally {
				elem.remove(loading)
			}
			elem.showStatus(status)
		}
	}

	private fun Container.showStatus(status: SetupStatus) {
		h2("Setup")
		p("Configuration file: ${status.configPath}")
		if (status.latestVersion != null) {
			p("nextPYP ${status.latestVersion} is available (this install is ${status.installedVersion ?: "unknown"}). Run sudo nextpyp upgrade.")
		}
		if (status.fetchState != null && status.fetchState != "verified") {
			p("Compute container: ${status.fetchState}. Run nextpyp fetch-status --watch.")
		}
		if (!status.formsEnabled) {
			p("Sign-in is off, so these forms are disabled. Use the nextpyp config commands below.")
		}
		status.items.forEach { item ->
			div {
				h2(item.title)
				p(item.detail)
				p(item.command)
				if (item.pending) {
					span("Still to do")
				}
			}
		}
		if (status.formsEnabled) {
			val binds: Text = text {
				label = "Data folder to add"
			}
			button("Save data folder", "fas fa-save").onClick {
				val path = binds.value ?: ""
				if (path.isBlank()) {
					return@onClick
				}
				AppScope.launch {
					try {
						Services.admin.savePendingConfig(listOf(PendingChange("pyp.binds", path)))
						Alert.show(
							caption = "Saved",
							text = "Run nextpyp config apply, then nextpyp restart."
						)
					} catch (t: Throwable) {
						errorMessage(t)
					}
				}
			}
		}
	}
}
