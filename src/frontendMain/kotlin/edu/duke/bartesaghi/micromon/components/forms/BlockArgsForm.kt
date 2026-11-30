package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.BlockPaths
import edu.duke.bartesaghi.micromon.components.ClusterJobLogViewer
import edu.duke.bartesaghi.micromon.components.JobsMonitor
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.onClick
import edu.duke.bartesaghi.micromon.reportError
import edu.duke.bartesaghi.micromon.services.ProjectData
import io.kvision.toast.Toast
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.core.onEvent
import io.kvision.form.FormPanel
import io.kvision.form.FormType
import io.kvision.form.formPanel
import io.kvision.html.*
import io.kvision.modal.Modal
import js.destroyTouchSpins
import kotlinx.browser.window


/**
 * When set (from the project or block view), block parameter forms open in this overlay
 * instead of as modal popups.
 */
object BlockArgsForm {
	var area: Container? = null

	/** When set, block parameter forms render inline in this container (block page Parameters tab). */
	var inlineContainer: Container? = null

	/** Host for the inline Parameters-tab run button in the block status bar. */
	var runButtonHost: Div? = null

	/** Why Run is off, in the inline Parameters form's footer (empty when it isn't). */
	var inlineRunReason: Span? = null

	internal var currentHost: BlockArgsFormHost? = null

	/** Block being edited, when the parameters form is opened from an existing block. */
	var currentNode: Node? = null

	/** Called when block action buttons in the status bar should be shown or hidden. */
	var onBlockActionsVisibilityChange: ((visible: Boolean) -> Unit)? = null

	/**
	 * Set when the user clicks Save and Run; cleared after [onSaveAndRun] runs or the block is added.
	 * Used to avoid opening the Run tab after creating a block via Save and Run.
	 */
	var pendingSaveAndRun = false

	/**
	 * Set alongside [pendingSaveAndRun]; cleared when the jobs tree is collapsed to the new run in [JobsMonitor.initRun].
	 * If [onSaveAndRun] runs before that init message, the tree is fully collapsed until then.
	 */
	var collapseJobsTreeOnNextRun = false

	/** Called after a block is started via Save and Run so the UI can show the Jobs tab. */
	var onSaveAndRun: (() -> Unit)? = null

	/** Cancel the active run containing [jobId], when the block page Stop button is clicked. */
	var onStopRunningBlock: ((jobId: String) -> Unit)? = null

	/** True while a stop signal was sent for a run that includes [jobId]. */
	var isRunStoppingForBlock: ((jobId: String) -> Boolean)? = null

	/**
	 * Set while a copy-block parameter form is open ([pendingCopyOperation]).
	 * When Save and Run succeeds, navigate to that block's Logs tab instead of the Jobs tab.
	 */
	var navigateToBlockLogsOnSaveAndRun = false

	/** True while configuring a new block copied from an existing one. */
	var pendingCopyOperation = false

	/**
	 * True after a project-page copy navigates to the block page Parameters tab.
	 * Preserves copy-specific Save and Run behavior after [closeCurrent] clears [pendingCopyOperation].
	 */
	var editingCopiedBlockOnBlockPage = false

	/** Job started by the most recent Save and Run; cleared in [handleSaveAndRun]. */
	var saveAndRunJobId: String? = null

	/** Inline parameters form driving footer actions and the status-bar Run button. */
	var currentInlineForm: FormPanel<*>? = null

	/**
	 * Parameter group tab selected in the inline form, kept across rebuilds of that form.
	 * Starting or finishing a run flips the block between editable and read-only, which
	 * rebuilds the form; without this the user is dropped back on the first tab.
	 * Cleared when the block page focuses a different block.
	 */
	internal var inlineTabIndex: Int? = null

	/** Refreshes Make runnable / Mark up to date buttons on the block page status bar. */
	var refreshBlockRunnableBarButtons: (() -> Unit)? = null

	/** Refreshes the loading Run placeholder before the inline parameters form is ready. */
	var refreshRunButtonHost: (() -> Unit)? = null

