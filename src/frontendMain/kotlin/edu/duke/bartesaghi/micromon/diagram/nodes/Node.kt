package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.Paths
import edu.duke.bartesaghi.micromon.canWrite
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.components.BlockPaths
import edu.duke.bartesaghi.micromon.components.BlockPageTab
import edu.duke.bartesaghi.micromon.components.JobsMonitor
import edu.duke.bartesaghi.micromon.components.PathPopup
import edu.duke.bartesaghi.micromon.components.BlockRunState
import edu.duke.bartesaghi.micromon.components.BlockStatus
import edu.duke.bartesaghi.micromon.components.forms.BlockArgsForm
import edu.duke.bartesaghi.micromon.components.forms.copyStringToClipboard
import edu.duke.bartesaghi.micromon.components.forms.focusASAP
import edu.duke.bartesaghi.micromon.components.forms.onEnter
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.nodes.NodeConfig
import edu.duke.bartesaghi.micromon.pyp.Arg
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.toArgValues
import edu.duke.bartesaghi.micromon.services.CommonJobData
import edu.duke.bartesaghi.micromon.services.JobArgs
import edu.duke.bartesaghi.micromon.services.JobData
import edu.duke.bartesaghi.micromon.services.ProjectData
import edu.duke.bartesaghi.micromon.services.Services
import edu.duke.bartesaghi.micromon.services.jobArgs
import edu.duke.bartesaghi.micromon.views.Viewport
import edu.duke.bartesaghi.micromon.views.admin.Admin
import io.kvision.form.text.textInput
import io.kvision.html.*
import io.kvision.modal.Modal
import io.kvision.panel.tabPanel
import io.kvision.toast.Toast
import js.micromondiagrams.MicromonDiagrams
import js.react.React
import js.react.ReactBuilder
import js.react.elems
import js.reactdiagrams.ReactDiagrams
import js.values
import kotlinx.browser.document
import org.w3c.dom.HTMLElement


