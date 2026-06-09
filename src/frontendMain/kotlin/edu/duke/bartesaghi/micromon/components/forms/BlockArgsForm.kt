package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.components.ClusterJobLogViewer
import edu.duke.bartesaghi.micromon.onClick
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.form.FormPanel
import io.kvision.form.FormType
import io.kvision.form.formPanel
import io.kvision.html.*
import io.kvision.modal.Modal


/**
 * When set (from the project or block view), block parameter forms open in this overlay
 * instead of as modal popups.
 */
object BlockArgsForm {
	var area: Container? = null

	internal var currentHost: BlockArgsFormHost? = null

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

	fun closeCurrent() {
		currentHost?.close()
	}
}


/**
 * Host for a block parameter form, either embedded in the project area or in a modal fallback.
 */
class BlockArgsFormHost internal constructor(
	private val modal: Modal?,
	private val panel: Div?,
	private val body: Container,
	private val footer: Container,
	private val dismiss: () -> Unit,
) {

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
		dismiss()
		if (BlockArgsForm.currentHost === this) {
			BlockArgsForm.currentHost = null
			if (wasEmbedded) {
				BlockArgsForm.onBlockActionsVisibilityChange?.invoke(true)
			}
		}
	}

	internal fun attach() {
		modal?.show()
		panel?.let { BlockArgsForm.area?.add(it) }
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
