package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.TomographyMiloEvalNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographyMiloEvalView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.select.SelectRemote
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographyMiloEvalNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyMiloEvalData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyMiloEvalData

	companion object : NodeClientInfo {

		override val config = TomographyMiloEvalNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-fingerprint")
		override val jobClass = TomographyMiloEvalData::class
		override val urlFragment = "tomographyMiloEval"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyMiloEvalNode(viewport, diagram, project, job as TomographyMiloEvalData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as TomographyMiloEvalNode?)?.job?.args
				?: JobArgs.fromNext(TomographyMiloEvalArgs(newArgValues(project, input), null))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				// save the node to the server
				AppScope.launch {
					val data = Services.tomographyMiloEval.addNode(project.owner.id, project.projectId, input, args)

					// send the node back to the diagram
					callback(TomographyMiloEvalNode(viewport, diagram, project, data))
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
			val args = TomographyMiloEvalArgs(
				values = argValues,
				filter = null
			)
			return Services.tomographyMiloEval.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): TomographyMiloEvalData =
			Services.tomographyMiloEval.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyMiloEval.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<TomographyMiloEvalArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (TomographyMiloEvalArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographyMiloEvalArgs>().apply {

				val upstreamIsPreprocessing =
					upstreamNode is TomographyPreprocessingNode
					|| upstreamNode is TomographyPurePreprocessingNode
					|| upstreamNode is TomographyImportDataNode
					|| upstreamNode is TomographyImportDataPureNode
					|| upstreamNode is TomographySessionDataNode
					|| upstreamNode is TomographyRelionDataNode
					|| upstreamNode.savedPickingTiltSeriesFilters()

				add(TomographyMiloEvalArgs::filter,
					// look for the preprocessing job in the upstream node to get the filter
					if (upstreamIsPreprocessing) {
						SelectRemote(
							serviceManager = BlocksServiceManager,
							function = IBlocksService::filterOptions,
							stateFunction = { "${upstreamNode.jobId},ALL" },
							label = "Filter tomograms",
							preload = true
						).openMenuOnBody()
					} else {
						HiddenString()
					}
				)
				add(TomographyMiloEvalArgs::filterCombo, HiddenString())

				add(TomographyMiloEvalArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			// use the none filter option for the particles name in the form,
			// since the control can't handle nulls
			val mapper = ArgsMapper<TomographyMiloEvalArgs>(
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
			nodeImageButton(this@TomographyMiloEvalNode, className = "image-button", onSingleClick = {
				TomographyMiloEvalView.go(viewport, project, job)
			}) {
				img(job.imageUrl, className = dynamicImageClassName)
			}
			/*
			div(className = "count") {
				text("${job.numParticles.formatWithDigitGroupsSeparator()} particles")
			}
			*/
		}

		if (refreshImages) {
			getHTMLElement()?.revalidateDynamicImages()
		}
	}

	override fun onRunInit() {
		job.args.run()
	}

	override fun onEdit(enabled: Boolean) {
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.tomographyMiloEval::edit))
	}
}
