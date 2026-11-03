package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.displayCount
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.TomographyClass3dSelectionNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographyClass3dSelectionView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographyClass3dSelectionNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyClass3dSelectionData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyClass3dSelectionData

	companion object : NodeClientInfo {

		override val config = TomographyClass3dSelectionNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-cubes")
		override val jobClass = TomographyClass3dSelectionData::class
		override val urlFragment = "tomographyClass3dSelection"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyClass3dSelectionNode(viewport, diagram, project, job as TomographyClass3dSelectionData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as TomographyClass3dSelectionNode?)?.job?.args
				?: JobArgs.fromNext(TomographyClass3dSelectionArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.tomographyClass3dSelection.addNode(project.owner.id, project.projectId, input, args)

					callback(TomographyClass3dSelectionNode(viewport, diagram, project, data))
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
			val args = TomographyClass3dSelectionArgs(
				values = argValues
			)
			return Services.tomographyClass3dSelection.addNode(project.owner.id, project.projectId, input, args)
		}

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyClass3dSelection.getArgs())
		}

		override suspend fun getJob(jobId: String): TomographyClass3dSelectionData =
			Services.tomographyClass3dSelection.get(jobId)

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<TomographyClass3dSelectionArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (TomographyClass3dSelectionArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographyClass3dSelectionArgs> {
				add(TomographyClass3dSelectionArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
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
			nodeImageButton(this@TomographyClass3dSelectionNode, className = "image-button reconstruction-node class2d-thumb", onSingleClick = {
				TomographyClass3dSelectionView.go(viewport, project, job)
			}) {
				img(job.imageURL, className = dynamicImageClassName)
			}
			div(className = "count") {
				div {
					text(job.selectedClassLabel())
				}
				val iteration = job.selectedIteration
				if (iteration != null) {
					div { text("Iteration $iteration") }
				}
				div {
					text("${job.numParticles.displayCount()} particle(s) selected")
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.tomographyClass3dSelection::edit))
	}
}

private fun TomographyClass3dSelectionData.selectedClassLabel(): String {
	val n = selectedClassNums.size
	return when (n) {
		0 -> "No classes selected"
		1 -> "1 class selected"
		else -> "$n classes selected"
	}
}
