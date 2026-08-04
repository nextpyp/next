package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.enabled
import edu.duke.bartesaghi.micromon.nodes.WorkflowData
import edu.duke.bartesaghi.micromon.nodes.WorkflowSource
import edu.duke.bartesaghi.micromon.nodes.WorkflowType
import edu.duke.bartesaghi.micromon.nodes.WorkflowUpdateMetaRequest
import edu.duke.bartesaghi.micromon.nodes.toTomlFile
import edu.duke.bartesaghi.micromon.services.FormServiceManager
import edu.duke.bartesaghi.micromon.services.IFormService
import edu.duke.bartesaghi.micromon.services.Services
import edu.duke.bartesaghi.micromon.services.UserData
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.form.select.SelectInput
import io.kvision.form.select.SelectRemoteInput
import io.kvision.form.select.simpleSelect
import io.kvision.form.text.TextInput
import io.kvision.form.text.text
import io.kvision.form.text.textArea
import io.kvision.html.*
import io.kvision.modal.Confirm
import io.kvision.modal.Modal
import io.kvision.toast.Toast
import kotlin.js.Date


/**
 * Lists user-owned (and shared) workflow templates with share / edit / delete actions.
 */
class MyWorkflowsPanel : Div(classes = setOf("my-workflows-panel")) {

	private enum class Ownership(val id: String, val label: String) {
		All("all", "All workflows"),
		Mine("mine", "Mine"),
		Shared("shared", "Shared with me");

		companion object {
			operator fun get(id: String?): Ownership =
				values().find { it.id == id } ?: All
		}
	}

	private val refreshBar = Div(classes = setOf("my-workflows-refresh-bar"))
	private val lastRefreshedSpan = Span("", classes = setOf("last-refreshed"))
	private val statusElem = Span(classes = setOf("refresh-status"))
	private val refreshButton = Button("Refresh", icon = "fas fa-sync").apply {
		title = "Reload the latest workflow templates from the server"
	}
	private val filterBar = Div(classes = setOf("selection", "my-workflows-filters"))
	private val nameSearchInput = TextInput(classes = setOf("search-box")).apply {
		placeholder = "Search workflows..."
	}
	private val ownershipSelect = SelectInput(
		Ownership.values().map { it.id to it.label },
		classes = setOf("sharing")
	).apply {
		value = Ownership.All.id
	}
	private val typeSelect = SelectInput(
		listOf("" to "All types") + WorkflowType.values().map { it.id to it.displayName },
		classes = setOf("type-filter")
	).apply {
		value = ""
	}
	private val filterCountSpan = Span("", classes = setOf("search-results"))
	private val listHost = Div(classes = setOf("my-workflows-list"))
	private var workflows: List<WorkflowData> = emptyList()

	init {
		// Same top-of-tab refresh row as My Jobs (must be added before the list).
		refreshBar.add(lastRefreshedSpan)
		refreshBar.add(statusElem)
		refreshBar.add(refreshButton)
		add(refreshBar)

		filterBar.div(classes = setOf("search-box-container")) {
			add(this@MyWorkflowsPanel.nameSearchInput)
			iconStyled("fas fa-search", classes = setOf("search-box-icon"))
		}
		filterBar.div(classes = setOf("search-second-container")) {
			add(this@MyWorkflowsPanel.ownershipSelect)
			add(this@MyWorkflowsPanel.typeSelect)
			add(this@MyWorkflowsPanel.filterCountSpan)
		}
		add(filterBar)
		add(listHost)

		nameSearchInput.onEvent {
			input = { renderList() }
			change = { renderList() }
		}
		ownershipSelect.onEvent { change = { renderList() } }
		typeSelect.onEvent { change = { renderList() } }

		refreshButton.onClick { reload(showSpinner = true) }
		reload(showSpinner = false)
	}

