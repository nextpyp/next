package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.TomographyWarpPreprocessingNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographyWarpPreprocessingView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographyWarpPreprocessingNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyWarpPreprocessingData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyWarpPreprocessingData

	companion object : NodeClientInfo {

		override val config = TomographyWarpPreprocessingNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-chart-bar")
		override val jobClass = TomographyWarpPreprocessingData::class
		override val urlFragment = "tomographyWarpPreprocessing"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyWarpPreprocessingNode(viewport, diagram, project, job as TomographyWarpPreprocessingData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as TomographyWarpPreprocessingNode?)?.job?.args
				?: JobArgs.fromNext(TomographyWarpPreprocessingArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				// save the node to the server
				AppScope.launch {
					val data = Services.tomographyWarpPreprocessing.addNode(project.owner.id, project.projectId, input, args)

					// send the node back to the diagram
					callback(TomographyWarpPreprocessingNode(viewport, diagram, project, data))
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
			val args = TomographyWarpPreprocessingArgs(
				values = argValues
			)
			return Services.tomographyWarpPreprocessing.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): TomographyWarpPreprocessingData =
			Services.tomographyWarpPreprocessing.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyWarpPreprocessing.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<TomographyWarpPreprocessingArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (TomographyWarpPreprocessingArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographyWarpPreprocessingArgs>().apply {
				add(
					TomographyWarpPreprocessingArgs::values,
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
			nodeImageButton(this@TomographyWarpPreprocessingNode, className = "image-button", onSingleClick = {
				TomographyWarpPreprocessingView.go(viewport, project, job)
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.tomographyWarpPreprocessing::edit))
	}
}
