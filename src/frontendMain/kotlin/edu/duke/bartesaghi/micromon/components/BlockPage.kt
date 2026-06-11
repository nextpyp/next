package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
import edu.duke.bartesaghi.micromon.components.forms.refreshArgsFormResourcesTabAlignment
import edu.duke.bartesaghi.micromon.components.forms.refreshInlineBlockFormActions
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.ProjectData
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.html.*


/** Primary sections of the unified block page. */
enum class BlockPageTab(val title: String, val icon: String) {
	View("View", "fas fa-eye"),
	Parameters("Parameters", "fas fa-sliders-h"),
	Logs("Logs", "fas fa-file-alt"),
	;

	val id: Int get() = ordinal
}


/**
 * Block page shell: data view, inline parameters, and logs.
 * When [barLeft] is set, tab controls and the Run button host live in the status bar.
 * [viewContent] is what block views populate.
 */
class BlockPage(
	contentParent: Container,
	barLeft: Div? = null,
	barRight: Div? = null,
) : Div(classes = setOf("block-page")) {

	val viewContent = Div(classes = setOf("block-page-pane", "block-page-view"))
	private val parametersContent = Div(classes = setOf("block-page-pane", "block-page-parameters"))
	val logsContent = Div(classes = setOf("block-page-pane", "block-page-logs", "block-page-logs-host"))

	/** Host for block metadata in the status bar (after the accent divider). */
	val metaHost: Div? =
		if (barLeft != null) {
			Div(classes = setOf("block-page-meta-host"))
		} else {
			null
		}

	/** Host for the Run control in the block page status bar. */
	val runButtonHost: Div? =
		if (barRight != null) {
			Div(classes = setOf("block-page-run-button-host")).also {
				it.visible = false
				barRight.add(it)
			}
		} else {
			null
		}

	private val logsEmptyHint = Div(
		"Open logs for a job run from the Jobs panel on the right.",
		classes = setOf("block-logs-empty"),
	)

	private val tabButtons = mutableMapOf<BlockPageTab, Button>()
	private var activeTab = BlockPageTab.View
	private val tabsEnabled = barLeft != null

	private var project: ProjectData? = null
	private var job: JobData? = null
	private var focusJobId: String? = null
	private var node: Node? = null
	private var jobsMonitor: JobsMonitor? = null
	private var panelBottom: Div? = null
	private var parametersLoaded = false
	private var parametersNodeLoadFailed = false
	private var logsDockMounted = false
	private var logsAutoLoadPendingRetry = false
	private var showLatestLogsInProgress = false

	init {
		if (tabsEnabled) {
			BlockArgsForm.runButtonHost = runButtonHost
			BlockArgsForm.inlineContainer = parametersContent
			val page = this@BlockPage
			barLeft!!.addCssClass("block-page-bar-left")
			barLeft.div(classes = setOf("block-page-tabs")) {
				val tabButtonsRow = div(classes = setOf("block-page-tab-buttons"))
				for (tab in BlockPageTab.values()) {
					val tabLink = tabButtonsRow.button(tab.title, icon = tab.icon, classes = setOf("btn-primary-chip")).apply {
						onEvent { mousedown = { it.stopPropagation() } }
						onClick {
							it.stopPropagation()
							page.showTab(tab)
						}
					}
					page.tabButtons[tab] = tabLink
				}
			}
			barLeft.add(metaHost!!)

			add(viewContent)
			add(parametersContent)
			add(logsContent)
			showTab(BlockPageTab.View)
		} else {
			add(viewContent)
		}

		contentParent.add(this)
	}

	/** Remember the shared logs dock without switching tabs. */
	fun attachLogsDock(panelBottom: Div) {
		this.panelBottom = panelBottom
		logsDockMounted = panelBottom.parent == logsContent
	}

	/**
	 * Wire up jobs monitor context as soon as the block layout is installed so the Logs tab
	 * can auto-open cluster job logs before async block metadata finishes loading.
	 */
	fun attachJobsContext(
		project: ProjectData,
		jobsMonitor: JobsMonitor,
		focusJobId: String,
		panelBottom: Div,
	) {
		if (this.focusJobId != focusJobId) {
			logsAutoLoadPendingRetry = false
			parametersNodeLoadFailed = false
		}
		this.project = project
		this.jobsMonitor = jobsMonitor
		this.focusJobId = focusJobId
		attachLogsDock(panelBottom)
	}

	fun bind(
		project: ProjectData,
		job: JobData,
		node: Node?,
		jobsMonitor: JobsMonitor,
		panelBottom: Div,
	) {
		val sameJob = this.job?.jobId == job.jobId
		if (!sameJob) {
			logsAutoLoadPendingRetry = false
			parametersNodeLoadFailed = false
		}
		focusJobId = job.jobId
		this.project = project
		this.job = job
		val previousNode = this.node
		this.node = node
		this.jobsMonitor = jobsMonitor
		attachLogsDock(panelBottom)

		val sameParametersBinding = sameJob &&
			parametersLoaded &&
			parametersContent.getChildren().isNotEmpty() &&
			parametersEditKey(previousNode) == parametersEditKey(node)

		if (sameParametersBinding) {
			BlockArgsForm.currentNode = node
			refreshInlineBlockFormActions()
			if (activeTab == BlockPageTab.Logs) {
				activateLogsTab()
			}
			return
		}

		parametersLoaded = false
		BlockArgsForm.closeCurrent()
		parametersContent.removeAll()
		loadParametersFormIfNeeded()
		if (activeTab == BlockPageTab.Logs) {
			activateLogsTab()
		}
	}

	fun showTab(tab: BlockPageTab) {
		if (!tabsEnabled) {
			return
		}

		activeTab = tab
		Storage.blockPageTabIndex = tab.id

		for (entry in tabButtons) {
			if (entry.key == tab) {
				entry.value.addCssClass("active")
			} else {
				entry.value.removeCssClass("active")
			}
		}

		setPaneVisible(viewContent, tab == BlockPageTab.View)
		setPaneVisible(parametersContent, tab == BlockPageTab.Parameters)
		setPaneVisible(logsContent, tab == BlockPageTab.Logs)

		when (tab) {
			BlockPageTab.Parameters -> {
				loadParametersFormIfNeeded()
				refreshParametersResourcesTabAlignment()
			}
			BlockPageTab.Logs -> activateLogsTab()
			BlockPageTab.View -> activateViewTab()
		}
	}

	private fun refreshParametersResourcesTabAlignment() {
		parametersContent.refreshArgsFormResourcesTabAlignment()
	}

	fun currentTab(): BlockPageTab = activeTab

	/** Call after block view content finishes mounting into [viewContent]. */
	fun refreshViewTab() {
		if (activeTab == BlockPageTab.View) {
			activateViewTab()
		}
	}

	/** Switch to the Logs tab, mount the dock, and refresh layout. Safe to call repeatedly. */
	fun focusLogsTab(panelBottom: Div) {
		attachLogsDock(panelBottom)
		if (activeTab != BlockPageTab.Logs) {
			showTab(BlockPageTab.Logs)
		} else {
			activateLogsTab()
		}
	}

	/** Switch to the Parameters tab and open the block settings form. Safe to call repeatedly. */
	fun focusParametersTab() {
		parametersLoaded = false
		BlockArgsForm.closeCurrent()
		parametersContent.removeAll()
		showTab(BlockPageTab.Parameters)
	}

	private fun setPaneVisible(pane: Div, visible: Boolean) {
		pane.visible = visible
		if (visible) {
			pane.removeCssClass("block-page-pane-hidden")
		} else {
			pane.addCssClass("block-page-pane-hidden")
		}
	}

	/** Mount the shared bottom logs dock into the Logs tab. Safe to call repeatedly. */
	fun mountLogsDock(panelBottom: Div) {
		attachLogsDock(panelBottom)
		if (logsDockMounted && panelBottom.parent == logsContent) {
			updateLogsEmptyHint()
			ensureDockedLogsPanelHeight(panelBottom)
			return
		}
		logsDockMounted = true
		panelBottom.parent?.remove(panelBottom)
		logsContent.removeAll()
		logsContent.add(logsEmptyHint)
		logsContent.add(panelBottom)
		updateLogsEmptyHint()
		ensureDockedLogsPanelHeight(panelBottom)
	}

	private fun parametersEditKey(node: Node?): String? =
		node?.let { "${it.status}:${it.currentEditMode()}" }

	/** Called when the diagram node for the focused block could not be loaded. */
	fun onParametersNodeUnavailable() {
		parametersNodeLoadFailed = true
		if (activeTab != BlockPageTab.Parameters) {
			return
		}
		BlockArgsForm.clearInlineRun()
		parametersContent.removeAll()
		parametersContent.div("Block parameters are unavailable.", classes = setOf("empty"))
		parametersLoaded = false
	}

	private fun showParametersLoading() {
		BlockArgsForm.showInlineRunPlaceholder()
		parametersContent.removeAll()
		parametersContent.loading("Loading parameters...")
	}

	private fun loadParametersFormIfNeeded() {
		val node = node ?: run {
			BlockArgsForm.clearInlineRun()
			parametersContent.removeAll()
			if (focusJobId != null && !parametersNodeLoadFailed) {
				showParametersLoading()
			} else {
				parametersContent.div("Block parameters are unavailable.", classes = setOf("empty"))
			}
			parametersLoaded = false
			return
		}

		if (parametersLoaded && parametersContent.getChildren().isNotEmpty()) {
			BlockArgsForm.currentNode = node
			refreshInlineBlockFormActions()
			refreshParametersResourcesTabAlignment()
			return
		}

		val editMode = node.currentEditMode()
		if (!editMode.enabled) {
			BlockArgsForm.clearInlineRun()
			parametersContent.removeAll()
			parametersContent.div(
				when (node.status) {
					Node.Status.Waiting -> "This block is waiting to run. Parameters are read-only until it finishes."
					Node.Status.Running -> "This block is running. Parameters are read-only until it finishes."
					else -> "Parameters are not available for this block."
				},
				classes = setOf("empty"),
			)
			parametersLoaded = true
			return
		}

		parametersLoaded = true
		BlockArgsForm.closeCurrent()
		showParametersLoading()
		BlockArgsForm.currentNode = node
		node.onEdit(enabled = editMode == Node.EditMode.Full)
	}

	private fun activateLogsTab() {
		val dock = panelBottom ?: return
		mountLogsDock(dock)
		updateLogsEmptyHint()
		showLatestLogsIfNeeded()
	}

	private fun showLatestLogsIfNeeded() {
		if (showLatestLogsInProgress) {
			return
		}
		val jobId = job?.jobId ?: focusJobId ?: return
		val monitor = jobsMonitor ?: return
		val dock = panelBottom ?: return

		showLatestLogsInProgress = true
		try {
			mountLogsDock(dock)

			if (monitor.isShowingPinnedLogsForBlock(jobId)) {
				logsAutoLoadPendingRetry = false
				updateLogsEmptyHint()
				return
			}

			val opened = monitor.openLatestLogsForBlock(jobId)
			logsAutoLoadPendingRetry = !opened
			updateLogsEmptyHint()
		} finally {
			showLatestLogsInProgress = false
		}
	}

	/** Retry auto-loading logs after jobs data becomes available. */
	fun retryPendingLogsAutoLoad() {
		if (!logsAutoLoadPendingRetry || activeTab != BlockPageTab.Logs) {
			return
		}
		showLatestLogsIfNeeded()
	}

	private fun activateViewTab() {
		AppScope.launch {
			refreshLazyTabPanels(viewContent)
			viewContent.revalidateDynamicImages()
		}
	}

	private fun refreshLazyTabPanels(container: Container) {
		for (child in container.getChildren()) {
			if (child is LazyTabPanel) {
				child.refreshActiveTab()
			}
			if (child is Container) {
				refreshLazyTabPanels(child)
			}
		}
	}

	private fun updateLogsEmptyHint() {
		val dock = panelBottom ?: return
		logsEmptyHint.visible = !dock.hasCssClass("docked-logs-open")
	}

	fun refreshLogsEmptyHint() {
		updateLogsEmptyHint()
	}

	fun close() {
		BlockArgsForm.inlineContainer = null
		BlockArgsForm.runButtonHost = null
		BlockArgsForm.clearInlineRun()
		BlockArgsForm.closeCurrent()
		val dock = panelBottom
		dock?.parent?.remove(dock)
		panelBottom = null
		logsDockMounted = false
	}
}