	/** Default handler for [onSaveAndRun]: show Jobs, or open the copied block's Logs. */
	fun handleSaveAndRun(project: ProjectData, jobsMonitor: JobsMonitor) {
		pendingSaveAndRun = false
		if (collapseJobsTreeOnNextRun) {
			jobsMonitor.collapseJobsTree()
			collapseJobsTreeOnNextRun = false
		}

		val jobId = saveAndRunJobId ?: currentNode?.jobId
		val navigateToLogs = navigateToBlockLogsOnSaveAndRun
		navigateToBlockLogsOnSaveAndRun = false
		pendingCopyOperation = false
		editingCopiedBlockOnBlockPage = false
		saveAndRunJobId = null

		// Stay on the current block-page tab when starting a run for this same block.
		// Only navigate when leaving the page (e.g. Save and Run a copy → open that block's Logs).
		val alreadyOnThisBlock =
			inlineContainer != null && jobId != null && currentNode?.jobId == jobId
		if (jobId != null && (!alreadyOnThisBlock || navigateToLogs)) {
			BlockPaths.go(project, jobId, openLogs = navigateToLogs)
		}
		if (!navigateToLogs) {
			jobsMonitor.showJobsTab(openPanel = true)
		}
	}

	fun closeCurrent() {
		currentHost?.close()
	}

	/** Close an overlay parameters form in [area], but not the inline Parameters tab form. */
	fun closeOverlay() {
		val host = currentHost ?: return
		if (!host.isInlineParameters) {
			host.close()
		}
	}

	fun clearInlineRun() {
		clearInlineFormActionState(currentInlineForm)
		currentInlineForm = null
		refreshRunButtonHost = null
		syncBlockPageRunButton()
		refreshBlockRunnableBarButtons?.invoke()
	}

	/** Show a disabled Run chip while the inline parameters form is loading. */
	fun showInlineRunPlaceholder() {
		val host = runButtonHost ?: return
		if (host.getChildren().isEmpty()) {
			host.add(createStandaloneBlockPageRunButton())
		}
		host.visible = true
		refreshRunButtonHost = {
			val button = host.getChildren().firstOrNull() as? Button
			if (button != null) {
				updateBlockPageRunButton(button, form = null)
			}
		}
		refreshRunButtonHost?.invoke()
		refreshBlockRunnableBarButtons?.invoke()
	}

	internal fun detachInlineRun() {
		clearInlineFormActionState(currentInlineForm)
		currentInlineForm = null
	}
}

/** Load an inline block parameters form, showing errors in the Parameters tab instead of leaving a spinner. */
fun launchBlockParametersForm(block: suspend () -> Unit) = AppScope.launch {
	try {
		block()
	} catch (t: Throwable) {
		t.reportError()
		BlockArgsForm.inlineContainer?.let { container ->
			container.removeAll()
			container.errorMessage(t)
		}
		BlockArgsForm.clearInlineRun()
		Toast.error("Failed to load parameters: ${t.message ?: "(unknown)"}")
	}
}

/**
 * Host for a block parameter form, either embedded in the project area or in a modal fallback.
 */
