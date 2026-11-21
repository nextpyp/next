package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.CreateFolderChooser
import edu.duke.bartesaghi.micromon.components.forms.onEnter
import edu.duke.bartesaghi.micromon.components.forms.setSubmitButton
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticleSessionView
import edu.duke.bartesaghi.micromon.views.TomographySessionView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.core.Container
import io.kvision.form.formPanel
import io.kvision.form.text.Text
import io.kvision.form.text.TextInput
import io.kvision.html.*
import io.kvision.modal.Modal
import io.kvision.toast.Toast
import kotlinx.coroutines.delay


/** Overflow kebab for session views, matching the block page status bar. */
object SessionActionsMenu {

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
		val barActions = SessionBarActions()

		// the menu is built from one snapshot of the session, so track the login it saves
		var slurmLogin = session.slurmLogin

		ProjectActions.addKebabButton(
			container,
			classes = setOf("row-actions-trigger", "project-actions-trigger", "block-action-btn-icon"),
			title = "Session actions",
		) {
			val canMutate = canWrite && !barActions.running
			val starred = session.sessionId in Storage.starredSessionKeys
			buildList {
				add(RowActionsMenu.Item(
					if (starred) "Unstar" else "Star",
					if (starred) "fas fa-star" else "far fa-star",
				) {
					val keys = Storage.starredSessionKeys.toMutableSet()
					if (starred) {
						keys.remove(session.sessionId)
					} else {
						keys.add(session.sessionId)
					}
					Storage.starredSessionKeys = keys
				})
				if (canWrite) {
					add(RowActionsMenu.Item("Rename", "fas fa-i-cursor") {
						showRename(session, onRenamed)
					})
					add(RowActionsMenu.Item("Copy settings", "far fa-clone") {
						showCopy(viewport, session)
					})
					add(RowActionsMenu.Item("SLURM cluster", "fas fa-server") {
						SlurmLoginDialog.show(
							subject = "this session",
							explanation = "This session's jobs are submitted through this login node. " +
								"The session folder must be visible on that cluster. " +
								"The change applies the next time the session starts: " +
								"a running session and the jobs it has submitted stay on their current cluster.",
							current = slurmLogin,
							save = { loginId -> Services.sessions.setSlurmLogin(session.sessionId, loginId) },
							onSaved = { loginId -> slurmLogin = loginId }
						)
					})
				}
				if (canRead) {
					add(RowActionsMenu.Item("Get location", "fas fa-location-arrow") {
						PathPopup.show("${session.numberedName} filesystem location", session.path)
					})
				}
				if (canWrite) {
					add(RowActionsMenu.Item(
						"Delete files and data",
						"fas fa-eraser",
						enabled = canMutate,
					) {
						showDeleteFilesAndData(session, onClearData, onFilesDeleted)
					})
					add(RowActionsMenu.Item(
						"Delete",
						"fas fa-trash-alt",
						enabled = canMutate,
					) {
						showDelete(session, onDeleted)
					})
				}
			}
		}

		return barActions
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
				val sessionLabel = session.sessionNumber?.let { "S$it" } ?: "S??"
				val progress = try {
					SessionWipeFilesProgressToast(sessionLabel)
				} catch (t: Throwable) {
					t.reportError()
					null
				}
				// Let the browser paint the progress toast before the (possibly long) RPC.
				if (progress != null) {
					delay(50)
				}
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
				} finally {
					progress?.close()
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

/** Lets the session kebab disable delete actions while daemons are running. */
class SessionBarActions {
	var running: Boolean = false
		private set

	fun setRunning(running: Boolean) {
		this.running = running
	}
}
