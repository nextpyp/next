package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.bottomLeftToastOptions
import edu.duke.bartesaghi.micromon.components.CopyFilesProgressToast
import edu.duke.bartesaghi.micromon.components.LabeledToggle
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.nodes.TomographyPickingNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.reportError
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographyPickingView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.core.onEvent
import io.kvision.form.formPanel
import io.kvision.form.select.SelectRemote
import io.kvision.html.Button
import io.kvision.html.div
import io.kvision.modal.Modal
import io.kvision.toast.Toast
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType
import kotlinx.coroutines.delay
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine


class TomographyPickingNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyPickingData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyPickingData

	companion object : NodeClientInfo {

		override val config = TomographyPickingNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-crosshairs")
		override val jobClass = TomographyPickingData::class
		override val urlFragment = "tomographyPicking"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyPickingNode(viewport, diagram, project, job as TomographyPickingData)

		override suspend fun copyBlock(
			viewport: Viewport,
			diagram: Diagram,
			project: ProjectData,
			input: CommonJobData.DataId?,
			copyFrom: Node,
		): Node {
			@Suppress("NAME_SHADOWING")
			val input = input
				?: throw IllegalArgumentException("input required to copy block for ${config.id}")
			val srcNode = copyFrom as TomographyPickingNode
			var args = srcNode.job.args.newest()?.args
			var copyArgs: TomographyPickingCopyArgs? = null

			if (args != null) {
				copyArgs = showCopyForm(srcNode)
				if (copyArgs.copyParticlesToManual) {
					val values = args.values.toArgValues(pypArgs.get())
					values.tomoPickMethod = TomoPickMethod.Manual
					args = args.copy(values.toToml())
				}
			}

			val jobArgs = if (args != null) {
				JobArgs.fromNext(args)
			} else {
				JobArgs.fromNext(TomographyPickingArgs(newArgValues(project, input), null, null))
			}
			val saveArgs = jobArgs.newest()?.args
				?: TomographyPickingArgs(newArgValues(project, input), null, null)
			val data = addNodeMaybeCopyingFiles(
				project,
				srcNode,
				input,
				saveArgs,
				copyArgs,
			)
			return TomographyPickingNode(viewport, diagram, project, data)
		}

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {

			// handle copying from the source node
			val srcNode = copyFrom as TomographyPickingNode?
			var jobArgs: JobArgs<TomographyPickingArgs>? = null
			var copyArgs: TomographyPickingCopyArgs? = null

			if (srcNode != null) {
				var args = srcNode.job.args.newest()?.args
				if (args != null) {

					// ask the user to pick args
					copyArgs = showCopyForm(srcNode)

					// if we're copying the particles to manual, also change the detect method to manual
					if (copyArgs.copyParticlesToManual) {
						val values = args.values.toArgValues(pypArgs.get())
						values.tomoPickMethod = TomoPickMethod.Manual
						args = args.copy(values.toToml())
					}

					jobArgs = JobArgs.fromNext(args)
				}
			}

			if (jobArgs == null) {
				jobArgs = JobArgs.fromNext(TomographyPickingArgs(newArgValues(project, input), null, null))
			}

			form(config.name, outNode, jobArgs, true, saveAndRun = true) { args, runAfterSave ->

				// save the node to the server
				AppScope.launch {
					val data = try {
						addNodeMaybeCopyingFiles(project, srcNode, input, args, copyArgs)
					} catch (t: Throwable) {
						Toast.error(
							t.message ?: "(Unknown error)",
							options = if (copyArgs?.copyData == true) bottomLeftToastOptions else null,
						)
						return@launch
					}

					// send the node back to the diagram
					callback(TomographyPickingNode(viewport, diagram, project, data))
					if (runAfterSave) {
						runProjectJob(project, data.jobId)
					}
				}
			}
		}

		/**
		 * Calls addNode, showing a sticky progress toast when [copyArgs] requests copying files and data
		 * (that RPC can take minutes on large jobs / slow filesystems).
		 */
		private suspend fun addNodeMaybeCopyingFiles(
			project: ProjectData,
			srcNode: Node?,
			input: CommonJobData.DataId,
			args: TomographyPickingArgs,
			copyArgs: TomographyPickingCopyArgs?,
		): TomographyPickingData {
			val progress = if (copyArgs?.copyData == true) {
				try {
					val projectLabel = project.projectNumber?.let { "P$it" } ?: "P??"
					CopyFilesProgressToast(projectLabel, srcNode?.baseJob?.shortNumberedName)
				} catch (t: Throwable) {
					t.reportError()
					null
				}
			} else {
				null
			}

			// Let the browser paint the progress toast before the (possibly long) RPC.
			if (progress != null) {
				delay(50)
			}

			try {
				val data = Services.tomographyPicking.addNode(
					project.owner.id,
					project.projectId,
					input,
					args,
					copyArgs,
				)
				if (progress != null) {
					Toast.success(
						"Files and data copied.",
						options = bottomLeftToastOptions,
					)
				}
				return data
			} finally {
				progress?.close()
			}
		}

		private suspend fun showCopyForm(src: Node): TomographyPickingCopyArgs = suspendCoroutine { continuation ->

			val win = Modal(
				caption = "Copy Block: ${config.name}",
				escape = true,
				closeButton = true,
				classes = setOf("dashboard-popup")
			)

			val form = win.formPanel<TomographyPickingCopyArgs>().apply {

				val dataCheck = LabeledToggle(
					value = false,
					label = "Copy files and data",
				)
				val particlesCheck = LabeledToggle(
					value = false,
					label = "Make automatically-picked particles editable",
				)

				// make the particles check only enabled iff copy data is checked
				particlesCheck.enabled = false
				dataCheck.onEvent {
					change = {
						if (dataCheck.value) {
							particlesCheck.enabled = true
						} else {
							particlesCheck.enabled = false
							particlesCheck.value = false
						}
					}
				}

				add(TomographyPickingCopyArgs::copyFromJobId, HiddenString(src.jobId))
				add(TomographyPickingCopyArgs::copyData, dataCheck)
				add(TomographyPickingCopyArgs::copyParticlesToManual, particlesCheck)
			}

			win.div(classes = setOf("spaced")) {
				content = (
					"NOTE: When copying files and data,"
					+ " if this block has a lot of files to copy,"
					+ " the copy process could take several minutes,"
					+ " depending on the speed of your file system"
				)
			}

			win.addButton(Button("Next").onClick {
				win.hide()
				continuation.resume(form.getData())
			})

			win.show()
		}

		override suspend fun makeJob(project: ProjectData, argValues: ArgValuesToml, input: CommonJobData.DataId?): JobData {
			@Suppress("NAME_SHADOWING")
			val input = input
				?: throw IllegalArgumentException("input required to make job for ${config.id}")
			val args = TomographyPickingArgs(
				values = argValues,
				filter = null,
				particlesName = null
			)
			return Services.tomographyPicking.addNode(project.owner.id, project.projectId, input, args, null)
		}

		override suspend fun getJob(jobId: String): TomographyPickingData =
			Services.tomographyPicking.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyPicking.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<TomographyPickingArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (TomographyPickingArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographyPickingArgs>().apply {

				val upstreamIsPreprocessing =
					upstreamNode is TomographyPreprocessingNode
					|| upstreamNode is TomographyPurePreprocessingNode
					|| upstreamNode is TomographyImportDataNode
					|| upstreamNode is TomographyImportDataPureNode
					|| upstreamNode is TomographySessionDataNode
					|| upstreamNode is TomographyRelionDataNode

				add(TomographyPickingArgs::filter,
					// look for the preprocessing job in the upstream node to get the filter
					if (upstreamIsPreprocessing) {
						SelectRemote(
							serviceManager = BlocksServiceManager,
							function = IBlocksService::filterOptions,
							stateFunction = { upstreamNode.jobId },
							label = "Filter tomograms",
							preload = true
						)
					} else {
						HiddenString()
					}
				)

				val upstreamIsCombinedPreprocessing =
					upstreamNode is TomographyPreprocessingNode
					|| upstreamNode is TomographyImportDataNode
					|| upstreamNode is TomographySessionDataNode
					|| upstreamNode is TomographyRelionDataNode
				add(TomographyPickingArgs::particlesName,
					if (upstreamIsCombinedPreprocessing) {
						SelectRemote(
							serviceManager = ParticlesServiceManager,
							function = IParticlesService::getListOptions,
							stateFunction = { "${OwnerType.Project.id}/${upstreamNode.jobId}" },
							label = "Select list of particles",
							preload = true
						)
					} else {
						HiddenString()
					}
				)

				add(TomographyPickingArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			// use the none filter option for the particles name in the form,
			// since the control can't handle nulls
			val mapper = ArgsMapper<TomographyPickingArgs>(
				toForm = { args ->
					var a = args
					if (a.filter == null) {
						a = a.copy(filter = NoneFilterOption)
					}
					if (a.particlesName == null) {
						a = a.copy(particlesName = NoneFilterOption)
					}
					a
				},
				fromForm = { args ->
					var a = args
					if (a.filter == NoneFilterOption) {
						a = a.copy(filter = null)
					}
					if (a.particlesName == NoneFilterOption) {
						a = a.copy(particlesName = null)
					}
					a
				}
			)
			
			form.init(args, mapper)
			if (enabled) {
				host.addSaveResetButtons(form, args, mapper, saveAndRun = saveAndRun, onDone = onDone)
			}
			}
		}
	}

	init {
		render()
	}

	override fun renderContent(refreshImages: Boolean) {

		content {
			nodeImageButton(this@TomographyPickingNode, className = "image-button", onSingleClick = {
				TomographyPickingView.go(viewport, project, job)
			}) {
				img(job.imageUrl, className = dynamicImageClassName)
			}
			div(className = "count") {
				text("${job.numParticles.formatWithDigitGroupsSeparator()} particles")
			}
		}

		if (refreshImages) {
			getHTMLElement()?.revalidateDynamicImages()
		}
	}

	override fun onRunInit() {
		job.args.run()
	}

	override fun onEdit(enabled: Boolean) {
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.tomographyPicking::edit))
	}
}
