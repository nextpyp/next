package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.TomographyDenoisingTrainingNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographyDenoisingTrainingView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.select.SelectRemote
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographyDenoisingTrainingNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyDenoisingTrainingData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyDenoisingTrainingData

	companion object : NodeClientInfo {

		override val config = TomographyDenoisingTrainingNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-hand-sparkles")
		override val jobClass = TomographyDenoisingTrainingData::class
		override val urlFragment = "tomographyDenoisingTraining"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyDenoisingTrainingNode(viewport, diagram, project, job as TomographyDenoisingTrainingData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as TomographyDenoisingTrainingNode?)?.job?.args
				?: JobArgs.fromNext(TomographyDenoisingTrainingArgs(newArgValues(project, input), null))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				// save the node to the server
				AppScope.launch {
					val data = Services.tomographyDenoisingTraining.addNode(project.owner.id, project.projectId, input, args)

					// send the node back to the diagram
					callback(TomographyDenoisingTrainingNode(viewport, diagram, project, data))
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
			val args = TomographyDenoisingTrainingArgs(
				values = argValues,
				filter = null
			)
			return Services.tomographyDenoisingTraining.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): TomographyDenoisingTrainingData =
			Services.tomographyDenoisingTraining.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyDenoisingTraining.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<TomographyDenoisingTrainingArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (TomographyDenoisingTrainingArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographyDenoisingTrainingArgs>().apply {

				add(TomographyDenoisingTrainingArgs::filter,
					SelectRemote(
						serviceManager = BlocksServiceManager,
						function = IBlocksService::filterOptions,
						stateFunction = { "${upstreamNode.jobId},ALL" },
						label = "Filter tomograms",
						preload = true
					).openMenuOnBody()
				)
				add(TomographyDenoisingTrainingArgs::filterCombo, HiddenString())

				add(TomographyDenoisingTrainingArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			// use the none filter option for the particles name in the form,
			// since the control can't handle nulls
			val mapper = ArgsMapper<TomographyDenoisingTrainingArgs>(
				toForm = { args ->
					var out = args
					if (out.filter == null) out = out.copy(filter = NoneFilterOption)
					if (out.filterCombo == null) out = out.copy(filterCombo = NoneFilterOption)
					out
				},
				fromForm = { args ->
					var out = args
					if (out.filter == NoneFilterOption) out = out.copy(filter = null)
					if (out.filterCombo == NoneFilterOption) out = out.copy(filterCombo = null)
					out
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
			nodeImageButton(this@TomographyDenoisingTrainingNode, className = "image-button reconstruction-node", onSingleClick = {
				TomographyDenoisingTrainingView.go(viewport, project, job)
			}) {
				img(job.imageUrl, className = dynamicImageClassName)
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.tomographyDenoisingTraining::edit))
	}
}
