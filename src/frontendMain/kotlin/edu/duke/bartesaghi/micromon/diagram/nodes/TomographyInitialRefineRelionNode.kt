package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.TomographyInitialRefineRelionNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.IntegratedRefinementView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import io.kvision.form.select.SelectRemote
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographyInitialRefineRelionNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyInitialRefineRelionData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyInitialRefineRelionData

	companion object : NodeClientInfo {

		override val config = TomographyInitialRefineRelionNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-cube")
		override val jobClass = TomographyInitialRefineRelionData::class
		override val urlFragment = "TomographyInitialRefineRelion"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyInitialRefineRelionNode(viewport, diagram, project, job as TomographyInitialRefineRelionData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as TomographyInitialRefineRelionNode?)?.job?.args
				?: JobArgs.fromNext(TomographyInitialRefineRelionArgs(newArgValues(project, input), null))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.tomographyInitialRefineRelion.addNode(project.owner.id, project.projectId, input, args)

					callback(TomographyInitialRefineRelionNode(viewport, diagram, project, data))
					if (runAfterSave) {
						runProjectJob(project, data.jobId)
					}
				}
			}
		}

		override suspend fun makeJob(project: ProjectData, argValues: ArgValuesToml, input: CommonJobData.DataId?): JobData {
			@Suppress("NAME_SHADOWING")
			val input = input
				?: throw IllegalArgumentException("input required to make job for ${config.id}")
			val args = TomographyInitialRefineRelionArgs(
				values = argValues,
				filter = null
			)
			return Services.tomographyInitialRefineRelion.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): TomographyInitialRefineRelionData =
			Services.tomographyInitialRefineRelion.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyInitialRefineRelion.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<TomographyInitialRefineRelionArgs>?, enabled: Boolean, saveAndRun: Boolean = false, currentJobDir: String? = null, onDone: suspend (TomographyInitialRefineRelionArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographyInitialRefineRelionArgs>().apply {

				val upstreamIsPreprocessing =
					upstreamNode is TomographyPreprocessingNode
					|| upstreamNode is TomographyImportDataNode
					|| upstreamNode is TomographySessionDataNode
					|| upstreamNode is TomographyPurePreprocessingNode
					|| upstreamNode is TomographyDenoisingEvalNode
					|| upstreamNode.savedPickingTiltSeriesFilters()
				add(TomographyInitialRefineRelionArgs::filter,
					if (upstreamIsPreprocessing) {
						SelectRemote(
							serviceManager = BlocksServiceManager,
							function = IBlocksService::filterOptions,
							stateFunction = { "${upstreamNode.jobId},ALL" },
							label = "Filter tilt-series",
							preload = true
						).openMenuOnBody()
					} else {
						HiddenString()
					}
				)
				add(TomographyInitialRefineRelionArgs::filterCombo, HiddenString())

				add(TomographyInitialRefineRelionArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId, currentJobDir = currentJobDir))
			}

			val mapper = ArgsMapper<TomographyInitialRefineRelionArgs>(
				toForm = { args ->
					var a = args
					if (a.filter == null) {
						a = a.copy(filter = NoneFilterOption)
					}
					if (a.filterCombo == null) {
						a = a.copy(filterCombo = NoneFilterOption)
					}
					a
				},
				fromForm = { args ->
					var a = args
					if (a.filter == NoneFilterOption) {
						a = a.copy(filter = null)
					}
					if (a.filterCombo == NoneFilterOption) {
						a = a.copy(filterCombo = null)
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
			nodeImageButton(this@TomographyInitialRefineRelionNode, className = "image-button reconstruction-node", onSingleClick = {
				IntegratedRefinementView.go(viewport, project, job)
			}) {
				img(job.imageURL, className = dynamicImageClassName)
			}
			if (job.jobInfoString.split(":").size > 1) {
				div {
					text(job.jobInfoString.split(":")[1].replace("projections", "particles").trim())
				}
				div {
					text(job.jobInfoString.split(":")[0].trim())
				}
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, currentJobDir = jobDir, onDone = makeEditOnDone(job.args, Services.tomographyInitialRefineRelion::edit))
	}
}