class BlockArgsFormHost internal constructor(
	private val modal: Modal?,
	private val panel: Container?,
	private val body: Container,
	private val footer: Container,
	private val dismiss: () -> Unit,
) {

	internal val isInlineParameters: Boolean get() = panel === BlockArgsForm.inlineContainer

	val content: Container get() = body

	fun add(vararg children: Widget) {
		for (child in children) {
			body.add(child)
		}
	}

	inline fun <reified K : Any> formPanel(
		type: FormType? = null,
		classes: Set<String> = setOf(),
		noinline init: (OpenFormPanel<K>.() -> Unit)? = null,
	): FormPanel<K> =
		content.formPanel(type, classes, init)

	fun addButton(button: Button) {
		if (modal != null) {
			modal.addButton(button)
		} else {
			footer.add(button)
		}
	}

	fun close() {
		val wasEmbedded = panel != null
		val wasInlineParameters = isInlineParameters
		if (wasInlineParameters) {
			body.argsFormActiveTabIndex()?.let { BlockArgsForm.inlineTabIndex = it }
		}
		(panel ?: body).destroyTouchSpins()
		dismiss()
		if (BlockArgsForm.currentHost === this) {
			BlockArgsForm.currentHost = null
			BlockArgsForm.currentNode = null
			BlockArgsForm.pendingCopyOperation = false
			if (wasInlineParameters) {
				BlockArgsForm.detachInlineRun()
			}
			if (wasEmbedded) {
				BlockArgsForm.onBlockActionsVisibilityChange?.invoke(true)
			}
		}
	}

	internal fun attach() {
		modal?.show()
		panel?.let { panel ->
			if (panel !== BlockArgsForm.inlineContainer) {
				BlockArgsForm.area?.add(panel)
			}
		}
		if (isInlineParameters) {
			BlockArgsForm.inlineTabIndex?.let { body.restoreArgsFormActiveTab(it) }
		}
		window.requestAnimationFrame {
			body.refreshArgsFormResourcesTabAlignment()
		}
	}
}


/**
 * Show a block parameter form embedded in the project view when [BlockArgsForm.area] is set,
 * otherwise fall back to a modal dialog.
 */
fun blockParametersTitle(blockName: String): String =
	"Parameters for $blockName"

suspend fun showBlockArgsForm(blockName: String, configure: suspend (BlockArgsFormHost) -> Unit) {
	BlockArgsForm.closeCurrent()
	ClusterJobLogViewer.closeCurrentAreaViewer()

	val formTitle = blockParametersTitle(blockName)

	val inlineContainer = BlockArgsForm.inlineContainer
	if (inlineContainer == null) {
		BlockArgsForm.currentNode = null
	}
	if (inlineContainer != null) {
		inlineContainer.removeAll()
		val body = Div(classes = setOf("block-args-body"))
		val footer = Div(classes = setOf("block-args-footer"))
		// kept rendered and hidden by CSS while empty: a KVision widget added hidden never renders
		val runReason = Span(classes = setOf("block-args-run-reason"))
		footer.add(runReason)
		BlockArgsForm.inlineRunReason = runReason

		val host = BlockArgsFormHost(
			modal = null,
			panel = inlineContainer,
			body = body,
			footer = footer,
			dismiss = { inlineContainer.removeAll() },
		)

		inlineContainer.add(body)
		inlineContainer.add(footer)

		BlockArgsForm.currentHost = host
		configure(host)
		host.attach()
		return
	}

	BlockArgsForm.clearInlineRun()

	val area = BlockArgsForm.area
	if (area != null) {
		val panel = Div(classes = setOf("block-args-panel"))
		val body = Div(classes = setOf("block-args-body"))
		val footer = Div(classes = setOf("block-args-footer"))

		val host = BlockArgsFormHost(
			modal = null,
			panel = panel,
			body = body,
			footer = footer,
			dismiss = { area.remove(panel) },
		)

		panel.div(classes = setOf("header")) {
			span(formTitle, classes = setOf("title"))
			span(classes = setOf("header-actions")) {
				add(Button("", icon = "fas fa-times", classes = setOf("close-button", "btn-primary-chip")).apply {
					title = "Close"
					onClick { host.close() }
				})
			}
		}
		panel.add(body)
		panel.add(footer)

		BlockArgsForm.currentHost = host
		configure(host)
		host.attach()
		BlockArgsForm.onBlockActionsVisibilityChange?.invoke(false)
	} else {
		val win = Modal(
			caption = formTitle,
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "args-form-popup", "max-height-dialog"),
		)

		val host = BlockArgsFormHost(
			modal = win,
			panel = null,
			body = win,
			footer = win,
			dismiss = { win.hide() },
		)
		BlockArgsForm.currentHost = host
		configure(host)
		host.attach()
	}
}