abstract class Node(
	val viewport: Viewport,
	val diagram: Diagram,
	val type: MicromonDiagrams.NodeType,
	val config: NodeConfig,
	val project: ProjectData,
	baseJob: JobData
) {

	val jobId: String get() = baseJob.jobId

	var refreshImagesOnNextJobUpdate: Boolean = false

	var baseJob: JobData = baseJob
		set(value) {
			field = value
			model.name = value.numberedName
			renderButtons()
			renderContent(refreshImagesOnNextJobUpdate)
			refreshImagesOnNextJobUpdate = false
		}

	/** True while an export, import, or copy is still writing this block. */
	fun isTransferring(): Boolean =
		transferLabel != null || !baseJob.common.transferId.isNullOrBlank()

	val model = type.model().apply {
		name = baseJob.numberedName
		inputsExclusive = config.inputsExclusive
	}

	private val inPortsByData = HashMap<String,ReactDiagrams.DefaultPortModel>()
	private val outPortsByData = HashMap<String,ReactDiagrams.DefaultPortModel>()

	data class Pos(
		val x: Double,
		val y: Double
	)

	val x: Double get() =
		model.getX().toDouble()
	val y: Double get() =
		model.getY().toDouble()

	/**
	 * Coordinates used by auto-placement. Prefer saved job data because the
	 * off-screen block-view diagram's React model often reports (0, 0).
	 */
	val layoutX: Double get() {
		val saved = baseJob.common.x
		val live = x
		return if (live.isFinite() && (live != 0.0 || saved == 0.0)) live else saved
	}
	val layoutY: Double get() {
		val saved = baseJob.common.y
		val live = y
		return if (live.isFinite() && (live != 0.0 || saved == 0.0)) live else saved
	}
	var pos: Pos
		get() = model.getPosition().let {
			Pos(
				x = it.x.toDouble(),
				y = it.y.toDouble()
			)
		}
		set(value) {
			model.setPosition(value.x, value.y)
		}

	init {

		// make sure the inputs and outputs don't overlap, since it actually happened
		if (config.inputs.any { input -> config.outputs.any { output -> input.id == output.id } }) {
			throw IllegalStateException("inputs overlap with outputs for node ${config.id}:"
				+ "\n\tinputs: ${config.inputs.map { it.name }}"
				+ "\n\toutputs: ${config.inputs.map { it.name }}"
			)
		}

		// create ports for the data
		for (data in config.inputs) {
			val port = model.addInPort(data.id, data.name)
			port.setLocked(true)
			inPortsByData[data.id] = port
			// TODO: need click actions here?
		}
		for (data in config.outputs) {
			val port = model.addOutPort(data.id, data.name)
			port.setLocked(true)
			outPortsByData[data.id] = port
			diagram.onClick.register(port) {
				onOutPortClick?.invoke(data)
			}
		}

		// initialize the position
		model.setPosition(baseJob.common.x, baseJob.common.y)
	}

	val inPorts: List<ReactDiagrams.PortModel> =
		config.inputs.mapNotNull { inPortsByData[it.id] }

	val outPorts: List<ReactDiagrams.PortModel> =
		config.outputs.mapNotNull { outPortsByData[it.id] }

	fun getInPort(data: NodeConfig.Data) =
		inPortsByData[data.id]

	fun getInPortOrThrow(data: NodeConfig.Data) =
		getInPort(data) ?: throw NoSuchElementException("no in port in node ${config.id} for data: ${data.id}")

	fun getOutPort(data: NodeConfig.Data) =
		outPortsByData[data.id]

	fun getOutPortOrThrow(data: NodeConfig.Data) =
		getOutPort(data) ?: throw NoSuchElementException("no out port in node ${config.id} for data: ${data.id}")

	var onOutPortClick: ((NodeConfig.Data) -> Unit)? = null
	var onDeleteClick: (() -> Unit)? = null
	var onEdited: (() -> Unit)? = null
	var onCopyClick: (() -> Unit)? = null
	var onMakeRunnableClick: (() -> Unit)? = null
	var onMakeUpToDateClick: (() -> Unit)? = null
	var onDeleteFilesClick: (() -> Unit)? = null
	var onShowLatestLogClick: (() -> Unit)? = null

	var selected: Boolean
		get() = model.selected
		set(value) { model.selected = value }

	data class Upstream(
		val node: Node,
		/** data leaving this node */
		val outData: NodeConfig.Data,
		/** data entering the downstream node */
		val inData: NodeConfig.Data
	) {
		fun outDataId(): CommonJobData.DataId =
			CommonJobData.DataId(node.jobId, outData.id)

		fun inDataId(node: Node): CommonJobData.DataId =
			CommonJobData.DataId(node.jobId, inData.id)
	}

	/**
	 * Returns all nodes whose outputs are linked into this node
	 */
	fun getUpstreams(): List<Upstream> =
		inPorts.flatMap { inPort ->
			val inData = config.getInputOrThrow(inPort.getName())
			inPort.getLinks().values.mapNotNull m@{ link ->
				val outPort = link.getSourcePort()
					?: return@m null
				val node = diagram.findNode(outPort.getNode())
					?: return@m null
				val outData = node.config.findOutput(outPort.getName())
					?: return@m null
				Upstream(node, outData, inData)
			}
		}

	/**
	 * Returns all nodes whose outputs are linked to this node
	 */
	fun getUpstreamNodes(): List<Node> =
		getUpstreams()
			.map { it.node }

	/**
	 * Returns the one node whose outputs are linked to this node.
	 * It no node is upstream, an error will be thrown.
	 * If more than one node matches the criterion, an error will be thrown.
	 */
	fun getUpstreamNodeOrThrow(): Node {
		val nodes = getUpstreams()
		return when (nodes.size) {
			0 -> throw IllegalStateException("no upstream node found, but expected one")
			1 -> nodes.first().node
			else -> throw IllegalStateException("multiple nodes found, but expected only one")
		}
	}

	/**
	 * Gets all the upstream nodes, and their upstream nodes, and their upstream nodes, and so on.
	 * Nodes are returned in BFS order.
	 */
	fun getUpstreamNodesIteratively(): List<Node> =
		iterate(Node::getUpstreamNodes)

	/**
	 * Returns all nodes whose inputs are linked from this node
	 */
	fun getDownstreamNodes(): List<Node> =
		outPorts
			.flatMap { it.getLinks().values }
			.mapNotNull { it.getTargetPort()?.getNode() }
			.mapNotNull { diagram.findNode(it) }

	/**
	 * Gets all the downstream nodes, and their downstream nodes, and their downstream nodes, and so on.
	 * Nodes are returned in BFS order.
	 */
	fun getDownstreamNodesIteratively(): List<Node> =
		iterate(Node::getDownstreamNodes)

	private fun iterate(generator: Node.() -> List<Node>): List<Node> {

		val out = ArrayList<Node>()
		val outLookup = HashSet<String>()

		var batch = generator()
			.deduplicate()
		while (batch.isNotEmpty()) {
			out.addAll(batch)
			outLookup.addAll(batch.map { it.jobId })
			batch = batch
				.flatMap { it.generator() }
				.deduplicate()
				.filter { it.jobId !in outLookup }
		}

		return out
	}


	/**
	 * Sets the buttons of the diagram node.
	 * Uses react elements.
	 */
	fun buttons(block: ReactBuilder.() -> Unit) {
		model.setButtons(*React.elems(block))
		diagram.update()
	}

	/**
	 * Sets the content of the diagram node.
	 * Uses react elements.
	 */
	fun content(clear: Boolean = false, block: ReactBuilder.() -> Unit) {
		if (clear) {
			model.setContent()
			diagram.update()
		}
		model.setContent(*React.elems(block))
		diagram.update()
	}

	enum class Status {
		Unknown,
		Changed,
		Waiting,
		Running,
		Ended
	}

	/**
	 * Counts every write to [status], even one that doesn't change it, so a caller can tell
	 * whether newer news about this block (a run init, a start, a finish) came in meanwhile.
	 */
	var statusWrites = 0
		private set

	var status = Status.Unknown
		set(value) {
			statusWrites += 1
			if (field == value) {
				return
			}
			field = value
			renderButtons()
		}

	/** True when this block has a notes file. Set after the project graph loads. */
	var hasNotes: Boolean = false
		set(value) {
			if (field == value) {
				return
			}
			field = value
			renderButtons()
		}

	/** Shown on the block while a transfer is copying or exporting its files. */
	var transferLabel: String? = null
		private set

	/** Export uses a different chrome icon from copy and import. */
	private var transferExport: Boolean = false

	fun indicateTransfer(label: String?, export: Boolean = false) {
		if (transferLabel == label && transferExport == export) {
			return
		}
		transferLabel = label
		transferExport = export
		renderButtons()
	}

	enum class EditMode(val enabled: Boolean, val label: String, val title: String) {
		None(false, "Read/Edit", "Reading and editing is disabled"),
		Full(true, "Edit", "Edit the block options"),
		ReadOnly(true, "Read", "See the block options")
	}

	fun currentEditMode(): EditMode =
		when (status) {

			Status.Unknown -> EditMode.None

			Status.Changed,
			Status.Ended -> if (project.canWrite()) {
				EditMode.Full
			} else {
				EditMode.ReadOnly
			}

			Status.Waiting,
			Status.Running -> EditMode.ReadOnly
		}

	/** Opens the block Parameters tab, matching the actions menu Edit/Read action. */
	fun openEditFromUi() {
		when (currentEditMode()) {
			EditMode.None -> Unit
			EditMode.Full,
			EditMode.ReadOnly -> BlockPaths.go(project, baseJob.jobId, BlockPageTab.Parameters)
		}
	}

	fun renderButtons() {

		buttons {

			// show the status indicators
			when (status) {

				Status.Unknown -> {
					i(BlockStatus.iconClassWithStatus("fas fa-question", status), title = "Unknown")
				}

				Status.Changed -> {
					i(BlockStatus.iconClassWithStatus("fas fa-asterisk", status), title = "This block has changes")
				}

				Status.Waiting -> {
					i(BlockStatus.iconClassWithStatus("fas fa-clock", status), title = "This block is waiting to run")
				}

				Status.Running -> {
					i(BlockStatus.iconClassWithStatus(JobsMonitor.IconRunning, status), title = "This block is running")
				}

				Status.Ended -> {
					if (BlockRunState.isServerRunnable(this@Node)) {
						i(BlockStatus.iconClassWithStatus("fas fa-recycle", status), title = "This block is out-of-date")
					}
				}
			}

			if (isMissingRequiredArgs) {
				i(
					"${BlockStatus.IconMissingRequired} ${BlockStatus.ClassMissingRequiredIcon}",
					title = BlockStatus.TitleMissingRequired
				)
			}

			if (hasNotes) {
				i("fas fa-sticky-note block-notes-indicator", title = "This block has notes")
			}

			transferLabel?.let { label ->
				val icon = if (transferExport) "fas fa-file-export" else "fas fa-copy"
				i("$icon block-transfer-indicator", title = label)
			}

			val transferring = isTransferring()
			val enableDelete = !transferring && when (status) {

				Status.Changed,
				Status.Ended -> true

				else -> false
			}

			val editMode = currentEditMode()


			// add a menu button (kebab — match gallery / list / dashboard)
			dropdownButton(
				className = "btn",
				title = "Actions",
				onMouseDown = { event ->
					// The parent dom node of this one listens to mousedown events
					// to handle node dragging and selection, but we don't want to
					// do any of those things when clicking this button, so prevent
					// the event from bubbling up to the parent dom node.
					event.stopPropagation()
				},
				buttonBlock = {
					icon("fas fa-ellipsis-v")
				},
				menuBlock = {

					// rename link
					dropdownItem(enabled = project.canWrite(), title = "Rename this block", onClick = {
						showRename()
					}) {
						icon("fas fa-i-cursor", className = "icon")
						text("Rename")
					}

					// copy link
					dropdownItem(enabled = project.canWrite() && onCopyClick != null, title = "Make a copy of this block", onClick = {
						onCopyClick?.invoke()
					}) {
						icon("far fa-clone", className = "icon")
						text("Copy")
					}

					// edit link
					dropdownItem(enabled = editMode.enabled, title = editMode.title, onClick = {
						openEditFromUi()
					}) {
						when (editMode) {
							EditMode.None,
							EditMode.Full -> icon("fas fa-edit", className = "icon")
							EditMode.ReadOnly -> icon("far fa-file-alt", className = "icon")
						}
						text(editMode.label)
					}

					dropdownItem(title = "Open notes for this block", onClick = {
						BlockPaths.go(project, baseJob.jobId, BlockPageTab.Notes)
					}) {
						icon("fas fa-sticky-note", className = "icon")
						text("Notes")
					}
					dropdownDivider()

					// show log link
					dropdownItem(enabled = onShowLatestLogClick != null, title = "Navigate to the most recent logs for this block", onClick = {
						onShowLatestLogClick?.invoke()
					}) {
						icon("fas fa-external-link-alt", className = "icon")
						text("Navigate to latest logs")
					}

					// show folder link
					dropdownItem(title = "Shows the filesystem location for this project block", onClick = {
						PathPopup.show("${baseJob.numberedName} filesystem location", baseJob.common.path)
					}) {
						icon("fas fa-location-arrow", className = "icon")
						text("Show filesystem location")
					}

					// copy folder link
					dropdownItem(title = "Copies the filesystem location for this project block to the clipboard", onClick = {
						if (copyStringToClipboard(baseJob.common.path)) {
							Toast.info("Path copied to clipboard")
						} else {
							Toast.warning("Failed to copy path to clipboard")
						}
					}) {
						icon("fas fa-copy", className = "icon")
						text("Copy filesystem location")
					}

					dropdownDivider()

					// wipe links
					dropdownItem(enabled = project.canWrite() && BlockRunState.canMakeRunnableServer(this@Node), title = "Make this block runnable", onClick = {
						onMakeRunnableClick?.invoke()
					}) {
						icon("fas fa-recycle", className = "icon")
						text("Make runnable")
					}

					dropdownItem(enabled = project.canWrite() && BlockRunState.canMarkUpToDateServerMenu(this@Node), title = "Reset runnable state and mark this block as up to date", onClick = {
						onMakeUpToDateClick?.invoke()
					}) {
						icon("fas fa-check-double", className = "icon")
						text("Make up-to-date")
					}

					dropdownItem(enabled = project.canWrite() && !transferring, title = if (transferring) {
						"Can't delete files while this block is being copied"
					} else {
						"Delete any intermediate files and data produced by this block, but keep the block configuration"
					}, onClick = {
						onDeleteFilesClick?.invoke()
					}) {
						icon("fas fa-eraser", className = "icon")
						text("Delete files and data")
					}

					dropdownDivider()

					// delete link
					dropdownItem(enabled = project.canWrite() && enableDelete, title = if (transferring) {
						"Can't delete this block while it is being copied"
					} else {
						"Delete this block"
					}, onClick = {
						onDeleteClick?.invoke()
					}) {
						icon("fas fa-trash", className = "icon")
						text("Delete")
					}

					// debug options
					if (Admin.info.peek()?.debug == true) {

						dropdownDivider()
						dropdownHeader {
							text("Debug Tools:")
						}

						// tool to show the all of the pyp args saved in this block
						dropdownItem(title = "Show pyp args", onClick = {
							showPypArgs(this@Node)
						}) {
							icon("fas fa-user-shield", className = "icon")
							text("pyp args")
						}
					}
				}
			)
		}
	}

	abstract fun renderContent(refreshImages: Boolean)

	/**
	 * called when then job is queued for running so the args can be updated
	 */
	abstract fun onRunInit()

	abstract fun onEdit(enabled: Boolean = false)

	protected suspend fun runBlock() {
		runProjectJob(project, jobId)
	}

	protected suspend fun <T : Any> saveEditsAndMaybeRun(
		getArgs: () -> JobArgs<T>,
		newArgs: T,
		edit: suspend (String, T?) -> JobData,
		runAfterSave: Boolean
	) {
		saveArgEdit(getArgs(), newArgs, edit)
		if (runAfterSave) {
			runBlock()
		}
	}

	/**
	 * Saves new args for this block and brings the node's state along with them, so a change made
	 * outside the parameters form still marks the block as needing another run.
	 *
	 * Args that already match are left alone, which is what makes this safe to call on every
	 * attempt rather than only when the caller believes something changed.
	 *
	 * @return whether anything was saved
	 */
	suspend fun <T : Any> saveArgEdit(
		currentArgs: JobArgs<T>,
		newArgs: T,
		edit: suspend (String, T?) -> JobData
	): Boolean {
		val diff = currentArgs.diff(newArgs)
		if (!diff.shouldSave) {
			return false
		}
		baseJob = edit(baseJob.jobId, diff.newNextArgs(newArgs))
		edited()
		return true
	}

	protected fun <T : Any> makeEditOnDone(
		edit: suspend (String, T?) -> JobData
	): suspend (T, Boolean) -> Unit = { newArgs, runAfterSave ->
		saveEditsAndMaybeRun(
			getArgs = {
				baseJob.jobArgs() as? JobArgs<T>
					?: error("No job args for ${baseJob::class.simpleName}")
			},
			newArgs,
			edit,
			runAfterSave,
		)
	}

	protected fun <T : Any> makeEditOnDone(
		currentArgs: JobArgs<T>,
		edit: suspend (String, T?) -> JobData
	): suspend (T, Boolean) -> Unit = makeEditOnDone(edit)

	/**
	 * called after onEdit() overrides have made changes to this node/job
	 */
	protected fun edited() {

		// update the changed indicators
		if (status == Status.Ended && baseJob.isChanged()) {
			status = Status.Changed
		} else if (status == Status.Changed && !baseJob.isChanged()) {
			status = Status.Ended
		}

		// notify listeners
		onEdited?.invoke()
	}

	private fun showRename() {

		val win = Modal(
			caption = "Rename",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup")
		)

		val nameText = win.textInput(value = baseJob.name)
		val renameButton = Button("Rename")
			.also { win.addButton(it) }

		fun submit() {

			// get the name
			val name = nameText.value
				?: return

			win.hide()

			// apply the name change
			AppScope.launch {
				baseJob = JobData.deserialize(Services.projects.renameJob(jobId, name))
			}
		}

		// wire up events
		renameButton.onClick { submit() }
		nameText.onEnter { submit() }

		win.focusASAP(nameText)
		win.show()
	}

	fun render(refreshImages: Boolean = false) {
		renderButtons()
		renderContent(refreshImages)
	}

	val projectDir: String get() =
		project.path

	val jobDir: String get() =
		Paths.join(projectDir, "${config.id}-$jobId")

	fun newestArgValues(): ArgValuesToml? =
		baseJob.newestArgValues()

	/**
	 * Returns true iff the node argument values have satisfied all the requirements,
	 * like all required arguments should have values
	 */
	suspend fun validate(): Boolean {

		val values = newestArgValues()
			?: return false

		val args = config.clientInfo.pypArgs.get()
		val argValues = values.toArgValues(args)

		// just check for missing required values for now
		return args.args.none { arg ->
			arg.isActivelyRequired(argValues, config.configId) && argValues[arg] == null
		}
	}

	/**
	 * Returns the required arguments that have no value.
	 *
	 * Unlike [validate], a block with no saved arguments at all isn't automatically a
	 * failure here: it only counts as missing something if the block actually has
	 * required arguments. Fields hidden by a condition are not required.
	 */
	suspend fun missingRequiredArgs(): List<Arg> {
		val args = config.clientInfo.pypArgs.get()
		val argValues = (newestArgValues() ?: "").toArgValues(args)
		return args.args.filter { arg ->
			arg.isActivelyRequired(argValues, config.configId) && argValues[arg] == null
		}
	}

	/** True once [refreshValidity] has found this block to be missing required arguments. */
	var isMissingRequiredArgs: Boolean = false
		private set

	/** The arguments [refreshValidity] last checked, so unchanged blocks don't get re-parsed. */
	private var validatedArgValues: ArgValuesToml? = null
	private var hasValidated: Boolean = false

	/**
	 * Re-runs [missingRequiredArgs] if the block's arguments changed since the last check.
	 *
	 * Returns true iff [isMissingRequiredArgs] changed. The caller repaints, so a whole
	 * diagram's worth of blocks can be checked and then drawn in a single pass.
	 */
	suspend fun refreshMissingRequiredArgs(): Boolean {

		val values = newestArgValues()
		if (hasValidated && validatedArgValues == values) {
			return false
		}

		val missing = try {
			missingRequiredArgs().isNotEmpty()
		} catch (t: Throwable) {
			// an argument schema that won't load isn't the block's fault, so don't flag the block
			console.warn("failed to check required arguments for block $jobId", t)
			false
		}

		hasValidated = true
		validatedArgValues = values

		if (isMissingRequiredArgs == missing) {
			return false
		}
		isMissingRequiredArgs = missing
		model.invalid = missing
		return true
	}

	/**
	 * Gets the raw HTML DOM element that was created by React
	 */
	fun getHTMLElement(): HTMLElement? =
		document
			.querySelector("div[data-nodeid=\"${model.getID()}\"]")
			as? HTMLElement
}


