package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.CreateFolderChooser
import edu.duke.bartesaghi.micromon.components.forms.enableClickIf
import edu.duke.bartesaghi.micromon.components.forms.enabled
import edu.duke.bartesaghi.micromon.components.forms.onEnter
import edu.duke.bartesaghi.micromon.components.forms.setSubmitButton
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticleSessionView
import edu.duke.bartesaghi.micromon.views.TomographySessionView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.form.formPanel
import io.kvision.form.text.Text
import io.kvision.form.text.TextInput
import io.kvision.html.*
import io.kvision.modal.Modal
import io.kvision.toast.Toast
import org.w3c.dom.events.MouseEvent


/** Icon action buttons for session views, matching the block view status bar. */
object SessionActionsMenu {

	private fun Container.actionButton(
		label: String = "",
		icon: String? = null,
		block: Button.() -> Unit = {},
	): Button = button(label, icon = icon).apply {
		addCssClass(if (label.isEmpty()) "block-action-btn-icon" else "block-action-btn")
		block()
	}

	fun build(
		container: Container,
		viewport: Viewport,
		session: SessionData,
		onRenamed: suspend (SessionData) -> Unit,
		onClearData: suspend (SessionDaemon) -> Unit = {},
		onFilesDeleted: () -> Unit = {},
		onDeleted: () -> Unit = {},
	): SessionBarActions {
		val canWrite = SessionPermission.Write in session.permissions
		val canRead = SessionPermission.Read in session.permissions

		fun stopBarDismiss(event: MouseEvent) {
			event.stopPropagation()
		}

		if (canWrite) {
			container.actionButton(icon = "fas fa-i-cursor") {
				title = "Rename this session"
				onEvent { mousedown = ::stopBarDismiss }
				enableClickIf(canWrite) {
					showRename(session, onRenamed)
				}
			}
		}

		if (canRead) {
			container.add(PathPopup.button("${session.numberedName} filesystem location", session.path).apply {
				addCssClass("block-action-btn-icon")
				onEvent { mousedown = ::stopBarDismiss }
			})
		}

		if (canWrite) {
			container.actionButton(icon = "far fa-clone") {
				title = "Make a copy of this session's settings"
				onEvent { mousedown = ::stopBarDismiss }
				enableClickIf(canWrite) {
					showCopy(viewport, session)
				}
			}
		}

		val deleteFilesTitle = "Delete files and data produced by this session, but keep the session configuration"
		val deleteSessionTitle = "Delete this session"
		val deleteFilesButton = if (canWrite) {
			container.actionButton(icon = "fas fa-eraser") {
				title = deleteFilesTitle
				onEvent { mousedown = ::stopBarDismiss }
				enableClickIf(canWrite) {
					showDeleteFilesAndData(session, onClearData, onFilesDeleted)
				}
			}
		} else {
			null
		}

		val deleteSessionButton = if (canWrite) {
			container.actionButton(icon = "fas fa-trash") {
				title = deleteSessionTitle
				onEvent { mousedown = ::stopBarDismiss }
				enableClickIf(canWrite) {
					showDelete(session, onDeleted)
				}
			}
		} else {
			null
		}

		return SessionBarActions(
			canWrite = canWrite,
			deleteFiles = deleteFilesButton,
			deleteSession = deleteSessionButton,
			deleteFilesTitle = deleteFilesTitle,
			deleteSessionTitle = deleteSessionTitle,
		)
	}

	private fun showRename(session: SessionData, onRenamed: suspend (SessionData) -> Unit) {
		val win = Modal(
			caption = "Rename",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup")
		)
		val nameText = TextInput(value = session.name)
		win.add(nameText)
		val renameButton = Button("Rename")
		win.addButton(renameButton)

		fun submit() {
			val name = nameText.value?.trim().orEmpty()
			if (name.isEmpty()) {
				return
			}
			win.hide()
			AppScope.launch {
				val args = session.newestArgs ?: run {
					Toast.error("Session settings are unavailable.")
					return@launch
				}
				try {
					val updated = when (session) {
						is SingleParticleSessionData -> {
							val spaArgs = args as SingleParticleSessionArgs
							Services.singleParticleSessions.edit(
								session.sessionId,
								spaArgs.copy(name = name),
							)
						}
						is TomographySessionData -> {
							val tomoArgs = args as TomographySessionArgs
							Services.tomographySessions.edit(
								session.sessionId,
								tomoArgs.copy(name = name),
							)
						}
					}
					onRenamed(updated)
					Toast.success("Session renamed")
				} catch (t: Throwable) {
					t.reportError()
					Toast.error(t.message ?: "Failed to rename session")
				}
			}
		}
		renameButton.onClick { submit() }
		nameText.onEnter { submit() }
		win.show()
	}

