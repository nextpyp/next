package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
import edu.duke.bartesaghi.micromon.components.forms.refreshArgsFormResourcesTabAlignment
import edu.duke.bartesaghi.micromon.components.forms.refreshInlineBlockFormActions
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.notesDownloadFilename
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.html.*


/** Primary sections of the unified block page. */
enum class BlockPageTab(val title: String, val icon: String, val tooltip: String = title) {
	Parameters("Parameters", "fas fa-sliders-h"),
	View("View", "fas fa-eye"),
	Notes("Notes", "fas fa-sticky-note"),
	;

	val id: Int get() = ordinal
}


/**
 * Block page shell: data view and inline parameters.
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
	private val notesContent = BlockNotesPane(
		parametersText = { node?.newestArgValues() },
		onHasNotes = { hasNotes -> setNotesIndicator(hasNotes) },
		downloadFilename = { extension ->
			val current = node
			notesDownloadFilename(
				current?.project?.numberedName ?: "project",
				current?.baseJob?.numberedName ?: "block",
				extension,
			)
		},
	)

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

	private val tabButtons = mutableMapOf<BlockPageTab, Button>()
	private var activeTab = BlockPageTab.View
	private val tabsEnabled = barLeft != null

	private var focusJobId: String? = null
	private var node: Node? = null
	private var parametersLoaded = false
	private var parametersNodeLoadFailed = false
	/** Edit mode applied to the currently loaded Parameters form (status can mutate in place). */
	private var appliedParametersEditKey: String? = null

	init {
		if (tabsEnabled) {
			BlockArgsForm.runButtonHost = runButtonHost
			BlockArgsForm.inlineContainer = parametersContent
			val page = this@BlockPage
			barLeft!!.addCssClass("block-page-bar-left")
			barLeft.div(classes = setOf("block-page-tabs")) {
				val tabButtonsRow = div(classes = setOf("block-page-tab-buttons"))
				for (tab in BlockPageTab.values()) {
					val classes = mutableSetOf("btn-primary-chip")
					if (tab == BlockPageTab.Notes) {
						classes.add("block-page-notes-tab")
					}
					val tabLink = tabButtonsRow.button(tab.title, icon = tab.icon, classes = classes).apply {
						title = tab.tooltip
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
			add(notesContent)
			showTab(BlockPageTab.View)
		} else {
			add(viewContent)
		}

		contentParent.add(this)
	}

	/** Called when the block page opens, before the diagram node is available. */
	fun prepareForFocus(jobId: String) {
		if (focusJobId != jobId) {
			parametersNodeLoadFailed = false
			parametersLoaded = false
			appliedParametersEditKey = null
			BlockArgsForm.closeCurrent()
			BlockArgsForm.inlineTabIndex = null
			node = null
			if (tabsEnabled) {
				setNotesIndicator(false)
				notesContent.prepare(jobId)
			}
		}
		focusJobId = jobId
	}

	fun bind(
		job: JobData,
		node: Node?,
	) {
		val sameJob = focusJobId == job.jobId
		if (!sameJob) {
			parametersNodeLoadFailed = false
		}
		focusJobId = job.jobId
		this.node = node

		val editKey = parametersEditKey(node)
		val sameParametersBinding = sameJob &&
			parametersLoaded &&
			parametersContent.getChildren().isNotEmpty() &&
			appliedParametersEditKey == editKey

		if (tabsEnabled) {
			notesContent.bind(job.jobId, activeTab == BlockPageTab.Notes)
		}

		if (sameParametersBinding) {
			BlockArgsForm.currentNode = node
			refreshInlineBlockFormActions()
			return
		}

		parametersLoaded = false
		appliedParametersEditKey = null
		BlockArgsForm.closeCurrent()
		parametersContent.removeAll()

		// Only materialize the parameters form while that tab is open. Rebinding on run
		// start/stop while View is active must not reopen Parameters (or the project overlay).
		if (activeTab == BlockPageTab.Parameters) {
			loadParametersFormIfNeeded()
		} else {
			BlockArgsForm.currentNode = node
			refreshInlineBlockFormActions()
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
		setPaneVisible(notesContent, tab == BlockPageTab.Notes)

		when (tab) {
			BlockPageTab.Parameters -> {
				loadParametersFormIfNeeded()
				refreshParametersResourcesTabAlignment()
			}
			BlockPageTab.View -> activateViewTab()
			BlockPageTab.Notes -> notesContent.open()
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

	/**
	 * Drops the loaded Parameters form so it gets built again from the block's current args.
	 *
	 * The form is kept between tab switches, so without this a change made from the View tab would
	 * go on showing the values the form was built with when the user goes to look at them.
	 */
	fun invalidateParametersForm() {
		parametersLoaded = false
		appliedParametersEditKey = null
		// if it's on screen, replace it now rather than leaving the old values showing
		if (activeTab == BlockPageTab.Parameters) {
			loadParametersFormIfNeeded()
		}
	}

	/** Switch to the Parameters tab and open the block settings form. Safe to call repeatedly. */
	fun focusParametersTab() {
		parametersLoaded = false
		appliedParametersEditKey = null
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

	private fun parametersEditKey(node: Node?): String? =
		node?.currentEditMode()?.name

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
		appliedParametersEditKey = null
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
			appliedParametersEditKey = null
			return
		}

		val editKey = parametersEditKey(node)
		if (parametersLoaded &&
			parametersContent.getChildren().isNotEmpty() &&
			appliedParametersEditKey == editKey
		) {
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
			appliedParametersEditKey = editKey
			return
		}

		parametersLoaded = true
		appliedParametersEditKey = editKey
		BlockArgsForm.closeCurrent()
		// Never fall through to the project-area parameters overlay after the block page was closed.
		if (BlockArgsForm.inlineContainer == null) {
			return
		}
		showParametersLoading()
		BlockArgsForm.currentNode = node
		// Waiting/Running → ReadOnly (enabled=false); Ended/Changed with write access → Full
		node.onEdit(enabled = editMode == Node.EditMode.Full)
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

	fun close() {
		notesContent.close()
		BlockArgsForm.inlineContainer = null
		BlockArgsForm.runButtonHost = null
		BlockArgsForm.clearInlineRun()
		BlockArgsForm.closeCurrent()
	}

	private fun setNotesIndicator(hasNotes: Boolean) {
		val button = tabButtons[BlockPageTab.Notes] ?: return
		if (hasNotes) {
			button.addCssClass("has-notes")
		} else {
			button.removeCssClass("has-notes")
		}
		node?.hasNotes = hasNotes
	}
}
