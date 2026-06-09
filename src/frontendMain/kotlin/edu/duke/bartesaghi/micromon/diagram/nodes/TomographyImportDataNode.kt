package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.nodes.TomographyImportDataNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographyImportDataView
import edu.duke.bartesaghi.micromon.views.Viewport
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographyImportDataNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyImportDataData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyImportDataData

	companion object : NodeClientInfo {

		override val config = TomographyImportDataNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-cubes")
		override val jobClass = TomographyImportDataData::class
		override val urlFragment = "tomographyImportData"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyImportDataNode(viewport, diagram, project, job as TomographyImportDataData)

		override fun showImportForm(viewport: Viewport, diagram: Diagram, project: ProjectData, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as TomographyImportDataNode?)?.job?.args
			form(config.name, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->
				AppScope.launch {

					// import the data
					val job = Services.tomographyImportData.import(project.owner.id, project.projectId, args)

					callback(TomographyImportDataNode(viewport, diagram, project, job))
					if (runAfterSave) {
						runProjectJob(project, job.jobId)
					}
				}
			}
		}

		override suspend fun makeJob(project: ProjectData, argValues: ArgValuesToml, input: CommonJobData.DataId?): JobData {
			val args = TomographyImportDataArgs(
				values = argValues
			)
			return Services.tomographyImportData.import(project.owner.id, project.projectId, args)
		}

		override suspend fun getJob(jobId: String): TomographyImportDataData =
			Services.tomographyImportData.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyImportData.getArgs())
		}

		private fun form(caption: String, args: JobArgs<TomographyImportDataArgs>?, enabled: Boolean, jobId: String? = null, saveAndRun: Boolean = false, onDone: suspend (TomographyImportDataArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographyImportDataArgs>().apply {
				add(TomographyImportDataArgs::values, ArgsForm(pypArgs, emptyList(), enabled, config.configId))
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
			nodeImageButton(this@TomographyImportDataNode, className = "image-button", onSingleClick = {
				TomographyImportDataView.go(viewport, project, job)
			}) {
				img(job.imageUrl, className = dynamicImageClassName)
			}
			div(className = "count") {
				div {
					text("${job.numTiltSeries} tilt-series")
				}
				div {
					text("${job.numParticles.formatWithDigitGroupsSeparator()} particle(s)")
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
		form(job.numberedName, job.args, enabled, job.jobId, saveAndRun = true, makeEditOnDone(job.args, Services.tomographyImportData::edit))
	}
}
