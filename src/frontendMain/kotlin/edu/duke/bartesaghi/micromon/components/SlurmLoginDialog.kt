package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.form.select.SelectInput
import io.kvision.html.*
import io.kvision.modal.Modal
import io.kvision.toast.Toast


/**
 * Pick the SLURM login node (cluster) that a project's or session's jobs are submitted through.
 * Shared by projects and sessions.
 */
object SlurmLoginDialog {

	/**
	 * @param subject what the jobs belong to, eg "this project", for the single-login message
	 * @param explanation shown above the selector when there is a choice to make
	 * @param current the stored login id, or null for the server default
	 * @param save stores the chosen login id
	 * @param onSaved called after a successful save, with the chosen login id
	 */
	fun show(
		subject: String,
		explanation: String,
		current: String?,
		save: suspend (String) -> Unit,
		onSaved: (String) -> Unit = {},
	) {
		val win = Modal(
			caption = "SLURM cluster",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup")
		)
		val body = win.div()
		val errorsElem = win.div()
		val saveButton = Button("Save").also { win.addButton(it) }
		saveButton.disabled = true
		win.show()
		AppScope.launch {
			val logins = try {
				Services.projects.slurmLogins()
			} catch (t: Throwable) {
				errorsElem.errorMessage(t)
				return@launch
			}
			body.removeAll()
			if (logins.isEmpty()) {
				body.p("This server is not submitting jobs through SLURM.")
				return@launch
			}
			if (logins.size == 1) {
				val only = logins.first()
				body.p("Jobs in $subject are submitted through ${only.name}.")
				only.host?.let { body.p("Login node: $it") }
				return@launch
			}
			body.p(explanation)
			val select = SelectInput(
				logins.map { login ->
					val suffix = if (login.default) " (default)" else ""
					login.id to "${login.name}$suffix"
				}
			).apply {
				value = current ?: logins.firstOrNull { it.default }?.id ?: logins.first().id
			}
			body.add(select)
			saveButton.disabled = false
			saveButton.onClick {
				val chosen = select.value ?: return@onClick
				saveButton.disabled = true
				AppScope.launch {
					try {
						save(chosen)
						win.hide()
						onSaved(chosen)
						Toast.success("SLURM cluster updated")
					} catch (t: Throwable) {
						errorsElem.removeAll()
						errorsElem.errorMessage(t)
						saveButton.disabled = false
					}
				}
			}
		}
	}
}