	fun reload(showSpinner: Boolean = true) {
		refreshButton.disabled = true
		if (showSpinner) {
			statusElem.removeAll()
			statusElem.span(classes = setOf("icon")) { iconStyled("fas fa-spinner fa-pulse") }
			statusElem.span("Refreshing ...")
		}
		listHost.removeAll()
		val loading = listHost.loading("Loading workflows ...")
		AppScope.launch {
			try {
				val all = Services.projects.workflows()
				workflows = all.filter { it.source == WorkflowSource.User }
					.sortedByDescending { it.created ?: 0L }
				listHost.remove(loading)
				renderList()
				lastRefreshedSpan.content = "Last refreshed: ${Date().toLocaleTimeString()}"
			} catch (t: Throwable) {
				listHost.remove(loading)
				listHost.errorMessage(t)
			} finally {
				refreshButton.disabled = false
				statusElem.removeAll()
			}
		}
	}

	private fun filteredWorkflows(): List<WorkflowData> {
		val sessionId = Session.get()?.id
		val query = (nameSearchInput.value ?: "").trim().lowercase()
		val ownership = Ownership[ownershipSelect.value]
		val typeId = typeSelect.value ?: ""

		return workflows.filter { workflow ->
			val owned = sessionId != null && workflow.owner?.id == sessionId
			val ownershipPass = when (ownership) {
				Ownership.All -> true
				Ownership.Mine -> owned
				Ownership.Shared -> !owned
			}
			val typePass = typeId.isEmpty() || workflow.type.id == typeId
			val queryPass = query.isEmpty()
				|| workflow.name.lowercase().contains(query)
				|| (workflow.description?.lowercase()?.contains(query) == true)
				|| (workflow.owner?.name?.lowercase()?.contains(query) == true)
			ownershipPass && typePass && queryPass
		}
	}

	private fun renderList() {
		listHost.removeAll()
		if (workflows.isEmpty()) {
			filterCountSpan.content = ""
			listHost.div(
				"No saved workflows yet. Select blocks in a project and choose Selection → Export as workflow.",
				classes = setOf("empty")
			)
			return
		}

		val filtered = filteredWorkflows()
		val noun = if (filtered.size == 1) "workflow" else "workflows"
		filterCountSpan.content = "Showing ${filtered.size} of ${workflows.size} $noun"

		if (filtered.isEmpty()) {
			listHost.div(
				"No workflows match your search or filters.",
				classes = setOf("empty")
			)
			return
		}

		val sessionId = Session.get()?.id
		for (workflow in filtered) {
			val owned = workflow.owner?.id == sessionId
			listHost.div(classes = setOf("my-workflow-row")) {
				// Actions on the left — same order as My Jobs / admin tables.
				div(classes = setOf("my-workflow-actions")) {
					button("", icon = "fas fa-file-export").apply {
						title = "Download as TOML"
						onClick { this@MyWorkflowsPanel.downloadToml(workflow) }
					}
					if (owned && workflow.canWrite()) {
						button("", icon = "fas fa-share-alt").apply {
							title = "Sharing"
							onClick { this@MyWorkflowsPanel.showSharingPopup(workflow) }
						}
						button("", icon = "fas fa-edit").apply {
							title = "Edit name / description"
							onClick { this@MyWorkflowsPanel.showEditPopup(workflow) }
						}
						button("", icon = "fas fa-trash").apply {
							title = "Delete"
							onClick { this@MyWorkflowsPanel.confirmDelete(workflow) }
						}
					}
				}
				div(classes = setOf("my-workflow-main")) {
					span(workflow.name, classes = setOf("my-workflow-name"))
					span(
						buildString {
							append(workflow.type.displayName)
							append(" · ")
							append(if (workflow.blocks.size == 1) "1 block" else "${workflow.blocks.size} blocks")
							if (!owned) {
								append(" · shared by ")
								append(workflow.owner?.name ?: workflow.owner?.id ?: "unknown")
							} else {
								workflow.created?.let {
									append(" · ")
									append(Date(it).toLocaleString())
								}
							}
						},
						classes = setOf("my-workflow-meta")
					)
					workflow.description?.trim()?.takeIf { it.isNotEmpty() }?.let {
						p(it.take(200), classes = setOf("my-workflow-description"))
					}
				}
			}
		}
	}

