package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.form.select.SelectInput
import io.kvision.form.select.SelectRemoteInput
import io.kvision.form.text.TextInput
import io.kvision.html.*
import io.kvision.modal.Alert
import io.kvision.modal.Modal
import io.kvision.toast.Toast
import kotlinx.coroutines.delay
import org.w3c.dom.HTMLElement


/** Shared project actions for the dashboard kebab and the project-page toolbar menu. */
object ProjectActions {

	private val pendingDeleteKeys = mutableSetOf<String>()

	fun key(project: ProjectData): String =
		"${project.owner.id}/${project.projectId}"

	fun isPendingDelete(project: ProjectData): Boolean =
		key(project) in pendingDeleteKeys

	private fun markPendingDelete(project: ProjectData) {
		pendingDeleteKeys.add(key(project))
	}

	private fun clearPendingDelete(project: ProjectData) {
		pendingDeleteKeys.remove(key(project))
	}

	fun isStarred(project: ProjectData): Boolean =
		key(project) in Storage.starredProjectKeys

	fun setStarred(project: ProjectData, starred: Boolean) {
		val keys = Storage.starredProjectKeys.toMutableSet()
		if (starred) {
			keys.add(key(project))
		} else {
			keys.remove(key(project))
		}
		Storage.starredProjectKeys = keys
	}

	fun menuItems(
		project: ProjectData,
		includeStar: Boolean = true,
		onStarredChanged: (Boolean) -> Unit = {},
		onRenamed: (ProjectData) -> Unit = {},
		onSlurmLoginChanged: (ProjectData) -> Unit = {},
		onDeleted: () -> Unit = {},
		onDeleteFailed: () -> Unit = {},
		onTransferStarted: (ProjectTransferData) -> Unit = {},
	): List<RowActionsMenu.Item> = buildList {
		if (includeStar) {
			val starred = isStarred(project)
			add(RowActionsMenu.Item(
				if (starred) "Unstar" else "Star",
				if (starred) "fas fa-star" else "far fa-star",
			) {
				val nowStarred = !isStarred(project)
				setStarred(project, nowStarred)
				onStarredChanged(nowStarred)
			})
		}
		if (project.canWrite()) {
			add(RowActionsMenu.Item("Rename", "fas fa-i-cursor") {
				showRename(project, onRenamed)
			})
			add(RowActionsMenu.Item("SLURM cluster", "fas fa-server") {
				showSlurmLogin(project, onSlurmLoginChanged)
			})
			add(RowActionsMenu.Item("Sharing", "fas fa-share-alt") {
				showSharing(project)
			})
		}
		add(RowActionsMenu.Item("Get location", "fas fa-location-arrow") {
			PathPopup.show("Project filesystem location", project.path)
		})
		if (project.canWrite()) {
			add(RowActionsMenu.Item("Export project", "fas fa-file-export") {
				ProjectExportDialog(project, emptyList(), onTransferStarted).show()
			})
		}
		if (project.canWrite() && !isPendingDelete(project)) {
			add(RowActionsMenu.Item("Delete", "fas fa-trash-alt") {
				confirmDelete(project, onDeleted, onDeleteFailed)
			})
		}
	}

	fun addKebabButton(
		container: Container,
		classes: Set<String> = setOf("row-actions-trigger", "project-actions-trigger"),
		title: String = "Project actions",
		items: () -> List<RowActionsMenu.Item>,
	): Button {
		val menuButton = container.button("", icon = "fas fa-ellipsis-v", classes = classes)
		menuButton.title = title
		menuButton.onClick { e ->
			e.stopPropagation()
			(menuButton.getElement() as? HTMLElement)?.let { anchor ->
				RowActionsMenu.toggle(anchor, items())
			}
		}
		return menuButton
	}

	fun showRename(project: ProjectData, onRenamed: (ProjectData) -> Unit) {
		val win = Modal(
			caption = "Rename project",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup")
		)
		val nameText = TextInput(value = project.projectName)
		win.add(nameText)
		val errorsElem = win.div()
		val renameButton = Button("Rename")
		win.addButton(renameButton)

		fun submit() {
			val name = nameText.value?.trim().orEmpty()
			if (name.isEmpty()) {
				return
			}
			renameButton.disabled = true
			AppScope.launch {
				try {
					val updated = Services.projects.rename(project.owner.id, project.projectId, name)
					win.hide()
					onRenamed(updated)
					Toast.success("Project renamed")
				} catch (t: Throwable) {
					errorsElem.removeAll()
					errorsElem.errorMessage(t)
				} finally {
					renameButton.disabled = false
				}
			}
		}

		renameButton.onClick { submit() }
		nameText.onEnter { submit() }
		win.show()
	}

