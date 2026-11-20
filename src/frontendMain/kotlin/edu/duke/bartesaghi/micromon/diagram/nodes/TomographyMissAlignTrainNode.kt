package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.TomographyMissAlignTrainNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographyMissAlignTrainView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.select.SelectRemote
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographyMissAlignTrainNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyMissAlignTrainData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyMissAlignTrainData

	companion object : NodeClientInfo {

		override val config = TomographyMissAlignTrainNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-graduation-cap")
		override val jobClass = TomographyMissAlignTrainData::class
		override val urlFragment = "tomographyMissAlignTrain"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyMissAlignTrainNode(viewport, diagram, project, job as TomographyMissAlignTrainData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as TomographyMissAlignTrainNode?)?.job?.args
				?: JobArgs.fromNext(TomographyMissAlignTrainArgs(newArgValues(project, input), null))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.tomographyMissAlignTrain.addNode(project.owner.id, project.projectId, input, args)

					callback(TomographyMissAlignTrainNode(viewport, diagram, project, data))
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
			val args = TomographyMissAlignTrainArgs(
				values = argValues,
				filter = null
			)
			return Services.tomographyMissAlignTrain.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): TomographyMissAlignTrainData =
			Services.tomographyMissAlignTrain.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyMissAlignTrain.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<TomographyMissAlignTrainArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (TomographyMissAlignTrainArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographyMissAlignTrainArgs>().apply {

				add(TomographyMissAlignTrainArgs::filter,
					SelectRemote(
						serviceManager = BlocksServiceManager,
						function = IBlocksService::filterOptions,
						stateFunction = { "${upstreamNode.jobId},ALL" },
						label = "Filter tomograms",
						preload = true
					).openMenuOnBody()
				)
				add(TomographyMissAlignTrainArgs::filterCombo, HiddenString())

				add(TomographyMissAlignTrainArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			val mapper = ArgsMapper<TomographyMissAlignTrainArgs>(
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
			nodeImageButton(this@TomographyMissAlignTrainNode, className = "image-button reconstruction-node", onSingleClick = {
				TomographyMissAlignTrainView.go(viewport, project, job)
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.tomographyMissAlignTrain::edit))
	}
}