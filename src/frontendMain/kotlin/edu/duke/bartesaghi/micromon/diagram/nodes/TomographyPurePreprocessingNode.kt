package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.TomographyPurePreprocessingNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographyPurePreprocessingView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographyPurePreprocessingNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyPurePreprocessingData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyPurePreprocessingData

	companion object : NodeClientInfo {

		override val config = TomographyPurePreprocessingNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-chart-bar")
		override val jobClass = TomographyPurePreprocessingData::class
		override val urlFragment = "tomographyPurePreprocessing"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyPurePreprocessingNode(viewport, diagram, project, job as TomographyPurePreprocessingData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as TomographyPurePreprocessingNode?)?.job?.args
				?: JobArgs.fromNext(TomographyPurePreprocessingArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				// save the node to the server
				AppScope.launch {
					val data = Services.tomographyPurePreprocessing.addNode(project.owner.id, project.projectId, input, args)

					// send the node back to the diagram
					callback(TomographyPurePreprocessingNode(viewport, diagram, project, data))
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
			val args = TomographyPurePreprocessingArgs(
				values = argValues
			)
			return Services.tomographyPurePreprocessing.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): TomographyPurePreprocessingData =
			Services.tomographyPurePreprocessing.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyPurePreprocessing.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<TomographyPurePreprocessingArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (TomographyPurePreprocessingArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographyPurePreprocessingArgs>().apply {
				add(
					TomographyPurePreprocessingArgs::values,
					ArgsForm(
						pypArgs,
						listOf(upstreamNode),
						enabled,
						config.configId,
						excludeArgFullIds = excludeMovieArgsWhenNoFrames(
							pypArgs,
							upstreamNode,
							args?.newest()?.args?.values,
						),
					)
				)
			}

			form.init(args)
			if (enabled) {
				host.addSaveResetButtons(form, args, saveAndRun = saveAndRun, onDone = onDone)
			}
			}
		}
	}

	init {
		render()
	}

	override fun renderContent(refreshImages: Boolean) {

		content {
			nodeImageButton(this@TomographyPurePreprocessingNode, className = "image-button", onSingleClick = {
				TomographyPurePreprocessingView.go(viewport, project, job)
			}) {
				img(job.imageUrl, className = dynamicImageClassName)
			}
			div(className = "count") {
				div {
					text("${job.numTiltSeries.formatWithDigitGroupsSeparator()} tilt-series")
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.tomographyPurePreprocessing::edit))
	}
}