fun List<Node>.deduplicate(): List<Node> {
	val lookup = HashSet<String>()
	return filter {
		if (it.jobId in lookup) {
			false
		} else {
			lookup.add(it.jobId)
			true
		}
	}
}


private fun showPypArgs(node: Node) {
	AppScope.launch {

		val win = Modal(
			caption = "pyp args",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup")
		)

		suspend fun renderArgs(toml: ArgValuesToml?): Div {

			val elem = Div(classes = setOf("debug-pyp-args", "max-height-dialog"))

			if (toml == null) {
				elem.div("(no pyp args in this position)", classes = setOf("empty", "spaced"))
				return elem
			}

			// parse the args
			val args = node.config.clientInfo.pypArgs.get()
			val values = toml.toArgValues(args)

			// render them in the groups
			for (group in args.groups) {
				elem.h2(group.groupId)
				elem.div(classes = setOf("group")) {
					for (arg in args.args(group)) {
						div(classes = setOf("arg")) {
							span(arg.argId, classes = setOf("argId"))
							span(":")
							val value = values[arg]
							if (value == null) {
								if (arg.default != null) {
									span("(default)", classes = setOf("empty"))
								} else {
									span("(not present)", classes = setOf("empty"))
								}
							} else {
								span("(${value::class.simpleName})", classes = setOf("type"))
								span(":")
								span(value.toString(), classes = setOf("value"))
							}
						}
					}
				}
			}

			return elem
		}

		val renderedFinished = renderArgs(node.baseJob.finishedArgValues())
		val renderedNext = renderArgs(node.baseJob.nextArgValues())

		win.tabPanel(classes = setOf("tabs")) {
			addTab("Finished", renderedFinished)
			addTab("Next", renderedNext)
		}

		win.show()
	}
}

