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
import io.kvision.html.button
import io.kvision.html.div
import io.kvision.html.h3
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
		addCssClass("tab")
		div(classes = setOf("admin-sheet")) {
			p("Configuration file: ${status.configPath}", classes = setOf("admin-meta"))
			if (!status.formsEnabled) {
				div(
					"Sign-in is off, so these forms are disabled. Use the nextpyp config commands below.",
					classes = setOf("admin-notice")
				)
			}
			status.items.forEach { item ->
				val classes = if (item.pending) {
					setOf("admin-card", "pending")
				} else {
					setOf("admin-card")
				}
				div(classes = classes) {
					div(classes = setOf("admin-card-head")) {
						h3(item.title)
						if (item.pending) {
							span("Still to do", classes = setOf("admin-status", "todo"))
						}
					}
					p(item.detail)
					div(item.command, classes = setOf("admin-command"))
				}
			}
			if (status.formsEnabled) {
				div(classes = setOf("admin-card", "admin-setup-form")) {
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

				div(classes = setOf("admin-card", "admin-setup-form")) {
					h3("Alarm links")
					p("Browser URL used in alarm notifications (web.publicUrl). Leave blank to use web.webhost. This does not change the cluster callback URL.")
					val publicUrl: Text = text(value = status.publicUrl.ifBlank { null }) {
						label = "Public website URL for alarms"
						placeholder = "https://nextpyp.example.edu"
					}
					button("Save alarm link URL", "fas fa-save").onClick {
						val value = publicUrl.value?.trim().orEmpty()
						AppScope.launch {
							try {
								Services.admin.savePendingConfig(listOf(PendingChange("web.publicUrl", value)))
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
	}
}
