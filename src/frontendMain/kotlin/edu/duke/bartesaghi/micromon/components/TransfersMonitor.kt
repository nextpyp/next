package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.confirmAction
import edu.duke.bartesaghi.micromon.services.ProjectTransferData
import edu.duke.bartesaghi.micromon.services.ProjectTransferKind
import edu.duke.bartesaghi.micromon.services.ProjectTransferStatus
import edu.duke.bartesaghi.micromon.services.Services
import edu.duke.bartesaghi.micromon.toBytesString
import io.kvision.core.Container
import io.kvision.html.Button
import io.kvision.html.ButtonStyle
import io.kvision.html.Div
import io.kvision.html.Span
import io.kvision.html.div
import io.kvision.html.span
import io.kvision.toast.Toast
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json


private const val PENDING_ID = "pending"
private const val ERROR_ID = "error"
private val FILE_PHASES = setOf("scanning", "copying", "unpacking", "packing", "done", "failed")

/**
 * Rows stay under the Jobs panel until the user presses Close, including after
 * leaving the page. Closed ids stay closed if a late progress update arrives.
 */
object ProjectTransferShelf {

	private val json = Json { ignoreUnknownKeys = true }

	fun isClosed(id: String): Boolean =
		id in Storage.closedTransferIds

	fun load(): List<ProjectTransferData> {
		val raw = Storage.openProjectTransfers ?: return emptyList()
		val parsed = try {
			json.decodeFromString<List<ProjectTransferData>>(raw)
		} catch (_: Throwable) {
			emptyList()
		}
		val closed = Storage.closedTransferIds
		return parsed.filter { it.transferId !in closed }
	}

	fun remember(transfer: ProjectTransferData) {
		val id = transfer.transferId
		if (id == PENDING_ID || id == ERROR_ID) {
			return
		}
		if (isClosed(id)) {
			return
		}
		val next = load().filter { it.transferId != id } + transfer
		Storage.openProjectTransfers = json.encodeToString(next)
	}

	fun close(id: String) {
		Storage.closedTransferIds = Storage.closedTransferIds + id
		val next = load()
		Storage.openProjectTransfers = if (next.isEmpty()) null else json.encodeToString(next)
	}
}


/**
 * Determinate progress rows for project export, import, and block copy.
 */
