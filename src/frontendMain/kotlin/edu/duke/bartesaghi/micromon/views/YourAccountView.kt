package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.MyJobsCache
import edu.duke.bartesaghi.micromon.components.MyJobsTable
import edu.duke.bartesaghi.micromon.components.MyWorkflowsPanel
import edu.duke.bartesaghi.micromon.components.SlurmQueuePanel
import edu.duke.bartesaghi.micromon.components.flatLazyTabPanel
import edu.duke.bartesaghi.micromon.components.lazyTabPanel
import edu.duke.bartesaghi.micromon.services.AdminInfo
import edu.duke.bartesaghi.micromon.services.AuthType
import edu.duke.bartesaghi.micromon.services.ClusterMode
import edu.duke.bartesaghi.micromon.services.Services
import edu.duke.bartesaghi.micromon.services.MyJobInfo
import edu.duke.bartesaghi.micromon.views.admin.*
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.html.*
import io.kvision.navbar.navLink
import kotlin.js.Date


fun Widget.onGoToYourAccount() {
	onGo(YourAccountView.path())
}

class YourAccountView : View {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.register("^${path()}$") {
				viewport.setView(YourAccountView())
			}
		}

		fun path() = "/account"
	}

	override val routed = Companion
	override val elem = Div(classes = setOf("dock-page", "your-account"))

	override fun init(viewport: Viewport) {

		fun showAccountNav(includeSetPassword: Boolean) {
			viewport.navbarElem.removeAll()
			viewport.navbarElem.apply {
				navex {
					navLink("Your Account", icon = "fas fa-user")
						.onGoToYourAccount()
					if (includeSetPassword) {
						navLink("Set Password", icon = "fas fa-key")
							.onGoToSetPassword()
					}
				}
			}
		}

		showAccountNav(includeSetPassword = false)

		val bar = elem.div(classes = setOf("block-view-bar"))
		val barMain = bar.div(classes = setOf("account-bar-main"))
		val barActions = bar.div(classes = setOf("account-bar-actions"))
		val content = elem.div(classes = setOf("block-view-content"))

		val session = Session.get()
		if (session == null) {
			barMain.h1("Your Account")
			AppScope.launch {
				val info = try {
					Admin.info.get()
				} catch (t: Throwable) {
					content.errorMessage(t)
					return@launch
				}
				content.gateMessage(
					icon = "fas fa-user-lock",
					title = "Not signed in",
					message = "Sign in to view your account, jobs, and workflows."
				) {
					if (info.authType == AuthType.Login) {
						button("Login", "fas fa-sign-in-alt")
							.onGoToLogin()
					}
				}
			}
			return
		}

		barMain.div("Hello, ${session.name}", classes = setOf("job-meta-info"))

		fun applyAccountChrome(info: AdminInfo) {
			if (info.groups.isNotEmpty()) {
				barMain.div("Group(s): ${info.groups.sortedBy { it.name }.joinToString(", ") { it.name }}", classes = setOf("job-meta-info"))
			}
			if (info.authType == AuthType.Login && !info.demoLoggedIn) {
				showAccountNav(includeSetPassword = true)
				barActions.button(
					if (session.haspw) "Change Password" else "Set Password",
					"fas fa-key"
				).onGoToSetPassword()
			}
		}

		// Show tabs immediately; do not block the whole page on Admin.info (which can be slow
		// for admins). Chrome fields that need info fill in when the cache is ready.
		val cachedInfo = Admin.info.peek()
		if (cachedInfo != null) {
			applyAccountChrome(cachedInfo)
		} else {
			AppScope.launch {
				try {
					applyAccountChrome(Admin.info.get())
				} catch (_: Throwable) {
					// Password / groups chrome is optional; tabs already work without it.
				}
			}
		}

		// Cluster Queue is Slurm-only. When info is not cached yet, show the tab optimistically
		// and confirm mode when the tab is first opened.
		val showClusterQueue = when (cachedInfo?.clusterMode) {
			ClusterMode.Standalone, ClusterMode.LoadTesting -> false
			ClusterMode.SLURM, null -> true
		}

		val tabs = content.lazyTabPanel {
			addTab("Apps", "fas fa-puzzle-piece") { lazyTab ->
				lazyTab.elem.add(AppsPanel(session))
			}
			addTab("Alarms", "fas fa-bell") { lazyTab ->
				lazyTab.elem.add(AlarmsPanel())
			}
			addTab("My Jobs", "fas fa-tasks") { lazyTab ->
				lazyTab.elem.myJobsTab()
			}
			addTab("My Workflows", "fas fa-project-diagram") { lazyTab ->
				lazyTab.elem.div(classes = setOf("tab", "my-workflows-tab")) {
					add(MyWorkflowsPanel())
				}
			}
			addTab("Cluster Account", "fas fa-key") { lazyTab ->
				AppScope.launch(block = accountLoad@{
					val account = try {
						Services.admin.clusterAccount()
					} catch (t: Throwable) {
						lazyTab.elem.errorMessage(t)
						return@accountLoad
					}
					lazyTab.elem.div(classes = setOf("tab")) {
						div(classes = setOf("admin-sheet")) {
							val card = div(classes = setOf("admin-card"))
							card.apply {
								h3("Connect cluster account")
								p("Login-node switching is ${account.mode}.")
								val line = account.authorizedKeysLine
								if (line != null) {
									p("On the login node, append this line to ~/.ssh/authorized_keys:")
									div(line, classes = setOf("admin-command"))
									val os = account.osUser
									if (os != null) {
										button("Verify").onClick {
											AppScope.launch {
												val check = Services.admin.checkUserProcessor(os)
												val problems = check.problems
												if (problems.isNullOrEmpty()) {
													card.p("Verified as ${check.username}.")
												} else {
													card.div(
														problems.joinToString("\n"),
														classes = setOf("admin-notice", "warn")
													)
												}
											}
										}
									}
								}
								for (problem in account.problems) {
									div(problem, classes = setOf("admin-notice", "warn"))
								}
							}
						}
					}
				})
			}
			if (showClusterQueue) {
				addTab("Cluster Queue", "fas fa-list") { lazyTab ->
					AppScope.launch {
						val mode = Admin.info.peek()?.clusterMode
							?: try {
								Admin.info.get().clusterMode
							} catch (_: Throwable) {
								null
							}
						if (mode != null && mode != ClusterMode.SLURM) {
							lazyTab.elem.div(
								"Cluster queue is only available when using Slurm.",
								classes = setOf("tab", "empty")
							)
							return@launch
						}
						lazyTab.elem.addCssClass("slurm-queue-host")
						lazyTab.elem.add(SlurmQueuePanel(admin = false))
					}
				}
			}
		}

		// Only administrators (or anyone during first-time setup, which the tab explains)
		// see the Administration tab. It is the last tab, so adding it once info arrives
		// doesn't shift the other tabs' indices.
		fun showsAdminTab(info: AdminInfo) = info.adminLoggedIn || info.needsBootstrap
		fun addAdminTab() {
			tabs.addTab("Administration", "fas fa-cogs") { lazyTab ->
				lazyTab.elem.adminTab()
			}
		}
		if (cachedInfo != null) {
			if (showsAdminTab(cachedInfo)) {
				addAdminTab()
			}
		} else {
			AppScope.launch {
				val info = try {
					Admin.info.get()
				} catch (_: Throwable) {
					return@launch
				}
				if (showsAdminTab(info)) {
					addAdminTab()
				}
			}
		}
	}

	private fun Container.myJobsTab() {

		// match the padding used by the other account tabs (.your-account div.tab)
		val tab = div(classes = setOf("tab", "my-jobs-tab"))

		val session = Session.get() ?: return

		// refresh bar: last-refreshed timestamp + manual refresh button + status icon
		val refreshBar = tab.div(classes = setOf("my-jobs-refresh-bar"))
		val lastRefreshedSpan = refreshBar.span("", classes = setOf("last-refreshed"))
		val statusElem = refreshBar.span(classes = setOf("refresh-status"))
		val refreshButton = refreshBar.button("Refresh", icon = "fas fa-sync").apply {
			title = "Reload the latest job data from the server"
		}

		// Table host: reuse one [MyJobsTable] on refresh so Tabulator keeps the same
		// column layout (fitData widths are not recomputed on setData unless layoutColumnsOnNewData is on).
		val tableContainer = tab.div(classes = setOf("my-jobs-table-container"))
		var jobsTable: MyJobsTable? = null

		fun renderRows(rows: List<MyJobInfo>) {
			if (rows.isEmpty()) {
				tableContainer.removeAll()
				jobsTable = null
				tableContainer.div(
					"You don't have any jobs yet. Create a project and add some blocks to get started.",
					classes = setOf("empty")
				)
			} else if (jobsTable != null) {
				jobsTable!!.replaceRows(rows)
			} else {
				tableContainer.removeAll()
				jobsTable = MyJobsTable(rows).also { tableContainer.add(it) }
			}
		}

		fun setLastRefreshed(timestampMs: Long?) {
			lastRefreshedSpan.content = timestampMs
				?.let { "Last refreshed: ${Date(it).toLocaleTimeString()}" }
				?: ""
		}

		fun showRefreshing(show: Boolean) {
			statusElem.removeAll()
			if (show) {
				statusElem.loading("Refreshing", inline = true)
			}
		}

		suspend fun fetchAndRender(showSpinner: Boolean) {
			refreshButton.disabled = true
			if (showSpinner) showRefreshing(true)
			try {
				val rows = MyJobsCache.load(session.id)
				renderRows(rows)
				setLastRefreshed(MyJobsCache.peek(session.id)?.timestampMs)
			} catch (t: Throwable) {
				tableContainer.removeAll()
				jobsTable = null
				tableContainer.errorMessage(t)
			} finally {
				refreshButton.disabled = false
				showRefreshing(false)
			}
		}

		refreshButton.onClick {
			AppScope.launch { fetchAndRender(showSpinner = true) }
		}

		// Initial render: use the cache when we have one so the tab feels instant,
		// and refresh in the background only when the cached snapshot is stale.
		AppScope.launch {
			val cached = MyJobsCache.peek(session.id)
			if (cached != null) {
				renderRows(cached.rows)
				setLastRefreshed(cached.timestampMs)
				if (MyJobsCache.isStale(session.id)) {
					fetchAndRender(showSpinner = true)
				}
			} else {
				val loadingElem = tableContainer.loading("Loading jobs ...")
				try {
					val rows = MyJobsCache.load(session.id)
					tableContainer.remove(loadingElem)
					renderRows(rows)
					setLastRefreshed(MyJobsCache.peek(session.id)?.timestampMs)
				} catch (t: Throwable) {
					tableContainer.remove(loadingElem)
					tableContainer.errorMessage(t)
				}
			}
		}
	}

	private fun Container.adminTab() {

		AppScope.launch {

			val loadingElem = loading("Fetching info ...")
			val info = try {
				Admin.infoAfterBootstrap()
			} catch (t: Throwable) {
				errorMessage(t)
				return@launch
			} finally {
				remove(loadingElem)
			}

			when {
				info.needsBootstrap -> errorMessage("Administrator setup is required. Please visit the Administration page to complete first-time setup.")
				info.adminLoggedIn -> adminTabsContent(info)
				else -> errorMessage("You're not an administrator")
			}
		}
	}

	private fun Container.adminTabsContent(info: AdminInfo) {
		flatLazyTabPanel {

			addTab("Setup", "fas fa-clipboard-check") { lazyTab ->
				AdminSetupTab(lazyTab.elem)
			}

			if (info.authType.hasUsers || info.debug) {
				addTab("Users", "fas fa-users") { lazyTab ->
					AdminUsersTab(lazyTab.elem, info)
				}
			}

			addTab("Groups", "fas fa-layer-group") { lazyTab ->
				AdminGroupsTab(lazyTab.elem)
			}

			addTab("PYP", "fas fa-microscope") { lazyTab ->
				AdminPypTab(lazyTab.elem)
			}

			addTab("Project Runs", "fas fa-user-cog") { lazyTab ->
				AdminJobsTab(lazyTab.elem, info)
			}

			when (info.clusterMode) {

				ClusterMode.SLURM -> {
					addTab("Cluster templates", "fas fa-file-code") { lazyTab ->
						AdminClusterTemplatesTab(lazyTab.elem)
					}
					addTab("Cluster Queue", "fas fa-list") { lazyTab ->
						AdminSlurmTab(lazyTab.elem)
					}
				}

				ClusterMode.Standalone -> {
					addTab("Standalone Jobs", "fas fa-microchip") { lazyTab ->
						AdminStandaloneTab(lazyTab.elem)
					}
				}

				else -> Unit
			}

			addTab("Performance", "fas fa-tachometer-alt") { lazyTab ->
				AdminPerfTab(lazyTab.elem)
			}
		}
	}
}
