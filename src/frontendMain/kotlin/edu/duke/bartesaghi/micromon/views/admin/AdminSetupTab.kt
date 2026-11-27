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
		div(classes = setOf("admin-sheet", "admin-setup")) {
			p("Configuration file: ${status.configPath}", classes = setOf("admin-meta"))
			if (!status.formsEnabled) {
				div(
					"Sign-in is off, so these forms are disabled. Use the nextpyp config commands below.",
					classes = setOf("admin-notice")
				)
			}
			val gridClasses = if (status.formsEnabled) {
				setOf("admin-setup-grid")
			} else {
				setOf("admin-setup-grid", "single")
			}
			div(classes = gridClasses) {
				showChecklist(status)
				if (status.formsEnabled) {
					div(classes = setOf("admin-setup-side")) {
						showWebsite(status)
						showLimits(status.limits)
					}
				}
			}
		}
	}

	/** One card, one compact row per item: title on the left, what it means and the command on the right. */
	private fun Container.showChecklist(status: SetupStatus) {
		div(classes = setOf("admin-card", "admin-setup-checklist")) {
			div(classes = setOf("admin-card-head")) {
				h3("Checklist")
				val todo = status.items.count { it.pending }
				if (todo > 0) {
					span("$todo still to do", classes = setOf("admin-status", "todo"))
				} else {
					span("All done", classes = setOf("admin-status", "succeeded"))
				}
			}
			status.items.forEach { item ->
				val classes = if (item.pending) {
					setOf("admin-setup-item", "pending")
				} else {
					setOf("admin-setup-item")
				}
				div(classes = classes) {
					div(classes = setOf("admin-setup-item-title")) {
						// one class name per entry: the browser refuses a class name that holds a space
						val icon = if (item.pending) "fa-exclamation-circle" else "fa-check-circle"
						span(classes = setOf("admin-setup-item-icon", "fas", icon))
						span(item.title)
					}
					div(classes = setOf("admin-setup-item-body")) {
						p(item.detail)
						div(item.command, classes = setOf("admin-command"))
					}
				}
			}
		}
	}

	private fun saved() {
		Alert.show(
			caption = "Saved",
			text = "Run nextpyp config apply, then nextpyp restart."
		)
	}

	/** Data folders and the alarm link URL: one field and its Save button per row. */
	private fun Container.showWebsite(status: SetupStatus) {
		div(classes = setOf("admin-card", "admin-setup-form")) {
			h3("Website")

			div(classes = setOf("admin-inline-field")) {
				val binds: Text = text {
					label = "Data folder to add"
					placeholder = "/path/to/data"
				}
				button("Save", "fas fa-save").onClick {
					val path = binds.value ?: ""
					if (path.isBlank()) {
						return@onClick
					}
					AppScope.launch {
						try {
							Services.admin.savePendingConfig(listOf(PendingChange("pyp.binds", path)))
							saved()
						} catch (t: Throwable) {
							errorMessage(t)
						}
					}
				}
			}

			div(classes = setOf("admin-inline-field")) {
				val publicUrl: Text = text(value = status.publicUrl.ifBlank { null }) {
					label = "Public website URL for alarms"
					placeholder = "https://nextpyp.example.edu"
				}
				button("Save", "fas fa-save").onClick {
					val value = publicUrl.value?.trim().orEmpty()
					AppScope.launch {
						try {
							Services.admin.savePendingConfig(listOf(PendingChange("web.publicUrl", value)))
							saved()
						} catch (t: Throwable) {
							errorMessage(t)
						}
					}
				}
			}
			p(
				"Alarm notifications link to this URL (web.publicUrl). Leave it blank to use web.webhost." +
				" It does not change the cluster callback URL.",
				classes = setOf("admin-meta")
			)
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
			val grid = div(classes = setOf("admin-limit-grid"))
			val fields = limits.map { limit ->
				val shown = limit.pending ?: limit.value
				val waiting = limit.pending != null && limit.pending != limit.value
				val note = if (waiting) {
					" Saved, waiting for nextpyp config apply. Now: ${limit.value.ifEmpty { "no limit" }}."
				} else {
					""
				}
				val cellClasses = buildSet {
					add("admin-limit")
					if (limit.isBool) add("wide")
					if (waiting) add("waiting")
				}
				var input: () -> String = { "" }
				grid.div(classes = cellClasses) {
					input = if (limit.isBool) {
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
						saved()
					} catch (t: Throwable) {
						errors.errorMessage(t)
					}
				}
			}
		}
	}
}