	private fun downloadToml(workflow: WorkflowData) {
		try {
			val toml = workflow.toWorkflow().toTomlFile()
			val filename = workflowTomlFilename(workflow.name)
			downloadTextFile(filename, toml, "application/toml")
			Toast.success("Downloaded \"$filename\"")
		} catch (t: Throwable) {
			Toast.error("Download failed:", t.message ?: "(unknown reason)")
		}
	}

	private fun parseOwnerAndId(workflow: WorkflowData): Pair<String, String>? {
		val slash = workflow.id.indexOf('/')
		if (slash <= 0 || slash >= workflow.id.length - 1) return null
		if (workflow.id.startsWith("system/")) return null
		return workflow.id.substring(0, slash) to workflow.id.substring(slash + 1)
	}

	private fun confirmDelete(workflow: WorkflowData) {
		val ids = parseOwnerAndId(workflow) ?: return
		Confirm.show(
			"Delete workflow?",
			"Delete \"${workflow.name}\"? This cannot be undone."
		) {
			AppScope.launch {
				try {
					Services.projects.deleteWorkflow(ids.first, ids.second)
					Toast.success("Deleted workflow \"${workflow.name}\"")
					reload()
				} catch (t: Throwable) {
					Toast.error("Delete failed:", t.message ?: "(unknown reason)")
				}
			}
		}
	}

	private fun showEditPopup(workflow: WorkflowData) {
		val ids = parseOwnerAndId(workflow) ?: return
		Modal(
			caption = "Edit workflow",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "workflow-form-popup")
		).apply modal@{
			val nameText = text(label = "Name", value = workflow.name)
			val descriptionText = textArea(label = "Description", value = workflow.description.orEmpty()) {
				rows = 3
			}
			val typeSelect = simpleSelect(
				label = "Type",
				options = WorkflowType.values().map { it.id to it.displayName },
				value = workflow.type.id
			)

			val save = Button("Save")
			save.onClick {
				val name = nameText.value?.trim().orEmpty()
				if (name.isEmpty()) {
					Toast.error("Name is required")
					return@onClick
				}
				save.disabled = true
				AppScope.launch {
					try {
						Services.projects.updateWorkflowMeta(
							WorkflowUpdateMetaRequest(
								ownerUserId = ids.first,
								workflowId = ids.second,
								name = name,
								description = descriptionText.value,
								type = typeSelect.value
							)
						)
						hide()
						Toast.success("Updated workflow")
						reload()
					} catch (t: Throwable) {
						Toast.error("Update failed:", t.message ?: "(unknown reason)")
						save.disabled = false
					}
				}
			}
			addButton(save)
			show()
		}
	}

	private fun showSharingPopup(workflow: WorkflowData) {
		val ids = parseOwnerAndId(workflow) ?: return
		Modal(
			caption = "Workflow sharing",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "project-sharing-popup")
		).apply modal@{

			h1("Workflow:")
			p(workflow.name)

			h1("Shared With:")
			val sharedUsersElem = P(classes = setOf("shared-users"))
			add(sharedUsersElem)
			val notSharedElem = Span("This workflow is not shared with anyone", classes = setOf("empty"))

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
					Services.projects.getWorkflowSharedUsers(ids.first, ids.second)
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
								Services.projects.unsetWorkflowSharedUser(ids.first, ids.second, user.id)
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
					val userId = userSelect.value ?: return@onClick
					val user = UserData(userId, userId)
					if (user in sharedUsers) return@onClick

					userSelect.value = null
					addUserButton.enabled = false
					val chip = showUserChip(user)
					chip.waiting = true

					AppScope.launch set@{
						try {
							Services.projects.setWorkflowSharedUser(ids.first, ids.second, user.id)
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
			okButton.onClick { this@modal.hide() }
			addButton(okButton)
			show()
		}
	}
}

fun Container.myWorkflowsPanel(): MyWorkflowsPanel =
	MyWorkflowsPanel().also { add(it) }