/**
 * Block preview image: single-click opens the block view; double-click opens parameters.
 */
fun ReactBuilder.nodeImageButton(
	node: Node,
	className: String = "image-button",
	onSingleClick: () -> Unit,
	block: (ReactBuilder.() -> Unit)? = null,
) {
	var pendingClick: Int? = null
	var suppressNextClick = false

	button(
		className = className,
		title = "Click to open block · Double-click for parameters",
		onClick = click@{
			if (suppressNextClick) {
				suppressNextClick = false
				return@click
			}
			pendingClick?.let { kotlinx.browser.window.clearTimeout(it) }
			pendingClick = kotlinx.browser.window.setTimeout({
				pendingClick = null
				onSingleClick()
			}, 250)
		},
		onDoubleClick = {
			pendingClick?.let { kotlinx.browser.window.clearTimeout(it) }
			pendingClick = null
			suppressNextClick = true
			BlockPaths.go(node.project, node.baseJob.jobId, BlockPageTab.Parameters)
		},
		block = block,
	)
}

fun extractPreviewThumbClass(galleryImageURLs: List<String>): String =
	if (galleryImageURLs.isNotEmpty()) {
		"image-button reconstruction-node extract-preview-thumb"
	} else {
		"image-button reconstruction-node"
	}

@Suppress("UNUSED_PARAMETER")
fun ReactBuilder.extractPreviewThumb(galleryImageURLs: List<String>, imageURL: String) {
	img(imageURL, className = dynamicImageClassName)
}