class TransfersMonitor(
	private var panelBottom: Container? = null,
	/** Same main-area host the Jobs panel uses, so a transfer log opens in that dock. */
	var area: Container? = null,
	/** Project pages show that project's rows. The dashboard shows every saved row. */
	private val include: (ProjectTransferData) -> Boolean = { true },
) : Div(classes = setOf("transfer-monitor")) {

	private class Row(
		val root: Div,
		val title: Span,
		val detail: Span,
		val fill: Div,
		val logs: Button,
		val close: Button,
		val cancel: Button,
		var clusterJobId: String? = null,
		var logName: String = "",
	)

	private val rows = LinkedHashMap<String, Row>()
	private val announcedFailures = HashSet<String>()
	private val canceling = HashSet<String>()
	private val dismissed = HashSet<String>()

	init {
		visible = false
		for (transfer in ProjectTransferShelf.load()) {
			if (!include(transfer)) {
				continue
			}
			if (transfer.status == ProjectTransferStatus.Failed) {
				announcedFailures.add(transfer.transferId)
			}
			update(transfer, persist = false)
		}
	}

	/** Dashboard logs use the same bottom dock as a project page. */
	fun bindLogDock(panelBottom: Container, area: Container) {
		this.panelBottom = panelBottom
		this.area = area
	}

	/** Drop rows closed elsewhere, and show rows saved while this panel was hidden. */
	fun sync() {
		val kept = ProjectTransferShelf.load().filter(include)
		val ids = kept.map { it.transferId }.toSet()
		for (id in rows.keys.toList()) {
			if (id == PENDING_ID || id == ERROR_ID) {
				continue
			}
			if (id !in ids) {
				dismissed.add(id)
				rows.remove(id)?.let { remove(it.root) }
			}
		}
		for (transfer in kept) {
			if (transfer.status == ProjectTransferStatus.Failed) {
				announcedFailures.add(transfer.transferId)
			}
			update(transfer, persist = false)
		}
		if (rows.isEmpty()) {
			visible = false
		}
	}

	/** Shown as soon as the user confirms, before the server has answered. */
	fun showPending(label: String) {
		update(placeholder(PENDING_ID, label, ProjectTransferStatus.Preparing, "Starting…"))
	}

	fun showError(label: String, message: String) {
		dismissed.remove(ERROR_ID)
		update(placeholder(ERROR_ID, label, ProjectTransferStatus.Failed, message).copy(error = message))
	}

	fun update(transfer: ProjectTransferData, persist: Boolean = true) {
		// Close sticks. A cancel kills the copy, and that death used to arrive
		// later as a failure and put the red bar back.
		if (ProjectTransferShelf.isClosed(transfer.transferId) || transfer.transferId in dismissed) {
			return
		}
		// Stop kills the export while it is still writing. The missing file comes
		// back as a failure; the user already asked for this job to stop.
		if (transfer.transferId in canceling && transfer.status == ProjectTransferStatus.Failed) {
			announcedFailures.add(transfer.transferId)
			update(
				transfer.copy(
					status = ProjectTransferStatus.Canceled,
					error = "Canceled",
					progress = transfer.progress.copy(phase = "canceled", message = "Canceled")
				),
				persist = persist
			)
			return
		}
		if (persist) {
			ProjectTransferShelf.remember(transfer)
		}
		visible = true
		if (transfer.transferId != PENDING_ID) {
			rows.remove(PENDING_ID)?.let { remove(it.root) }
		}
		val row = rows.getOrPut(transfer.transferId) {
			lateinit var title: Span
			lateinit var detail: Span
			lateinit var fill: Div
			lateinit var logs: Button
			lateinit var close: Button
			lateinit var cancel: Button
			val root = div(classes = setOf("transfer-row")) {
				div(classes = setOf("transfer-title-line")) {
					title = span("", className = "transfer-title")
					logs = Button("Logs", icon = "far fa-file-alt", classes = setOf("logs", "jobs-action-btn")).apply {
						this.title = "Show the logs"
						visible = false
						onClick { event ->
							event.stopPropagation()
							this@TransfersMonitor.openLogs(transfer.transferId)
						}
					}
					add(logs)
					close = Button("Close", classes = setOf("dismiss", "jobs-action-btn")).apply {
						this.title = "Remove this from the panel"
						visible = false
						onClick { event ->
							event.stopPropagation()
							this@TransfersMonitor.closeTransfer(transfer.transferId)
						}
					}
					add(close)
					cancel = Button("Stop", classes = setOf("stop", "jobs-action-btn")).apply {
						this.title = "Cancel this copy"
						onClick { event ->
							event.stopPropagation()
							this@TransfersMonitor.confirmCancelTransfer(transfer)
						}
					}
					add(cancel)
				}
				detail = span("", className = "transfer-detail")
				div(classes = setOf("xfer-bar")) {
					fill = div(classes = setOf("xfer-fill"))
				}
			}
			Row(root, title, detail, fill, logs, close, cancel)
		}
		val pct = transfer.progress.percent()
		val amount = when {
			transfer.progress.bytesTotal > 0 ->
				"${transfer.progress.bytesDone.toBytesString()} / ${transfer.progress.bytesTotal.toBytesString()}"
			transfer.progress.docsTotal > 0 ->
				"${transfer.progress.docsDone} / ${transfer.progress.docsTotal} records"
			else ->
				"${transfer.progress.filesDone} / ${transfer.progress.filesTotal} files"
		}
		val extra = transfer.error ?: transfer.bundlePath ?: transfer.progress.message
		row.title.content = "${transfer.label} — ${transfer.progress.phase}"
		row.detail.content = "$pct% · $amount" + if (extra.isNullOrBlank()) "" else " · $extra"
		// A failed copy often has no byte count. Fill the track so the color is visible.
		val width = if (transfer.isActive()) pct else 100
		row.fill.setStyle("width", "$width%")
		when (transfer.status) {
			ProjectTransferStatus.Failed -> row.fill.addCssClass("failed")
			ProjectTransferStatus.Canceled -> row.fill.addCssClass("canceled")
			ProjectTransferStatus.Finished -> row.fill.addCssClass("finished")
			else -> Unit
		}
		val active = transfer.isActive() && transfer.transferId != PENDING_ID && transfer.transferId != ERROR_ID
		if (active && transfer.transferId in canceling) {
			row.cancel.addCssClass("stopping")
			row.cancel.text = "Stopping…"
			row.cancel.title = "Click to send the stop signal again"
		} else {
			canceling.remove(transfer.transferId)
			row.cancel.removeCssClass("stopping")
			row.cancel.text = "Stop"
			row.cancel.title = "Cancel this copy"
		}
		row.cancel.visible = active
		row.close.visible = !active && transfer.transferId != PENDING_ID
		val incomingId = transfer.clusterJobId
		if (!incomingId.isNullOrBlank()) {
			row.clusterJobId = incomingId
		}
		row.logName = transfer.label
		// The file copy is the SLURM job. Show Logs as soon as that starts, not only after it ends.
		// A progress update can arrive without the id; keep the one we already saw.
		val copyingFiles = transfer.status == ProjectTransferStatus.Running
			|| transfer.status == ProjectTransferStatus.Finished
			|| transfer.status == ProjectTransferStatus.Failed
			|| transfer.status == ProjectTransferStatus.Canceled
			|| transfer.progress.phase in FILE_PHASES
		row.logs.visible = copyingFiles
			&& transfer.transferId != PENDING_ID
			&& transfer.transferId != ERROR_ID
		if (transfer.status == ProjectTransferStatus.Failed && announcedFailures.add(transfer.transferId)) {
			Toast.error(transferFailureText(transfer))
		}
	}

	private fun transferFailureText(transfer: ProjectTransferData): String {
		val raw = transfer.error ?: transfer.progress.message ?: transfer.label
		val pathOnly = raw.startsWith("/") && !raw.contains(" ")
		if (!pathOnly) {
			return raw
		}
		val name = raw.substringAfterLast('/')
		return "The transfer stopped while writing $name."
	}

	private fun placeholder(
		id: String,
		label: String,
		status: ProjectTransferStatus,
		message: String
	) = ProjectTransferData(
		transferId = id,
		kind = edu.duke.bartesaghi.micromon.services.ProjectTransferKind.Clone,
		userId = "",
		projectId = "",
		status = status,
		created = 0,
		progress = edu.duke.bartesaghi.micromon.services.ProjectTransferProgress(phase = message, message = message),
		jobIds = emptyList(),
		label = label
	)

	private fun closeTransfer(transferId: String) {
		if (transferId != ERROR_ID) {
			dismissed.add(transferId)
			ProjectTransferShelf.close(transferId)
		}
		rows.remove(transferId)?.let { remove(it.root) }
		if (rows.isEmpty()) {
			visible = false
		}
	}

	private fun openLogs(transferId: String) {
		val row = rows[transferId] ?: return
		AppScope.launch {
			val clusterJobId = row.clusterJobId?.takeIf { it.isNotBlank() } ?: try {
				Services.projectTransfers.clusterJobId(transferId).takeIf { it.isNotBlank() }
			} catch (t: Throwable) {
				Toast.error(t.message ?: "Could not open the logs")
				return@launch
			}
			if (clusterJobId == null) {
				Toast.info("The cluster job has not been submitted yet")
				return@launch
			}
			row.clusterJobId = clusterJobId
			ClusterJobLogViewer.open(
				clusterJobId,
				row.logName.ifBlank { "Copy" },
				chrome = ClusterJobLogChrome.ProjectOverlay,
				panelBottom = panelBottom,
				area = area,
			)
		}
	}

	private fun confirmCancelTransfer(transfer: ProjectTransferData) {
		val question = when (transfer.kind) {
			ProjectTransferKind.Export ->
				"Stop ${transfer.label} and remove its unfinished export archive? If the export already finished, its completed files are kept."
			ProjectTransferKind.Import ->
				"Stop ${transfer.label} and remove the project or blocks created by this unfinished import?"
			ProjectTransferKind.Clone ->
				"Stop ${transfer.label} and remove the copied blocks created by this unfinished copy?"
		}
		confirmAction(
			caption = "Stop ${transfer.label}?",
			question = question,
			confirmLabel = "Stop transfer",
			cancelLabel = "Keep transferring",
			confirmStyle = ButtonStyle.DANGER,
		) {
			cancelTransfer(transfer.transferId)
		}
	}

	private fun cancelTransfer(transferId: String) {
		val row = rows[transferId] ?: return
		canceling.add(transferId)
		row.cancel.addCssClass("stopping")
		row.cancel.text = "Stopping…"
		row.cancel.title = "Click to send the stop signal again"
		AppScope.launch {
			try {
				val updated = Services.projectTransfers.cancel(transferId)
				update(updated)
				if (updated.status == ProjectTransferStatus.Finished) {
					Toast.info("This transfer already finished. The files were kept.")
				}
			} catch (t: Throwable) {
				canceling.remove(transferId)
				row.cancel.removeCssClass("stopping")
				row.cancel.text = "Stop"
				row.cancel.title = "Cancel this copy"
				Toast.error(t.message ?: "Could not cancel")
			}
		}
	}
}
