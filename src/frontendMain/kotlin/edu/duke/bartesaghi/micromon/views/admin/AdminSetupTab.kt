package edu.duke.bartesaghi.micromon.views.admin

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.LabeledToggle
import edu.duke.bartesaghi.micromon.components.labeledToggle
import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.services.PendingChange
import edu.duke.bartesaghi.micromon.services.Services
import edu.duke.bartesaghi.micromon.services.SetupLimit
import edu.duke.bartesaghi.micromon.services.SetupStatus
import io.kvision.core.Container
import io.kvision.core.onEvent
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

				showLimits(status.limits)
			}
		}
	}

	/**
	 * Keeps only digits as they are typed or pasted, so the field always holds a whole number or nothing.
	 * Every limit is zero or more, so a minus sign is never needed.
	 */
	private fun Text.wholeNumbersOnly() {
		val field = this
		val element = field.input
		element.setAttribute("inputmode", "numeric")
		element.setAttribute("pattern", "[0-9]*")
		element.setAttribute("autocomplete", "off")
		element.onEvent {
			input = {
				val typed = field.value.orEmpty()
				val digits = typed.filter { it in '0'..'9' }
				if (digits != typed) {
					field.value = digits.ifEmpty { null }
				}
			}
		}
	}

	private fun Container.showLimits(limits: List<SetupLimit>) {
		if (limits.isEmpty()) {
			return
		}
		div(classes = setOf("admin-card", "admin-setup-form")) {
			h3("Resource limits")
			p(
				"Limits for a shared site. Users with the Admin permission are not limited." +
				" Leave a number empty for no limit. A job that asks for more is refused with a message that names the limit."
			)

			// start from the saved value when one is waiting, so a second visit shows what will apply
			val fields = limits.map { limit ->
				val shown = limit.pending ?: limit.value
				val waiting = limit.pending != null && limit.pending != limit.value
				val note = if (waiting) {
					" Saved, waiting for nextpyp config apply. Now: ${limit.value.ifEmpty { "no limit" }}."
				} else {
					""
				}
				val input: () -> String = if (limit.isBool) {
					val toggle: LabeledToggle = labeledToggle(value = shown == "true", label = limit.label)
					p(limit.help + note, classes = setOf("admin-meta"))
					({ toggle.value.toString() })
				} else {
					val text: Text = text(value = shown.ifEmpty { null }) {
						label = limit.label
						placeholder = "no limit"
					}
					text.wholeNumbersOnly()
					p(limit.help + note, classes = setOf("admin-meta"))
					({ text.value?.trim().orEmpty() })
				}
				Triple(limit, shown, input)
			}

			// errors go here, not on the button that was clicked
			val errors = div()

			button("Save resource limits", "fas fa-save").onClick {
				errors.removeAll()

				// the fields take only digits, so a number below the minimum is all that is left to catch
				val tooSmall = fields.mapNotNull { (limit, _, input) ->
					val min = limit.min
					val n = input().toIntOrNull()
					if (min != null && n != null && n < min) {
						"${limit.label} must be at least $min, or empty for no limit."
					} else {
						null
					}
				}
				if (tooSmall.isNotEmpty()) {
					tooSmall.forEach { errors.errorMessage(it) }
					return@onClick
				}

				val changes = fields
					.filter { (_, shown, input) -> input() != shown }
					.map { (limit, _, input) -> PendingChange(limit.key, input()) }
				if (changes.isEmpty()) {
					Alert.show(caption = "Nothing changed", text = "The limits are as shown.")
					return@onClick
				}
				AppScope.launch {
					try {
						Services.admin.savePendingConfig(changes)
						Alert.show(
							caption = "Saved",
							text = "Run nextpyp config apply, then nextpyp restart."
						)
					} catch (t: Throwable) {
						errors.errorMessage(t)
					}
				}
			}
		}
	}
}