	fun showSlurmLogin(project: ProjectData, onChanged: (ProjectData) -> Unit) {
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
			val current = project.slurmLogin ?: logins.firstOrNull { it.default }?.id ?: logins.first().id
			if (logins.size == 1) {
				val only = logins.first()
				body.p("Jobs in this project are submitted through ${only.name}.")
				only.host?.let { body.p("Login node: $it") }
				return@launch
			}
			body.p(
				"New jobs in this project are submitted through this login node. " +
					"The project folder must be visible on that cluster. " +
					"Jobs that are already submitted stay on the login node that accepted them."
			)
			val select = SelectInput(
				logins.map { login ->
					val suffix = if (login.default) " (default)" else ""
					login.id to "${login.name}$suffix"
				}
			).apply {
				value = current
			}
			body.add(select)
			saveButton.disabled = false
			saveButton.onClick {
				saveButton.disabled = true
				AppScope.launch {
					try {
						val updated = Services.projects.setSlurmLogin(
							project.owner.id,
							project.projectId,
							select.value
						)
						win.hide()
						onChanged(updated)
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

	fun confirmDelete(project: ProjectData, onDeleted: () -> Unit, onDeleteFailed: () -> Unit = {}) {
		AppScope.launch {
			val blockCount = try {
				Services.projects.getProjectStats(project.owner.id, project.projectId).blockCount
			} catch (t: Throwable) {
				t.reportError()
				null
			}
			val blocksWarning = when (blockCount) {
				null -> "This will delete all blocks in the project."
				0 -> "This project has no blocks."
				1 -> "This will delete 1 block in the project."
				else -> "This will delete $blockCount blocks in the project."
			}
			confirmDeleteWithWarning(
				caption = "Delete project?",
				question = "Are you sure you want to delete the project: ${project.numberedName}",
				warning = "$blocksWarning This operation cannot be undone.",
			) {
				AppScope.launch delete@{
					// Hide the card/page before the toast or RPC so a second delete
					// cannot be issued while cleanup is still running.
					markPendingDelete(project)
					onDeleted()
					val projectLabel = project.projectNumber?.let { "P$it" } ?: "P??"
					val progress = try {
						ProjectDeleteProgressToast(projectLabel)
					} catch (t: Throwable) {
						t.reportError()
						null
					}
					if (progress != null) {
						delay(50)
					}
					try {
						Services.projects.delete(project.owner.id, project.projectId)
					} catch (t: Throwable) {
						clearPendingDelete(project)
						progress?.close()
						Alert.show(
							caption = "Error deleting project",
							text = t.message ?: "Unknown error"
						)
						onDeleteFailed()
						return@delete
					}
					progress?.close()
					setStarred(project, false)
					clearPendingDelete(project)
					Toast.success(
						"Project deleted. File cleanup may continue in the background.",
						options = bottomLeftToastOptions,
					)
				}
			}
		}
	}

	fun showSharing(project: ProjectData) {
		Modal(
			caption = "Project sharing",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "project-sharing-popup")
		).apply modal@{

			h1("Project:")
			p(project.numberedName)

			h1("Shared With:")
			val sharedUsersElem = P(classes = setOf("shared-users"))
			add(sharedUsersElem)
			val notSharedElem = Span("This project is not shared with anyone", classes = setOf("empty"))

			val userSelect = SelectRemoteInput(
				FormServiceManager,
				IFormService::users
			)
			val addUserButton = Button("Add", icon = "fas fa-user-plus", classes = setOf("add-user-button")).apply {
				enabled = false
			}
			div(classes = setOf("add-user")) {
				add(userSelect)
				add(addUserButton)
			}

			AppScope.launch load@{

				val loading = sharedUsersElem.loading("loading ...")
				val sharedUsers = try {
					Services.projects.getSharedUsers(project.owner.id, project.projectId)
						.toMutableList()
				} catch (t: Throwable) {
					sharedUsersElem.errorMessage(t)
					return@load
				} finally {
					sharedUsersElem.remove(loading)
				}

				fun updateEmpty() {
					val showingEmpty = sharedUsersElem.getChildren().any { it === notSharedElem }
					val showingOthers = sharedUsersElem.getChildren().any { it !== notSharedElem }
					if (!showingOthers && !showingEmpty) {
						sharedUsersElem.add(notSharedElem)
					} else if (showingOthers && showingEmpty) {
						sharedUsersElem.remove(notSharedElem)
					}
				}

				fun showUserChip(user: UserData): ButtonChip {

					val chip = sharedUsersElem.buttonChip("fas fa-times") {
						content = user.name ?: "(unknown user with id = ${user.id})"
					}
					updateEmpty()

					chip.button.onClick {

						chip.waiting = true

						AppScope.launch {

							try {
								Services.projects.unsetSharedUser(project.owner.id, project.projectId, user.id)
							} catch (t: Throwable) {
								t.reportError()
								Toast.error("Failed to unshare with user:", t.message ?: "(unknown reason)")
								return@launch
							}

							sharedUsers.remove(user)
							sharedUsersElem.remove(chip)
							updateEmpty()
						}
					}

					return chip
				}

				for (user in sharedUsers) {
					showUserChip(user)
				}

				userSelect.onEvent {
					change = {
						addUserButton.enabled = userSelect.value != null
					}
				}
				addUserButton.onClick {

					val userId = userSelect.value
						?: return@onClick
					val userName = userSelect.valueOption
						?.textContent
						?: return@onClick
					val user = UserData(userId, userName)

					if (user in sharedUsers) {
						return@onClick
					}

					userSelect.value = null
					addUserButton.enabled = false

					val chip = showUserChip(user)
					chip.waiting = true

					AppScope.launch set@{

						try {
							Services.projects.setSharedUser(project.owner.id, project.projectId, user.id)
						} catch (t: Throwable) {
							t.reportError()
							Toast.error("Failed to share with user:", t.message ?: "(unknown reason)")
							sharedUsersElem.remove(chip)
							updateEmpty()
							return@set
						}

						sharedUsers.add(user)
						chip.waiting = false
					}
				}
			}

			val okButton = Button("Ok")
			okButton.onClick {
				this@modal.hide()
			}
			addButton(okButton)

			show()
		}
	}
}