/** Two-line thumbnail caption: extra detail, then iteration — same layout as other refine blocks. */
fun ReactBuilder.renderSvaJobInfo(info: String) {
	val parts = info.split(":").map { it.trim() }.filter { it.isNotEmpty() }
	if (parts.size > 1) {
		div { text(parts[1]) }
		div { text(parts[0]) }
	} else if (parts.isNotEmpty()) {
		div { text(parts[0]) }
	}
}

suspend fun runProjectJobs(project: ProjectData, jobIds: List<String>) {
	edu.duke.bartesaghi.micromon.views.SingleParticleClassSelectionView.commitPendingFor(jobIds)
	edu.duke.bartesaghi.micromon.views.SingleParticleClass3dSelectionView.commitPendingFor(jobIds)
	edu.duke.bartesaghi.micromon.views.TomographyClassSelectionView.commitPendingFor(jobIds)
	edu.duke.bartesaghi.micromon.views.TomographyClass3dSelectionView.commitPendingFor(jobIds)
	edu.duke.bartesaghi.micromon.views.TomographySvaClassifyView.commitPendingFor(jobIds)
	edu.duke.bartesaghi.micromon.views.TomographySvaRefineView.commitPendingFor(jobIds)
	Services.projects.run(project.owner.id, project.projectId, jobIds)
}

suspend fun runProjectJob(project: ProjectData, jobId: String) {
	try {
		val node = BlockArgsForm.currentNode?.takeIf { it.jobId == jobId }
		val writesBefore = node?.statusWrites
		runProjectJobs(project, listOf(jobId))
		// the run exists now; on a slow site its websocket message can come seconds later,
		// and until then the Run button would offer a second run of the block (issue 166).
		// Only if nothing newer came in meanwhile, eg a launch that already failed
		if (node != null && node.statusWrites == writesBefore) {
			node.status = Node.Status.Waiting
		}
		BlockArgsForm.saveAndRunJobId = jobId
		BlockArgsForm.onSaveAndRun?.invoke()
	} catch (t: Throwable) {
		Toast.error(t.message ?: "(Unknown error)")
	}
}