	private fun showCopy(viewport: Viewport, session: SessionData) {
		Modal(
			caption = "Copy session settings",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "session-copy-form")
		).apply modal@{

			val nameText = Text(
				label = "Name",
				value = "Copy of ${session.name}"
			)

			val folderChooser = CreateFolderChooser(
				value = Paths.pop(session.path)
					.let { (parent, name) ->
						Paths.join(listOf(parent ?: ".", "copy_of_$name"))
					}
			).control("Folder")

			val form = formPanel<CopySessionArgs>(classes = setOf("grid")) {
				add(CopySessionArgs::name, nameText, required = true)
				add(CopySessionArgs::path, folderChooser, required = true)
			}
			val errorsElem = div()
			val copyButton = Button("Copy").onClick copy@{

				if (!form.validate()) {
					return@copy
				}
				val args = form.getData()

				disabled = true

				AppScope.launch {
					val newSession = try {
						when (session) {
							is SingleParticleSessionData -> Services.singleParticleSessions.copy(session.sessionId, args)
							is TomographySessionData -> Services.tomographySessions.copy(session.sessionId, args)
						}
					} catch (t: Throwable) {
						errorsElem.removeAll()
						errorsElem.errorMessage(t)
						disabled = false
						return@launch
					}

					this@modal.hide()

					when (newSession) {
						is SingleParticleSessionData -> SingleParticleSessionView.go(viewport, newSession)
						is TomographySessionData -> TomographySessionView.go(viewport, newSession)
					}
				}
			}
			add(form)
			add(errorsElem)
			addButton(copyButton)

			form.setSubmitButton(copyButton)

			show()
		}
	}

	private fun showDeleteFilesAndData(
		session: SessionData,
		onClearData: suspend (SessionDaemon) -> Unit,
		onFilesDeleted: () -> Unit,
	) {
		val win = Modal(
			caption = "Delete session files and data?",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup")
		)
		win.div("Are you sure you want to delete all of the files and data for the session:")
		win.unorderedList {
			element(session.numberedName)
		}
		win.div(classes = setOf("spaced")) {
			content = "The session itself and its configuration will not be deleted. The raw/ folder will be preserved."
		}
		win.addButton(Button("Cancel").onClick { win.hide() })
		win.addButton(Button("Delete").onClick {
			win.hide()
			AppScope.launch {
				try {
					for (daemon in SessionDaemon.subDaemons()) {
						Services.sessions.clear(session.sessionId, daemon, deleteSessionFiles = true)
						onClearData(daemon)
					}
					onFilesDeleted()
					Toast.success("Session files and data deleted", options = jobsPanelToastOptions)
				} catch (t: Throwable) {
					t.reportError()
					Toast.error(t.message ?: "Failed to delete session files and data", options = jobsPanelToastOptions)
				}
			}
		})
		win.show()
	}

	fun confirmDelete(session: SessionData, onConfirm: () -> Unit) {
		val sessionName = session.numberedName
		val groupName = session.newestDisplay?.groupName ?: "(unknown)"
		confirmDeleteWithWarning(
			caption = "Delete session?",
			question = "Are you sure you want to delete the session: \"$sessionName\" for $groupName?",
			warning = "This action will delete all associated data from the database and the filesystem, "
				+ "INCLUDING THE RAW DATA (if you selected the option to *move* the raw data)! "
				+ "This operation cannot be undone.",
			onConfirm = onConfirm,
		)
	}

	private fun showDelete(session: SessionData, onDeleted: () -> Unit) {
		confirmDelete(session) {
			AppScope.launch {
				try {
					when (session) {
						is SingleParticleSessionData -> Services.singleParticleSessions.delete(session.sessionId)
						is TomographySessionData -> Services.tomographySessions.delete(session.sessionId)
					}
					onDeleted()
				} catch (t: Throwable) {
					t.reportError()
					Toast.error(t.message ?: "Failed to delete session")
				}
			}
		}
	}
}

/** Lets the session Start/Cancel chip disable delete actions while daemons are running. */
class SessionBarActions(
	private val canWrite: Boolean,
	private val deleteFiles: Button?,
	private val deleteSession: Button?,
	private val deleteFilesTitle: String,
	private val deleteSessionTitle: String,
) {

	fun setRunning(running: Boolean) {
		val enabled = canWrite && !running
		val runningTitle = "Disabled while the session is running"
		deleteFiles?.enabled = enabled
		deleteFiles?.title = if (running) runningTitle else deleteFilesTitle
		deleteSession?.enabled = enabled
		deleteSession?.title = if (running) runningTitle else deleteSessionTitle
	}
}
