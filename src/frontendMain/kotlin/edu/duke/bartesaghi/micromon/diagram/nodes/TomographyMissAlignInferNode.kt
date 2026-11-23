package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.nodes.TomographyMissAlignInferNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyMissAlignTrainNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographyMissAlignInferView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.select.SelectRemote
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographyMissAlignInferNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyMissAlignInferData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyMissAlignInferData

	companion object : NodeClientInfo {

		override val config = TomographyMissAlignInferNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-align-center")
		override val jobClass = TomographyMissAlignInferData::class
		override val urlFragment = "tomographyMissAlignInfer"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyMissAlignInferNode(viewport, diagram, project, job as TomographyMissAlignInferData)

		/**
		 * Infer needs tomograms; the model is optional. When created from a MissAlign (train)
		 * block's model output, run on the same tomograms that block was trained on
		 * ([trainNode]'s tomograms input) and wire its model.
		 */
		private fun splitTomogramsAndModel(input: CommonJobData.DataId, trainNode: Node? = null): Pair<CommonJobData.DataId, CommonJobData.DataId?> =
			if (input.dataId == TomographyMissAlignTrainNodeConfig.model.id) {
				val trainTomograms = trainNode?.baseJob?.common?.inputs?.get(TomographyMissAlignTrainNodeConfig.tomograms.id)
					?: throw IllegalArgumentException("tomograms input required to create ${config.id}")
				trainTomograms to input
			} else {
				input to null
			}

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val (inTomograms, inModel) = splitTomogramsAndModel(input, outNode)
			val defaultArgs = (copyFrom as TomographyMissAlignInferNode?)?.job?.args
				?: JobArgs.fromNext(TomographyMissAlignInferArgs(newArgValues(project, input), null))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.tomographyMissAlignInfer.addNode(
						project.owner.id,
						project.projectId,
						inTomograms,
						inModel,
						args
					)

					callback(TomographyMissAlignInferNode(viewport, diagram, project, data))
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
			val (inTomograms, inModel) = splitTomogramsAndModel(input)
			val args = TomographyMissAlignInferArgs(
				values = argValues,
				filter = null
			)
			return Services.tomographyMissAlignInfer.addNode(project.owner.id, project.projectId, inTomograms, inModel, args)
		}

		override suspend fun getJob(jobId: String): TomographyMissAlignInferData =
			Services.tomographyMissAlignInfer.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyMissAlignInfer.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<TomographyMissAlignInferArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (TomographyMissAlignInferArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographyMissAlignInferArgs>().apply {

				add(TomographyMissAlignInferArgs::filter,
					SelectRemote(
						serviceManager = BlocksServiceManager,
						function = IBlocksService::filterOptions,
						stateFunction = { "${upstreamNode.jobId},ALL" },
						label = "Filter tomograms",
						preload = true
					).openMenuOnBody()
				)
				add(TomographyMissAlignInferArgs::filterCombo, HiddenString())

				add(TomographyMissAlignInferArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			val mapper = ArgsMapper<TomographyMissAlignInferArgs>(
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
			nodeImageButton(this@TomographyMissAlignInferNode, className = "image-button reconstruction-node", onSingleClick = {
				TomographyMissAlignInferView.go(viewport, project, job)
			}) {
				img(job.imageUrl, className = dynamicImageClassName)
			}
			div(className = "count") {
				text("${job.numTiltSeries.formatWithDigitGroupsSeparator()} tilt-series")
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.tomographyMissAlignInfer::edit))
	}
}